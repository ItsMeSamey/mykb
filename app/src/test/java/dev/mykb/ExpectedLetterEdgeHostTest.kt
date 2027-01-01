package dev.mykb

import android.app.Activity
import android.app.Application
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import smallthingz.ui.keyboard.Face
import smallthingz.ui.keyboard.Surface
import smallthingz.ui.keyboard.Ui

@RunWith(RobolectricTestRunner::class)
@Config(application=Application::class,sdk=[35],qualifiers="w640dp-h480dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class ExpectedLetterEdgeHostTest {
    @Test fun actualMountedTouchEdgesFollowSemanticRankWithoutMovingKeys(){
        val controller=Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val activity=controller.get()
            val board=Surface(Ui(activity))
            activity.setContentView(board)
            val row=LinearLayout(activity)
            board.addView(row,-1,56)
            val clicks=ArrayList<String>()
            val keys=listOf("q","w","e","r","t","y").map { label->
                Face(board.ui,label).also {face->
                    board.attach(face,{clicks.add(label)},{},{})
                    row.addView(face,LinearLayout.LayoutParams(0,-1,1f))
                }
            }
            board.measure(View.MeasureSpec.makeMeasureSpec(600,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(56,View.MeasureSpec.EXACTLY))
            board.layout(0,0,600,56)
            val bounds=keys.map{listOf(it.left,it.top,it.width,it.height)}
            var clock=1000L
            fun tap(raw:String,fraction:Float):String{
                val key=keys.first{it.label==raw}
                val begin=clock;clock+=100
                for(action in listOf(MotionEvent.ACTION_DOWN,MotionEvent.ACTION_UP)){
                    val e=MotionEvent.obtain(begin,begin+if(action==MotionEvent.ACTION_DOWN)0 else 30,
                        action,row.left+key.left+key.width*fraction,row.top+key.top+key.height*.5f,0)
                    try{assertTrue(board.dispatchTouchEvent(e))}finally{e.recycle()}
                }
                return clicks.last()
            }
            // A .13-width edge admits only rank0 (.15), not rank1 (.115).
            board.expected=expectedLetters("done ",listOf("we","the","you"))
            assertEquals("wty",board.expected)
            assertEquals("w",tap("q",.87f))
            assertEquals("r",tap("r",.87f))
            assertEquals("t",tap("r",.94f))
            assertEquals("r",tap("r",.5f))
            // Centers and deep clean physical taps must remain stable.
            for(key in keys)for(x in listOf(.2f,.5f,.8f)){assertEquals(key.label,tap(key.label,x))}
            assertEquals(bounds,keys.map{listOf(it.left,it.top,it.width,it.height)})
            // A pending/swipe/rebuilt owner supplies no ranking authority.
            board.expected=""
            assertEquals("q",tap("q",.87f))
            assertEquals("r",tap("r",.94f))
            assertEquals(24,clicks.size)
        }finally{controller.pause().stop().destroy()}
    }
}
