package dev.mykb

import android.app.Activity
import android.graphics.Path
import android.view.MotionEvent
import android.view.View
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers
import smallthingz.ui.keyboard.*
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35],qualifiers="w360dp-h800dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SurfaceGestureOwnerTest {
    private data class Finger(val id:Int,val x:Float,val y:Float)
    private data class Capture(val path:List<Pair<Double,Double>>,val times:List<Long>)

    private class RealBoard {
        val controller=Robolectric.buildActivity(Activity::class.java).setup()
        val ctx=controller.get()
        val board=Surface(Ui(ctx))
        val strokes=mutableListOf<Capture>()
        val previews=mutableListOf<Capture>()
        val keys=mutableListOf<String>()
        var cancels=0
        init {
            ctx.setContentView(board)
            KeyLayout(board,ctx.dp(42),false,false,false,false,true,"",mutableListOf(),
                {},{keys.add(it)},{},{},{},{},{ClipboardPanel(emptyList(),"",false,false,false,false,{},{},{})}).keys("ABC",0)
            board.measure(View.MeasureSpec.makeMeasureSpec(ctx.dp(360),View.MeasureSpec.EXACTLY),0)
            board.layout(0,0,board.measuredWidth,board.measuredHeight)
            assertTrue(board.isAttachedToWindow)
            board.stroke={strokes.add(Capture(it,board.times.toList()))}
            board.preview={path,times->previews.add(Capture(path,times))}
            board.cancelGlide={cancels++}
        }
        fun at(c:Char,id:Int):Finger {
            val f=board.touchables.filterIsInstance<Face>().first{it.label==c.toString()}
            val parent=f.parent as View
            return Finger(id,parent.left+f.left+f.width*.5f,parent.top+f.top+f.height*.5f)
        }
        fun event(start:Long,time:Long,action:Int,vararg fingers:Finger):MotionEvent {
            val properties=fingers.map {MotionEvent.PointerProperties().apply{id=it.id;toolType=MotionEvent.TOOL_TYPE_FINGER}}.toTypedArray()
            val coordinates=fingers.map {MotionEvent.PointerCoords().apply{x=it.x;y=it.y;pressure=1f;size=1f}}.toTypedArray()
            return MotionEvent.obtain(start,time,action,fingers.size,properties,coordinates,0,0,1f,1f,0,0,android.view.InputDevice.SOURCE_TOUCHSCREEN,0)
        }
        fun deliver(event:MotionEvent) {
            try {assertTrue("gesture action "+event.action,board.dispatchTouchEvent(event))} finally {event.recycle()}
        }
        fun send(start:Long,time:Long,action:Int,vararg fingers:Finger)=deliver(event(start,time,action,*fingers))
        fun down(start:Long,c:Char,id:Int)=send(start,start,MotionEvent.ACTION_DOWN,at(c,id))
        fun glide(start:Long,word:String,steps:Int,id:Int) {
            val points=word.map{at(it,id)}
            down(start,word[0],id)
            val period=192L/steps
            require(steps*period==192L)
            var elapsed=0L
            var batch:MotionEvent?=null
            var count=0
            for(i in 1 until points.size){
                val a=points[i-1];val b=points[i]
                for(j in 1..steps){
                    elapsed+=period
                    val t=j.toFloat()/steps
                    val x=a.x+(b.x-a.x)*t;val y=a.y+(b.y-a.y)*t
                    if(batch==null)batch=event(start,start+elapsed,MotionEvent.ACTION_MOVE,Finger(id,x,y))
                    else batch.addBatch(start+elapsed,x,y,1f,1f,0)
                    count++
                    if(count==8){deliver(batch!!);batch=null;count=0}
                }
            }
            batch?.let(::deliver)
            // A final unbatched endpoint is required even after >320 samples.
            val end=points.last().copy(x=points.last().x+2f)
            send(start,start+elapsed+4,MotionEvent.ACTION_UP,end)
        }
        fun close(){controller.pause().stop().destroy()}
    }

    @Test fun actualLongBatchedGestureRetainsDurationEndpointAndNativeRank() {
        val f=RealBoard()
        try {
            val word="typeewriter" // includes timed dwell and reversals, on one row
            f.glide(1000,word,24,7)
            val sparse=f.strokes.single()
            f.glide(4000,word,48,11)
            assertEquals(2,f.strokes.size)
            val dense=f.strokes.last()
            assertEquals(0,f.cancels)
            assertEquals(1000L,sparse.times.first())
            assertEquals(4000L,dense.times.first())
            assertEquals("MYKB_BASELINE_LONG_UP_TIMESTAMP",4000L+(word.length-1)*192L+4L,dense.times.last())
            assertEquals(sparse.path.first(),dense.path.first())
            assertEquals(sparse.path.last(),dense.path.last())
            assertTrue(dense.path.last().first>dense.path[dense.path.lastIndex-1].first)
            assertTrue(dense.path.size<=320)
            val drawing=ReflectionHelpers.getField<Path>(f.board,"path").approximate(.01f)
            assertTrue("retained native drawing vertices bounded",drawing.size/3<=320)
            val end=f.at(word.last(),11)
            assertEquals(end.x+2f,drawing[drawing.size-2],.01f)
            assertEquals(end.y,drawing.last(),.01f)
            assertEquals(dense.path.size,dense.times.size)
            assertTrue(dense.times.zipWithNext().all{(a,b)->b>=a})
            assertTrue(f.previews.filter {it.times.first()==4000L}.all{it.path.size<=320})
            val a=sample(sparse.path,sparse.times)!!
            val b=sample(dense.path,dense.times)!!
            assertArrayEquals(a,b,.02f)
            ReadyModelFixture.prepare(f.ctx)
            val supplied=System.getProperty("mykb.modelFixture")
            val catalogFile=if(supplied==null)File("../models/catalog.json") else File(supplied,"catalog.json")
            val catalog=KeyboardModels.parse(catalogFile.readText())
            val files=File(File(f.ctx.applicationContext.noBackupFilesDir,"keyboard-models"),catalog.release)
            Model().use {model->
                model.seed(catalog.modelId){File(files,it).inputStream()}
                assertTrue(model.ready)
                val shortRank=model.swipe(a,DoubleArray(6)).map{it.word}
                val longRank=model.swipe(b,DoubleArray(6)).map{it.word}
                assertTrue(shortRank.isNotEmpty())
                assertEquals("actual JNI native rank for the same time path",shortRank,longRank)
            }
            assertTrue(f.keys.isEmpty())
        } finally {f.close()}
    }

    @Test fun owningPointerLiftWithReorderedIndicesCommitsOnceThenNextGesture() {
        val f=RealBoard()
        try{
            val d=1000L
            f.down(d,'q',7)
            f.send(d,d+20,MotionEvent.ACTION_MOVE,f.at('t',7))
            // Drop unrelated pointer first, then re-add and reorder indices.
            f.send(d,d+24,MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),f.at('t',7),f.at('z',3))
            f.send(d,d+30,MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),f.at('t',7),f.at('z',3))
            assertTrue(f.strokes.isEmpty())
            f.send(d,d+34,MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),f.at('t',7),f.at('z',3))
            f.send(d,d+40,MotionEvent.ACTION_MOVE,f.at('z',3),f.at('p',7))
            f.send(d,d+50,MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),f.at('z',3),f.at('p',7))
            assertEquals("MYKB_BASELINE_OWNER_UP_COMMIT_ONCE",1,f.strokes.size)
            val owned=f.strokes.single()
            assertEquals(d+50,owned.times.last())
            f.send(d,d+60,MotionEvent.ACTION_MOVE,f.at('m',3))
            f.send(d,d+70,MotionEvent.ACTION_UP,f.at('m',3))
            assertEquals(1,f.strokes.size)
            assertTrue(f.keys.isEmpty())
            // Same owner path with no unrelated pointer is the exact reference.
            val second=2000L
            f.down(second,'q',11)
            f.send(second,second+20,MotionEvent.ACTION_MOVE,f.at('t',11))
            f.send(second,second+40,MotionEvent.ACTION_MOVE,f.at('p',11))
            f.send(second,second+50,MotionEvent.ACTION_UP,f.at('p',11))
            assertEquals(2,f.strokes.size)
            val alone=f.strokes.last()
            assertEquals(alone.path,owned.path)
            assertEquals(alone.times.map{it-second},owned.times.map{it-d})
            assertEquals(0,f.cancels)
        }finally{f.close()}
    }

    @Test fun cancellationDoesNotCommitAndIndependentNextGlideStillWorks(){
        val f=RealBoard()
        try{
            val d=1000L
            f.down(d,'q',7)
            f.send(d,d+20,MotionEvent.ACTION_MOVE,f.at('t',7))
            f.send(d,d+30,MotionEvent.ACTION_CANCEL,f.at('t',7))
            assertEquals(1,f.cancels)
            assertTrue(f.strokes.isEmpty())
            f.glide(2000,"helo",24,11)
            assertEquals(1,f.strokes.size)
            assertEquals(2000L,f.strokes.single().times.first())
            assertEquals(1,f.cancels)
            assertTrue(f.keys.isEmpty())
        }finally{f.close()}
    }
}
