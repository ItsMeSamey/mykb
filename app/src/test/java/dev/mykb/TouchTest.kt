package dev.mykb
import android.view.*
import android.widget.*
import org.junit.*
import org.junit.runner.RunWith
import org.robolectric.*
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35])
class TouchTest {
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test fun serviceTyping() {
        val activity=Robolectric.buildActivity(android.app.Activity::class.java).setup()
        val ctx=activity.get()
        val service=Robolectric.buildService(Keyboard::class.java).create()
        val ime=service.get()
        val editor=EditText(ctx)
        val info=android.view.inputmethod.EditorInfo()
        val connection=editor.onCreateInputConnection(info)
        org.robolectric.util.ReflectionHelpers.setField(ime,"mInputConnection",connection)
        org.robolectric.util.ReflectionHelpers.setField(ime,"mStartedInputConnection",connection)
        val host=ime.onCreateInputView() as FrameLayout
        ctx.setContentView(host)
        ime.onStartInputView(info,false)
        val board=host.getChildAt(0) as Surface
        fun layout() {
            host.measure(View.MeasureSpec.makeMeasureSpec(ctx.dp(360),View.MeasureSpec.EXACTLY),0)
            host.layout(0,0,host.measuredWidth,host.measuredHeight)
        }
        fun tap(label:String) {
            val key=board.touchables.filterIsInstance<Face>().first {it.label==label}
            val row=key.parent as View
            for(a in listOf(MotionEvent.ACTION_DOWN,MotionEvent.ACTION_UP)) {
                val e=MotionEvent.obtain(0,1,a,row.left+key.left+key.width*.5f,row.top+key.top+key.height*.5f,0)
                Assert.assertTrue(board.dispatchTouchEvent(e))
                e.recycle()
            }
        }
        layout()
        val nav=ctx.dp(48)
        host.dispatchApplyWindowInsets(WindowInsets.Builder().setInsetsIgnoringVisibility(WindowInsets.Type.navigationBars(),android.graphics.Insets.of(0,0,0,nav)).build())
        layout()
        Assert.assertTrue(host.height-board.bottom>=nav)
        Assert.assertTrue(board.touchables.filterIsInstance<Face>().any {it.label=="1"})
        for(c in "ki hoya bro") tap(if(c==' ')"Space" else c.toString())
        Assert.assertEquals("ki hoya bro",editor.text.toString().lowercase())
        fun snapshot(name:String) {
            layout()
            val b=android.graphics.Bitmap.createBitmap(board.width,board.height,android.graphics.Bitmap.Config.ARGB_8888)
            board.draw(android.graphics.Canvas(b))
            val file=java.io.File("build/reports/$name.png")
            file.parentFile?.mkdirs()
            file.outputStream().use {b.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)}
        }
        snapshot("keyboard")
        Clips.items.addAll(listOf("ki hoya bro", "On my way", "See you at 6"))
        tap("Clipboard");layout();snapshot("clips")
        tap("Back");layout();tap("Delete")
        Clips.items.clear()
        Assert.assertEquals("ki hoya br",editor.text.toString().lowercase())
        ime.onFinishInputView(true)
        service.destroy()
        activity.pause().stop().destroy()
    }
    @Test fun tapKeys() {
        val activity=Robolectric.buildActivity(Home::class.java).setup()
        val ctx=activity.get()
        val ui=Ui(ctx)
        val board=Surface(ui)
        ctx.setContentView(board)
        val editor=EditText(ctx)
        val line=LinearLayout(ctx)
        board.addView(line,-1,ctx.dp(58))
        for(c in "qwertyuiop") {
            val key=Face(ui,c.toString(),"1")
            board.attach(key,{editor.append(c.toString())},{},{})
            line.addView(key,LinearLayout.LayoutParams(0,-1,1f))
        }
        board.stroke={error("tap turned into swipe")}
        board.measure(View.MeasureSpec.makeMeasureSpec(ctx.dp(360),View.MeasureSpec.EXACTLY),0)
        board.layout(0,0,board.measuredWidth,board.measuredHeight)
        for(c in "typewriter") {
            val v=line.getChildAt("qwertyuiop".indexOf(c))
            for(action in listOf(MotionEvent.ACTION_DOWN,MotionEvent.ACTION_UP)) {
                val e=MotionEvent.obtain(0,1,action,line.left+v.left+v.width*.5f,line.top+v.height*.5f,0)
                Assert.assertTrue(board.dispatchTouchEvent(e))
                e.recycle()
            }
        }
        Assert.assertEquals("typewriter",editor.text.toString())
        board.expected="w"
        val q=line.getChildAt(0)
        for(f in listOf(.5f,.95f)) for(a in listOf(MotionEvent.ACTION_DOWN,MotionEvent.ACTION_UP)) {
            val e=MotionEvent.obtain(0,1,a,line.left+q.left+q.width*f,line.top+q.height*.5f,0)
            board.dispatchTouchEvent(e);e.recycle()
        }
        Assert.assertEquals("typewriterqw",editor.text.toString())
        activity.pause().stop().destroy()
    }
    @Test fun averaging() {
        val peer=Update(3,2,DoubleArray(15){.1})
        val a=Update.parse(peer.encode())!!
        Assert.assertEquals(.075,a.merge(DoubleArray(9),1)[0],1e-9)
        Assert.assertEquals(.05,a.merge(DoubleArray(6),2,9)[0],1e-9)
        Assert.assertNull(Update.parse(peer.encode().replaceFirst("0.1","NaN")))
        Assert.assertNull(Update.parse(peer.encode().replaceFirst("0.1","0.9")))
    }
}
