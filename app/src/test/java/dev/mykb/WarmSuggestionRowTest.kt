package dev.mykb

import android.app.Activity
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers
import smallthingz.ui.keyboard.Face
import smallthingz.ui.keyboard.Surface
import smallthingz.ui.keyboard.dp
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35],qualifiers="w360dp-h800dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WarmSuggestionRowTest {
    // Face is a retained custom View, not a TextView. Observe its real
    // direct invalidation flag and visible label transitions at each event.
    private class BindingProbe(private val face:Face) {
        var previous=face.text.toString();private set
        val labels=mutableListOf<String>()
        val invalidations=mutableListOf<Boolean>()
        fun clear()=Shadows.shadowOf(face).clearWasInvalidated()
        fun sample(){
            val now=face.text.toString()
            if(now!=previous){labels.add(now);previous=now}
            invalidations.add(Shadows.shadowOf(face).wasInvalidated())
        }
    }

    @Test fun rapidWarmKeysRetainVisibleRowsAndRejectRetiredActionsAndOwner() {
        val activity=Robolectric.buildActivity(Activity::class.java).setup()
        val ctx=activity.get()
        ctx.getSharedPreferences("keyboard",0).edit().apply {
            putInt("theme",2)
            for(key in listOf("preview","glide","learn","clips","sync","adaptive","auto","correct"))
                putBoolean(key,false)
        }.commit()
        ReadyModelFixture.prepare(ctx)
        val service=Robolectric.buildService(Keyboard::class.java).create()
        val ime=service.get()
        val editor=EditText(ctx)
        val next=EditText(ctx)
        val host=ime.onCreateInputView() as FrameLayout
        val root=LinearLayout(ctx).apply {
            orientation=LinearLayout.VERTICAL
            addView(editor)
            addView(next)
            addView(host)
        }
        ctx.setContentView(root)
        val loop=Shadows.shadowOf(Looper.getMainLooper())
        val worker=ReflectionHelpers.getField<KeyboardWorker>(ime,"worker")
        fun board()=host.getChildAt(0) as Surface
        fun faces()=ReflectionHelpers.getField<MutableList<Face>>(ime,"choices").toList()
        fun layout() {
            root.measure(View.MeasureSpec.makeMeasureSpec(ctx.dp(360),View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(ctx.dp(800),View.MeasureSpec.EXACTLY))
            root.layout(0,0,root.measuredWidth,root.measuredHeight)
        }
        fun owner(e:EditText,text:String) {
            e.setText(text);e.setSelection(e.length())
            val info=EditorInfo().apply {inputType=android.text.InputType.TYPE_CLASS_TEXT}
            val connection=e.onCreateInputConnection(info)
            ReflectionHelpers.setField(ime,"mInputConnection",connection)
            ReflectionHelpers.setField(ime,"mStartedInputConnection",connection)
            ime.onStartInputView(info,false)
            layout()
        }
        fun tap(label:String) {
            val current=board()
            val key=current.touchables.filterIsInstance<Face>().first{it.label==label}
            val row=key.parent as View
            for(action in listOf(MotionEvent.ACTION_DOWN,MotionEvent.ACTION_UP)){
                val event=MotionEvent.obtain(0,1,action,row.left+key.left+key.width*.5f,
                    row.top+key.top+key.height*.5f,0)
                try {assertTrue(current.dispatchTouchEvent(event))}finally{event.recycle()}
            }
        }
        fun drain() {
            repeat(3){
                val barrier=CountDownLatch(1);worker.execute{barrier.countDown()}
                assertTrue(barrier.await(45,TimeUnit.SECONDS));loop.idle()
            }
        }
        fun block():CountDownLatch {
            val release=CountDownLatch(1);val started=CountDownLatch(1)
            worker.execute{started.countDown();release.await(45,TimeUnit.SECONDS)}
            assertTrue(started.await(45,TimeUnit.SECONDS))
            return release
        }
        fun assertRow(row:List<Face>,text:List<String>) {
            assertEquals(3,row.size)
            assertEquals(text,row.map{it.text.toString()})
            assertEquals(text,row.map{it.contentDescription?.toString()})
            for(face in row){assertEquals(View.VISIBLE,face.visibility);assertNotNull(face.parent)}
        }
        var gate:CountDownLatch?=null
        try {
            owner(editor,"hel")
            ReadyModelFixture.await(ime)
            ime.onUpdateSelection(0,0,3,3,-1,-1);drain();layout()
            assertTrue(ReflectionHelpers.getField<Boolean>(ime,"bankPublished"))
            val row=faces();val initial=row.map{it.text.toString()}
            assertEquals("hel",initial[1])
            assertTrue("warm public fixture needs both ranked alternatives",initial[0].isNotEmpty()&&initial[2].isNotEmpty())
            assertRow(row,initial)
            val counters=row.map(::BindingProbe)
            gate=block()
            for(key in listOf("l","o","w")){
                val old=editor.length()
                counters.forEach{it.clear()}
                tap(key)
                val expected=editor.text.toString()
                // The real editor's selection update can arrive after the key's own refresh.
                ime.onUpdateSelection(old,old,editor.length(),editor.length(),-1,-1)
                assertEquals("one literal key only",old+1,editor.length())
                assertEquals("retired rank must not remap pending literal taps","",board().expected)
                faces().zip(row).forEach{(current,prior)->assertSame(prior,current)}
                assertRow(row,listOf(initial[0],expected,initial[2]))
                counters.forEach{it.sample()}
                row[0].performClick();row[2].performClick()
                assertEquals("stale alternative is not actionable",expected,editor.text.toString())
            }
            assertEquals("hellow",editor.text.toString())
            assertEquals(emptyList<String>(),counters[0].labels)
            assertEquals(listOf("hell","hello","hellow"),counters[1].labels)
            assertEquals(emptyList<String>(),counters[2].labels)
            assertEquals(listOf(false,false,false),counters[0].invalidations)
            assertEquals(listOf(true,true,true),counters[1].invalidations)
            assertEquals(listOf(false,false,false),counters[2].invalidations)
            counters.forEach{it.clear()}
            gate!!.countDown();gate=null;drain()
            counters.forEach{it.sample()}
            faces().zip(row).forEach{(current,prior)->assertSame(prior,current)}
            assertEquals("hellow",row[1].text.toString())
            assertEquals(listOf("hell","hello","hellow"),counters[1].labels)
            assertTrue("only the newest visible ranked row may bind",counters[0].labels.size<=1&&counters[2].labels.size<=1)
            // Final empty side is legitimate only when the actual exact model
            // returns no candidate in that slot; it was never blanked pending.
            var expectedRank=emptyList<String>()
            val rankDone=CountDownLatch(1)
            worker.execute {
                val model=ReflectionHelpers.getField<WorkerResource<Model>>(ime,"models").value
                expectedRank=model.suggest("hellow");rankDone.countDown()
            }
            assertTrue(rankDone.await(45,TimeUnit.SECONDS))
            val choices=listOf("hellow")+expectedRank.filterNot{it=="hellow"}
            assertRow(row,listOf(choices.getOrNull(1).orEmpty(),"hellow",choices.getOrNull(2).orEmpty()))
            assertEquals(expectedLetters("hellow",choices),board().expected)

            gate=block()
            tap("e") // old editor ranking now queued behind the worker fence
            assertEquals("hellowe",editor.text.toString())
            val oldLabels=row.map{it.text.toString()}
            owner(next,"zq") // a new actual InputConnection in the mounted view
            val newRow=faces();assertTrue(newRow.zip(row).all{(a,b)->a!==b})
            assertRow(newRow,listOf("","zq",""))
            assertEquals("new owner has no previous rank authority","",board().expected)
            row[0].performClick();row[2].performClick()
            assertEquals("zq",next.text.toString())
            gate!!.countDown();gate=null;drain()
            assertEquals("zq",next.text.toString());assertEquals("hellowe",editor.text.toString())
            assertEquals("zq",newRow[1].text.toString())
            assertEquals(oldLabels,row.map{it.text.toString()})
            assertTrue("new owner labels and accessibility agree",newRow.all{it.text.toString()==it.contentDescription?.toString()})
        } finally {
            gate?.countDown()
            service.destroy()
            activity.destroy()
        }
    }
}
