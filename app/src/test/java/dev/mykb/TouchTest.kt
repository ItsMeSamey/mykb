package dev.mykb
import smallthingz.ui.keyboard.Surface
import smallthingz.ui.keyboard.*
import android.view.*
import android.widget.*
import org.junit.*
import org.junit.runner.RunWith
import org.robolectric.*
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35],qualifiers="w360dp-h800dp")
class TouchTest {
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test fun clipboardGrid() {
        val ctx=RuntimeEnvironment.getApplication()
        val examples=listOf("Meet at the station entrance at 5 pm","On my way","See you at 6",
            "12 Ocean Avenue, San Francisco","Bring the blue folder and a pen","See you on Sunday",
            "A longer message that should wrap under the pin and remove icons","Tomorrow at 10")
        for((width,columns) in listOf(361 to 2,641 to 3,801 to 4)) {
            val surface=Surface(Ui(ctx))
            val data=ClipboardPanel(examples,"",false,true,false,false,{},{},{},pin={})
            KeyLayout(surface,ctx.dp(42),false,columns>2,false,false,false,"",mutableListOf(),
                {},{},{},{},{},{},{data}).drawer("Clipboard")
            surface.measure(View.MeasureSpec.makeMeasureSpec(ctx.dp(width),View.MeasureSpec.EXACTLY),0)
            surface.layout(0,0,surface.measuredWidth,surface.measuredHeight)
            val list=(surface.getChildAt(1) as ScrollView).getChildAt(0) as LinearLayout
            val grid=list.getChildAt(0) as ViewGroup
            val bar=surface.getChildAt(0) as ViewGroup
            val tabs=bar.getChildAt(1)
            Assert.assertEquals(ctx.dp(2),tabs.top)
            Assert.assertEquals(ctx.dp(2),bar.height-tabs.bottom)
            Assert.assertEquals(ctx.dp(2),tabs.left-bar.getChildAt(0).right)
            Assert.assertEquals(examples.size,grid.childCount)
            for(i in examples.indices) {
                val card=grid.getChildAt(i)
                Assert.assertEquals(if(i%columns==0)0 else grid.getChildAt(i-1).right,card.left)
                Assert.assertEquals(if(i<columns)0 else grid.getChildAt(i-columns).bottom,card.top)
                if(i%columns==columns-1)Assert.assertEquals(grid.width,card.right)
            }
            val bitmap=android.graphics.Bitmap.createBitmap(surface.width,surface.height,android.graphics.Bitmap.Config.ARGB_8888)
            surface.draw(android.graphics.Canvas(bitmap))
            val file=java.io.File("build/reports/grid$columns.png")
            file.parentFile?.mkdirs()
            file.outputStream().use {bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)}
        }
    }
    @Test fun clipboardSearchStateSurvivesOwnerRedraw() {
        val ctx=RuntimeEnvironment.getApplication()
        var state=ClipboardSearchMode()
        var query=""
        var exited=false
        val data={ClipboardPanel(listOf("ki hoya","On my way"),"",false,true,false,false,
            {},{},{},query,{query=it},searchMode=state,onSearchMode={state=it})}
        fun render():Surface=Surface(Ui(ctx)).also { board ->
            KeyLayout(board,ctx.dp(42),false,false,false,false,false,"",mutableListOf(),
                {},{if(it=="Back")exited=true},{},{},{},{},data).drawer("Clipboard")
            board.measure(View.MeasureSpec.makeMeasureSpec(ctx.dp(360),View.MeasureSpec.EXACTLY),0)
            board.layout(0,0,board.measuredWidth,board.measuredHeight)
        }
        fun key(board:Surface,label:String)=board.touchables.filterIsInstance<Face>().first {it.label==label}
        var board=render()
        key(board,"Search").performClick()
        Assert.assertEquals(ClipboardSearchMode(true,true),state)
        Assert.assertEquals("",query)
        board=render() // real view tree recreation while empty search is open
        key(board,"k").performClick()
        Assert.assertEquals("k",query)
        Assert.assertTrue(board.touchables.any {it is TextView && it.text=="ki hoya"})
        Assert.assertFalse(board.touchables.any {it is TextView && it.text=="On my way"})
        key(board,"Done").performClick()
        Assert.assertEquals(ClipboardSearchMode(true,false),state)
        board=render()
        Assert.assertFalse(board.touchables.filterIsInstance<Face>().any {it.label=="k"})
        key(board,"Back").performClick()
        Assert.assertEquals(ClipboardSearchMode(),state);Assert.assertEquals("",query);Assert.assertFalse(exited)
        key(board,"Back").performClick();Assert.assertTrue(exited)
    }

    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test fun dictationMeter() {
        val ctx=RuntimeEnvironment.getApplication()
        val key=Face(Ui(ctx),"",flat=true)
        key.layout(0,0,ctx.dp(100),ctx.dp(42))
        fun frame()=android.graphics.Bitmap.createBitmap(key.width,key.height,android.graphics.Bitmap.Config.ARGB_8888)
            .also {key.draw(android.graphics.Canvas(it))}
        val blank=frame()
        key.voiceLevel(0f)
        val quiet=frame()
        Assert.assertFalse(blank.sameAs(quiet))
        repeat(10){ key.voiceLevel(.9f) }
        val speaking=frame()
        Assert.assertFalse(quiet.sameAs(speaking))
        key.voiceLevel(-1f)
        val progress=frame()
        Assert.assertFalse(speaking.sameAs(progress))
        android.os.SystemClock.sleep(350)
        Assert.assertFalse(progress.sameAs(frame()))
        key.voiceLevel(null)
        Assert.assertTrue(blank.sameAs(frame()))
    }

    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test fun serviceTyping() {
        val activity=Robolectric.buildActivity(android.app.Activity::class.java).setup()
        val ctx=activity.get()
        ctx.getSharedPreferences("keyboard",0).edit().putInt("theme",2).commit()
        ctx.getSharedPreferences("keyboard",0).edit().apply {
            for(key in listOf("preview","glide","learn","clips","sync","adaptive","auto","correct"))putBoolean(key,false)
        }.commit()
        ReadyModelFixture.prepare(ctx)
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
        ReadyModelFixture.await(ime)
        fun layout(gap:Int=0) {
            host.measure(View.MeasureSpec.makeMeasureSpec(ctx.dp(360),View.MeasureSpec.EXACTLY),0)
            val where=IntArray(2)
            (host.parent as View).getLocationInWindow(where)
            val bottom=host.rootView.height-where[1]-gap
            host.layout(0,bottom-host.measuredHeight,host.measuredWidth,bottom)
        }
        fun tap(label:String,between:(()->Unit)?=null) {
            val current=host.getChildAt(0) as Surface
            val key=current.touchables.filterIsInstance<Face>().firstOrNull {it.label==label} ?: error("Missing $label")
            val row=key.parent as View
            for(a in listOf(MotionEvent.ACTION_DOWN,MotionEvent.ACTION_UP)) {
                val e=MotionEvent.obtain(0,1,a,row.left+key.left+key.width*.5f,row.top+key.top+key.height*.5f,0)
                Assert.assertTrue(current.dispatchTouchEvent(e))
                e.recycle()
                if(a==MotionEvent.ACTION_DOWN)between?.invoke()
            }
        }
        layout()
        val space=board.touchables.filterIsInstance<Face>().first {it.label=="Space"}
        val holds=mutableListOf<Pair<Boolean,Boolean>>()
        board.holdVoice={down,cancel->holds.add(down to cancel)}
        fun touchSpace(action:Int,offset:Int){
            val event=MotionEvent.obtain(0,1,action,space.width/2f+ctx.dp(offset),space.height/2f,0)
            space.dispatchTouchEvent(event);event.recycle()
        }
        touchSpace(0,0);touchSpace(2,24)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(350,java.util.concurrent.TimeUnit.MILLISECONDS)
        touchSpace(1,24)
        Assert.assertTrue(holds.isEmpty())
        touchSpace(0,0)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(350,java.util.concurrent.TimeUnit.MILLISECONDS)
        touchSpace(1,0)
        Assert.assertEquals(listOf(true to false,false to false),holds)
        Assert.assertTrue(editor.text.isEmpty())
        val nav=ctx.dp(48)
        host.dispatchApplyWindowInsets(WindowInsets.Builder().setInsetsIgnoringVisibility(WindowInsets.Type.navigationBars(),android.graphics.Insets.of(0,0,0,nav)).build())
        layout()
        Assert.assertEquals(nav,host.height-board.bottom)
        layout(nav);layout(nav)
        Assert.assertEquals(0,host.paddingBottom)
        layout();layout()
        val gesture=ctx.dp(26)
        host.dispatchApplyWindowInsets(WindowInsets.Builder().setInsetsIgnoringVisibility(WindowInsets.Type.mandatorySystemGestures(),android.graphics.Insets.of(0,0,0,gesture)).build())
        layout()
        Assert.assertEquals(gesture,host.paddingBottom)
        Assert.assertTrue(board.touchables.filterIsInstance<Face>().any {it.label=="1"})
        fun awaitWorker(seconds:Long) {
            val worker=org.robolectric.util.ReflectionHelpers.getField<KeyboardWorker>(ime,"worker")
            val barrier=java.util.concurrent.CountDownLatch(1)
            worker.execute {barrier.countDown()}
            Assert.assertTrue("Keyboard worker barrier",barrier.await(seconds,java.util.concurrent.TimeUnit.SECONDS))
        }
        fun drain() {
            repeat(3) {
                val learning=org.robolectric.util.ReflectionHelpers.getField<KeyboardWorker>(ime,"learning")
                val durable=java.util.concurrent.CountDownLatch(1)
                learning.execute{durable.countDown()}
                Assert.assertTrue("Keyboard archive barrier",durable.await(45,java.util.concurrent.TimeUnit.SECONDS))
                awaitWorker(45)
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            }
        }
        // Simulate a cold bank with the ranking queue completely stalled.
        // A tap and its feedback must finish before any worker callback.
        val queue=org.robolectric.util.ReflectionHelpers.getField<KeyboardWorker>(ime,"worker")
        val gate=java.util.concurrent.CountDownLatch(1)
        val blocked=java.util.concurrent.CountDownLatch(1)
        queue.execute {blocked.countDown();gate.await(45,java.util.concurrent.TimeUnit.SECONDS)}
        Assert.assertTrue(blocked.await(45,java.util.concurrent.TimeUnit.SECONDS))
        try {
            org.robolectric.util.ReflectionHelpers.setField(ime,"bankPublished",false)
            val faces=org.robolectric.util.ReflectionHelpers.getField<MutableList<Face>>(ime,"choices")
            faces[0].text="stale"
            board.stroke!!(letters("helo"))
            val started=System.nanoTime()
            tap("h")
            Assert.assertEquals("h",editor.text.toString())
            Assert.assertEquals("h",faces[1].text.toString())
            Assert.assertEquals("",faces[0].text.toString())
            val feedbackNs=System.nanoTime()-started
            tap("e");tap("l");tap("Space")
            Assert.assertEquals("hel ",editor.text.toString())
            Assert.assertEquals(1L,gate.count)
            println("BLOCKED_WORKER_TAP_TO_BOUND_FEEDBACK_NS=$feedbackNs")
        } finally {
            org.robolectric.util.ReflectionHelpers.setField(ime,"bankPublished",true)
            gate.countDown()
        }
        drain()
        Assert.assertEquals("hel ",editor.text.toString())
        editor.setText("")
        fun accepted(vararg keys:String):String {
            editor.setText("")
            tap("h");drain()
            val choice=org.robolectric.util.ReflectionHelpers.getField<MutableList<Face>>(ime,"choices")[1]
            choice.text="hello"
            choice.performClick();drain()
            Assert.assertEquals("hello",editor.text.toString())
            keys.forEach {tap(it)}
            drain()
            return editor.text.toString()
        }
        Assert.assertEquals("hello.",accepted("."))
        Assert.assertEquals("hello7",accepted("7"))
        Assert.assertEquals("hellow",accepted("w"))
        Assert.assertEquals("hello  ",accepted("Space","Space"))
        editor.setText("")
        for(c in "ki hoya bro") tap(if(c==' ')"Space" else c.toString())
        drain()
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
        val voice=Keyboard::class.java.getDeclaredMethod("showVoice",Float::class.javaObjectType).apply {isAccessible=true}
        val slots=org.robolectric.util.ReflectionHelpers.getField<MutableList<Face>>(ime,"choices")
        val original=slots[1].width
        repeat(43){voice.invoke(ime,(it%11)/11f)}
        snapshot("listening")
        Assert.assertTrue(slots[1].width>original*2)
        voice.invoke(ime,-1f)
        snapshot("processing")
        voice.invoke(ime,null as Float?)
        layout()
        Assert.assertEquals(original,slots[1].width)
        val height=board.height
        tap("Tools");layout();snapshot("tools")
        Assert.assertEquals(height,board.height)
        tap("Back");layout()
        val offered=(Qwerty.variants+Qwerty.comma+Qwerty.period).joinToString("")
        for(symbol in (Qwerty.symbols+Qwerty.extended).joinToString("")) Assert.assertTrue(symbol.toString(),symbol in offered)
        tap("Tools");layout();tap("Resize");layout()
        val grip=(board.getChildAt(0) as LinearLayout).getChildAt(1)
        for(a in listOf(0,2,1)) {
            val e=MotionEvent.obtain(0,1,a,20f,if(a==0)20f else -ctx.dp(45).toFloat(),0)
            grip.dispatchTouchEvent(e);e.recycle();layout()
        }
        Assert.assertTrue(board.height>height)
        snapshot("resize")
        (board.getChildAt(0) as LinearLayout).getChildAt(0).performClick()
        (board.getChildAt(0) as LinearLayout).getChildAt(2).performClick()
        layout()
        Assert.assertEquals(height,board.height)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        layout()
        val key=board.touchables.filterIsInstance<Face>().first {it.label=="e"}
        for(a in listOf(0,2,1)) {
            val event=MotionEvent.obtain(0,1,a,key.width*.5f+if(a==0)0f else ctx.dp(38).toFloat(),key.height*.5f,0)
            key.dispatchTouchEvent(event);event.recycle()
            if(a==0) Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(370,java.util.concurrent.TimeUnit.MILLISECONDS)
            if(a==2) snapshot("hold")
        }
        Assert.assertEquals("ki hoya broé",editor.text.toString().lowercase())
        tap("Delete")
        val fixtureClips=listOf("ki hoya bro","On my way","See you at 6","Meet at the station entrance at 5 pm","12 Ocean Avenue, San Francisco","Bring the blue folder and a pen","A very long message to test wrapping across the full second line of the card","See you on Sunday")
        val fixtureClipboard=ctx.getSystemService(android.content.ClipboardManager::class.java)
        Clips.clearHistory()
        for(text in fixtureClips.asReversed()) {
            fixtureClipboard.setPrimaryClip(android.content.ClipData.newPlainText("fixture",text))
            Assert.assertEquals(text,Clips.capture(fixtureClipboard,true))
        }
        fixtureClipboard.clearPrimaryClip()
        Assert.assertEquals(fixtureClips,Clips.items(true))
        tap("Clipboard");layout();snapshot("clips")
        val draft=editor.text.toString()
        val oldBar=board.getChildAt(0)
        tap("Search"){
            // A genuine remote-only update during the physical local tap
            // must not replace the view receiving that input.
            Clips.update(listOf("remote fixture"),0,false,"remote fixture")
            Assert.assertSame(oldBar,board.getChildAt(0))
        }
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        Assert.assertEquals(ClipboardSearchMode(true,true),org.robolectric.util.ReflectionHelpers.getField<ClipboardSearchMode>(ime,"clipSearchMode"))
        Clips.update(emptyList(),0,false,"")
        // Now a genuine LOCAL clipboard change must rebuild its data while
        // retaining the admitted empty search and typing mode.
        fixtureClipboard.setPrimaryClip(android.content.ClipData.newPlainText("fixture","ki hoya bro"))
        drain();layout()
        Assert.assertNotSame(oldBar,board.getChildAt(0))
        Assert.assertEquals(ClipboardSearchMode(true,true),org.robolectric.util.ReflectionHelpers.getField<ClipboardSearchMode>(ime,"clipSearchMode"))
        snapshot("clipboard-search")
        board.touchables.filterIsInstance<Face>().first {it.label=="k"}.performClick()
        layout()
        Assert.assertTrue(board.touchables.any {it is TextView && it.text=="ki hoya bro"})
        Assert.assertFalse(board.touchables.any {it is TextView && it.text=="On my way"})
        Assert.assertEquals(draft,editor.text.toString())
        board.touchables.filterIsInstance<Face>().first {it.label=="Back"}.performClick();layout()
        fun cardActions(name:String)=board.touchables.filterIsInstance<Face>().filter {it.label==name}
        cardActions("Pin")[1].performClick();layout()
        Assert.assertEquals("Unpin",cardActions("Pin").first().contentDescription)
        Assert.assertTrue(ctx.getSharedPreferences("keyboard",0).getStringSet("phonePins",emptySet())!!.contains("On my way"))
        snapshot("pinned")
        cardActions("Remove").first().performClick();layout()
        Assert.assertFalse(Clips.items(true).contains("On my way"))
        Assert.assertTrue(ctx.getSharedPreferences("keyboard",0).getStringSet("phonePins",emptySet())!!.isEmpty())
        Assert.assertEquals(draft,editor.text.toString())
        // A soft keyboard receives touches while the editor keeps window focus.
        activity.windowFocusChanged(false)
        val switch=(board.getChildAt(0) as LinearLayout).getChildAt(1) as ViewGroup
        for(a in listOf(0,1)) {
            val e=MotionEvent.obtain(0,1,a,switch.width*.75f,switch.height*.5f,0)
            switch.dispatchTouchEvent(e)
            e.recycle()
        }
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(180,java.util.concurrent.TimeUnit.MILLISECONDS)
        layout()
        Assert.assertTrue(board.touchables.any {it is TextView && it.text=="Retry DC connection"})
        activity.windowFocusChanged(true)
        tap("Back");drain();layout()
        tap("Emoji");layout()
        val panel=board.getChildAt(0) as LinearLayout
        val bar=panel.getChildAt(0) as LinearLayout
        val grid=(panel.getChildAt(1) as FrameLayout).getChildAt(0) as GridView
        Assert.assertTrue(grid.count>=3972)
        Assert.assertEquals(height,board.height)
        snapshot("emoji")
        bar.getChildAt(1).performClick();layout()
        for(c in "rocket") panel.touchables.filterIsInstance<Face>().first {it.label==c.toString()}.performClick()
        layout()
        snapshot("search")
        Assert.assertEquals("ki hoya bro",editor.text.toString().lowercase())
        Assert.assertEquals("🚀",(grid.getChildAt(0) as TextView).text.toString())
        grid.performItemClick(grid.getChildAt(0),0,0)
        Assert.assertTrue(editor.text.endsWith("🚀"))
        editor.setText("ki hoya bro")
        editor.setSelection(editor.length())
        bar.getChildAt(0).performClick();layout()
        Assert.assertEquals(height,board.height)
        bar.getChildAt(0).performClick();layout();tap("Delete")
        Clips.clearHistory()
        fixtureClipboard.clearPrimaryClip()
        Assert.assertEquals("ki hoya br",editor.text.toString().lowercase())
        val del=board.touchables.filterIsInstance<Face>().first {it.label=="Delete"}
        fun drag(a:Int,offset:Int) {
            val e=MotionEvent.obtain(0,1,a,del.width/2f-ctx.dp(offset),del.height/2f,0)
            del.dispatchTouchEvent(e);e.recycle()
        }
        drag(0,0);drag(2,60)
        Assert.assertEquals("hoya br",connection!!.getSelectedText(0).toString())
        drag(2,30)
        Assert.assertEquals("br",connection!!.getSelectedText(0).toString())
        drag(1,30)
        Assert.assertEquals("ki hoya ",editor.text.toString().lowercase())
        val prefs=ctx.getSharedPreferences("keyboard",0)
        editor.setText("")
        fun type(word:String) {for(c in word)tap(c.toString());tap("Space");drain()}
        type("teh")
        Assert.assertEquals("the ",editor.text.toString().lowercase())
        tap("Delete")
        Assert.assertEquals("teh",editor.text.toString().lowercase())
        type("ran")
        Assert.assertEquals("tehran ",editor.text.toString().lowercase())
        Assert.assertFalse("teh" in prefs.getStringSet("blocked",emptySet())!!)
        type("teh")
        Assert.assertTrue(editor.text.endsWith("the "))
        tap("Delete");tap("Space");drain()
        Assert.assertTrue(editor.text.endsWith("teh "))
        Assert.assertTrue("teh" in prefs.getStringSet("blocked",emptySet())!!)
        editor.setText("")
        fun alternate(view:Surface,slot:Int):String{
            val row=view.getChildAt(0) as ViewGroup
            val key=row.getChildAt(slot+1) as Face
            val word=key.text.toString()
            Assert.assertTrue(word.isNotBlank())
            for(a in listOf(0,1)){
                val e=MotionEvent.obtain(0,1,a,row.left+key.left+key.width*.5f,row.top+key.top+key.height*.5f,0)
                Assert.assertTrue(view.dispatchTouchEvent(e))
                e.recycle()
            }
            drain()
            return word
        }
        for(kind in listOf(0,android.text.InputType.TYPE_TEXT_VARIATION_URI,android.text.InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT,
            android.text.InputType.TYPE_TEXT_VARIATION_FILTER)) {
            for(respect in listOf(false,true)){
                prefs.edit().putBoolean("respectSuggestions",respect).commit()
                editor.setText("hel");editor.setSelection(3)
                info.inputType=android.text.InputType.TYPE_CLASS_TEXT or kind or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                info.imeOptions=if(kind==0)android.view.inputmethod.EditorInfo.IME_ACTION_GO or
                    android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING else android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
                ime.onStartInputView(info,false);layout();drain()
                Assert.assertEquals(!respect,slots.any {it.text.isNotBlank()})
                if(kind==0 && !respect){
                    val saved=prefs.getString("events","")
                    val suggestion=slots.first {it.text.isNotBlank()}
                    val word=suggestion.text.toString()
                    suggestion.performClick();drain()
                    Assert.assertEquals(word,editor.text.toString())
                    tap("Space");drain()
                    Assert.assertEquals(saved,prefs.getString("events",""))
                }
            }
        }
        prefs.edit().remove("respectSuggestions").commit()
        for(kind in listOf(0,android.text.InputType.TYPE_TEXT_VARIATION_URI,android.text.InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT,android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD)){
            editor.setText("")
            info.inputType=android.text.InputType.TYPE_CLASS_TEXT or kind or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            info.imeOptions=android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            if(kind==0){info.inputType=android.text.InputType.TYPE_CLASS_TEXT;info.imeOptions=0}
            ime.onStartInputView(info,false)
            val view=host.getChildAt(0) as Surface
            layout()
            if(kind==android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD){
                Assert.assertNull(view.holdVoice)
                Assert.assertNull(view.stroke)
                continue
            }
            Assert.assertNotNull(view.holdVoice)
            for((i,c) in "helo".withIndex()){
                val k=view.touchables.filterIsInstance<Face>().first {it.label==c.toString()}
                val parent=k.parent as View
                val x=parent.left+k.left+k.width*.5f
                val y=parent.top+k.top+k.height*.5f
                val e=MotionEvent.obtain(0,90L*i,if(i==0)0 else 2,x,y,0)
                view.dispatchTouchEvent(e);e.recycle()
                if(i==3) {
                    if(kind!=0) {
                        awaitWorker(30)
                        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                        Assert.assertTrue(((view.getChildAt(0) as ViewGroup).getChildAt(2) as Face).text.isNotBlank())
                        Assert.assertEquals("hello",view.glideWord.lowercase())
                    }
                    val up=MotionEvent.obtain(0,300,1,x,y,0)
                    view.dispatchTouchEvent(up);up.recycle()
                    Assert.assertTrue(view.glideWord.isEmpty())
                    view.touchables.filterIsInstance<Face>().first {it.label=="w"}.performClick()
                }
            }
            awaitWorker(30)
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            Assert.assertEquals("hellow",editor.text.toString().lowercase())
            tap("Delete")
            Assert.assertEquals("hello",editor.text.toString().lowercase())
            tap("Space") // deliberate boundary, never an eager swipe space
            view.times.clear()
            view.stroke!!(letters("helo"))
            tap("Delete")
            drain()
            Assert.assertEquals("hello ",editor.text.toString().lowercase())
            if(kind!=0){
                val pairs=prefs.getString("gesturePairs","")
                view.stroke!!(letters("helo"));drain()
                val chosen=alternate(view,0)
                Assert.assertEquals("hello "+chosen.lowercase(),editor.text.toString().lowercase())
                Assert.assertEquals(pairs,prefs.getString("gesturePairs",""))
                tap("w")
                Assert.assertEquals("hello "+chosen.lowercase()+"w",editor.text.toString().lowercase())
            }
        }
        editor.setText("")
        info.inputType=android.text.InputType.TYPE_CLASS_TEXT
        info.imeOptions=0
        ime.onStartInputView(info,false)
        layout()
        val active=host.getChildAt(0) as Surface
        val path=letters("helo")
        active.times.clear()
        // A loop can return to the same final key after the last preview.
        active.preview!!(letters("go"),emptyList());drain()
        Assert.assertNotNull(org.robolectric.util.ReflectionHelpers.getField<Any>(ime,"visibleGuess"))
        active.stroke!!(path);drain()
        Assert.assertEquals("hello",editor.text.toString().lowercase())
        tap("Delete")
        Assert.assertEquals("",editor.text.toString())
        active.stroke!!(path);drain()
        tap("Delete")
        val priorCount=prefs.getInt("swipeCount",0)
        type("jello")
        Assert.assertEquals(priorCount+2,prefs.getInt("swipeCount",0))
        Assert.assertTrue(prefs.getString("gesturePairs","")!!.contains("jello\thello\t"))
        active.stroke!!(path);drain()
        Assert.assertEquals("jello jello",editor.text.toString().lowercase())
        val count=prefs.getInt("swipeCount",0)
        val chosen=alternate(active,2)
        Assert.assertEquals("jello "+chosen.lowercase(),editor.text.toString().lowercase())
        Assert.assertEquals(count+1,prefs.getInt("swipeCount",0))
        Assert.assertTrue(prefs.getString("gesturePairs","")!!.lines().last().startsWith(chosen.lowercase()+"\tjello\t"))
        tap(".")
        Assert.assertEquals("jello "+chosen.lowercase()+".",editor.text.toString().lowercase())
        editor.setText("we like blorf today")
        editor.setSelection(8,13)
        for(c in "blurt")tap(c.toString())
        editor.setSelection(editor.length())
        ime.onUpdateSelection(13,13,editor.length(),editor.length(),-1,-1)
        drain()
        Assert.assertTrue(prefs.getString("events","")!!.contains("blurt\tblorf\t2"))
        editor.setText("we like watre now")
        editor.setSelection(editor.length())
        repeat(9){tap("Delete")}
        type("water")
        Assert.assertTrue(prefs.getString("events","")!!.contains("water\twatre\t2"))
        ime.onFinishInputView(true)
        service.destroy()
        activity.pause().stop().destroy()
    }
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test fun settingsScreen()=settingsScreen(2,390,"")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test fun lightSettingsScreen()=settingsScreen(1,360,"-light")
    private fun settingsScreen(mode:Int,width:Int,suffix:String) {
        val activity=Robolectric.buildActivity(Home::class.java)
        val ctx=activity.get()
        ctx.getSharedPreferences("keyboard",0).edit().putInt("theme",mode).commit()
        val model=java.io.File(ctx.noBackupFilesDir,"speech/lite").apply {mkdirs()}
        // UI-only fixture: exactly the catalog's real required role names,
        // disposable nonempty members and final ready marker. No recognizer
        // or real model data is used by this settings interaction test.
        val catalog=org.json.JSONArray(ctx.assets.open("speech.json").bufferedReader().use{it.readText()})
        val entry=(0 until catalog.length()).map{catalog.getJSONObject(it)}.single{it.getString("id")=="lite"}
        val files=entry.getJSONArray("files")
        for(i in 0 until files.length()){
            val role=files.getJSONArray(i).getString(1)
            model.resolve(role).writeText("synthetic-$role")
        }
        model.resolve("ready").writeText("lite")
        Assert.assertTrue(Speech(ctx).installed("lite"))
        ctx.getSharedPreferences("keyboard",0).edit().putString("speech","lite").commit()
        activity.setup()
        activity.windowFocusChanged(true)
        val root=ctx.findViewById<ViewGroup>(android.R.id.content)
        root.measure(View.MeasureSpec.makeMeasureSpec(ctx.dp(width),View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(ctx.dp(844),View.MeasureSpec.EXACTLY))
        root.layout(0,0,root.measuredWidth,root.measuredHeight)
        val b=android.graphics.Bitmap.createBitmap(root.width,root.height,android.graphics.Bitmap.Config.ARGB_8888)
        root.draw(android.graphics.Canvas(b))
        val file=java.io.File("build/reports/settings$suffix.png")
        file.parentFile?.mkdirs()
        file.outputStream().use {b.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)}
        fun descendants(v:View):List<View> = listOf(v)+if(v is ViewGroup)
            (0 until v.childCount).flatMap {descendants(v.getChildAt(it))} else emptyList()
        val all=descendants(root)
        val row=all.filterIsInstance<smallthingz.ui.components.NativeToggleRow>().first()
        val prefs=ctx.getSharedPreferences("keyboard",0)
        Assert.assertTrue(row.performClick())
        Assert.assertFalse(prefs.getBoolean("numbers",true))
        val removed=setOf("Forget learned words","Test microphone","Key previews","Adaptive keys","Glide typing",
            "Learn words","Sync vocabulary and training","Clipboard history","Spelling","Adaptive autocorrect","Remove speech model")
        Assert.assertFalse(all.any {it.contentDescription?.toString() in removed})
        val models=Speech(ctx).options
        val rows=all.filterIsInstance<smallthingz.ui.components.NativeSettingsRow>()
        for((id,label) in models){
            val item=rows.single {it.titleView.text.toString()==label.substringBefore(" · ")}
            val detail=label.substringAfter(" · ").replace(" MB","\u00a0MB")
            Assert.assertEquals(detail,item.detailView.text.toString())
            Assert.assertEquals(id=="lite",item.contentDescription.endsWith(", Active"))
            val action=descendants(item).filterIsInstance<ImageButton>().single()
            Assert.assertEquals(if(id=="lite")"Remove $label" else "Download $label",action.contentDescription)
            Assert.assertTrue(item.detailView.textSize<item.titleView.textSize)
            Assert.assertEquals(1,item.titleView.lineCount)
            Assert.assertEquals(1,item.detailView.lineCount)
        }
        val name=models.getValue("lite")
        val trash=all.single {it.contentDescription=="Remove $name"}
        val scroll=all.filterIsInstance<ScrollView>().first()
        scroll.scrollTo(0,scroll.getChildAt(0).height)
        root.draw(android.graphics.Canvas(b))
        java.io.File("build/reports/speech-models$suffix.png").outputStream().use {
            b.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)
        }
        scroll.scrollTo(0,0)
        Assert.assertTrue(trash.performClick())
        val dialog=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
        Assert.assertTrue(dialog.isShowing)
        dialog.getButton(android.content.DialogInterface.BUTTON_NEGATIVE).performClick()
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        Assert.assertTrue(model.resolve("ready").isFile)
        activity.windowFocusChanged(true)
        val logo=all.single {it is ImageView && it.contentDescription?.startsWith("About ")==true}
        Assert.assertTrue(logo.performClick())
        val about=org.robolectric.shadows.ShadowDialog.getLatestDialog()
        Assert.assertTrue(about.isShowing)
        val message=about.findViewById<android.widget.TextView>(android.R.id.message)!!.text.toString()
        Assert.assertTrue(message.contains("ItsMeSamey/mykb"))
        Assert.assertTrue(message.startsWith("Version "))
        val action=(about as android.app.AlertDialog).getButton(android.content.DialogInterface.BUTTON_POSITIVE)
        Assert.assertEquals("Repository",action.text.toString())
        about.dismiss()
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        activity.windowFocusChanged(true)
        val theme=all.filterIsInstance<smallthingz.ui.components.NativeThemeSelector>().single()
        val next=if(mode==2)1 else 2
        val selector=descendants(theme).filterIsInstance<smallthingz.ui.components.NativeChip>()[next]
        for(a in listOf(0,1)) {
            val e=MotionEvent.obtain(0,1,a,selector.width*.5f,selector.height*.5f,0)
            selector.dispatchTouchEvent(e)
            e.recycle()
        }
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(180,java.util.concurrent.TimeUnit.MILLISECONDS)
        Assert.assertEquals(next,prefs.getInt("theme",0))
        activity.pause().stop().destroy()
    }
    @Test fun incompleteSelectedSpeechModelShowsDownloadWithoutActiveOrDataMutation() {
        val activity=Robolectric.buildActivity(Home::class.java)
        val ctx=activity.get()
        val prefs=ctx.getSharedPreferences("keyboard",0)
        prefs.edit().putString("speech","lite").commit()
        val folder=java.io.File(ctx.noBackupFilesDir,"speech/lite").apply{mkdirs()}
        val marker=folder.resolve("ready")
        marker.writeText("lite")
        val speech=Speech(ctx)
        Assert.assertFalse(speech.installed("lite"))
        activity.setup()
        try{
            val root=ctx.findViewById<ViewGroup>(android.R.id.content)
            fun descendants(v:View):List<View> = listOf(v)+if(v is ViewGroup)
                (0 until v.childCount).flatMap{descendants(v.getChildAt(it))} else emptyList()
            val label=speech.options.getValue("lite")
            val row=descendants(root).filterIsInstance<smallthingz.ui.components.NativeSettingsRow>()
                .single{it.titleView.text.toString()==label.substringBefore(" · ")}
            Assert.assertFalse(row.contentDescription.toString().endsWith(", Active"))
            val action=descendants(row).filterIsInstance<ImageButton>().single()
            Assert.assertEquals("Download $label",action.contentDescription)
            Assert.assertEquals("lite",prefs.getString("speech",null))
            Assert.assertEquals("lite",marker.readText())
            Assert.assertEquals(setOf("ready"),folder.list()!!.toSet())
            Assert.assertFalse(speech.installed("lite"))
        }finally{activity.pause().stop().destroy()}
    }
    @Test fun removeSpeechModel() {
        val ctx=RuntimeEnvironment.getApplication()
        val speech=Speech(ctx)
        val dir=java.io.File(ctx.noBackupFilesDir,"speech")
        for(id in listOf("lite","live"))java.io.File(dir,id).apply {
            mkdirs()
            resolve("ready").writeText(id)
            for(role in listOf("encoder","decoder","joiner","tokens"))resolve(role).writeText("fixture")
        }
        // This mounted removal test uses disposable model member files,
        // not a real downloaded recognizer. Actual model selection validates
        // native weights and is qualified separately.
        ctx.getSharedPreferences("keyboard",0).edit().putString("speech","live").commit()
        fun remove(id:String):Boolean {
            var removed:Boolean?=null
            speech.remove(id){removed=it}
            repeat(200){
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                removed?.let {return it}
                Thread.sleep(5)
            }
            error("Removal timed out")
        }
        Assert.assertFalse(remove(""))
        Assert.assertFalse(remove(".."))
        Assert.assertTrue(remove("lite"))
        Assert.assertFalse(dir.resolve("lite").exists())
        Assert.assertTrue(speech.installed("live"))
        Assert.assertEquals("live",speech.active)
        Assert.assertTrue(remove("live"))
        Assert.assertTrue(speech.downloaded().isEmpty())
        Assert.assertEquals("",speech.active)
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
        val peer=Update(3,2,DoubleArray(79){.1})
        val a=Update.parse(peer.encode())!!
        Assert.assertEquals(.075,a.merge(DoubleArray(9),1)[0],1e-9)
        Assert.assertEquals(.05,a.merge(DoubleArray(6),2,9)[0],1e-9)
        Assert.assertNull(Update.parse(peer.encode().replaceFirst("0.1","NaN")))
        Assert.assertNull(Update.parse(peer.encode().replaceFirst("0.1","0.9")))
    }
}
