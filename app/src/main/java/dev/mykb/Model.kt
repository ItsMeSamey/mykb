package dev.mykb


private val token = java.util.regex.Pattern.compile("[\\p{L}]+(?:['’][\\p{L}]+)*")
private val sentenceEnds = charArrayOf('.', '!', '?', '\n')

fun prefix(text: String): String {
    val words = token.matcher(text)
    while (words.find()) if (words.end() == text.length) return words.group()
    return ""
}

internal fun context(text: String): String {
    val words = token.matcher(text).region(text.lastIndexOfAny(sentenceEnds) + 1, text.length)
    val recent = ArrayDeque<String>(3)
    while (words.find()) {
        if (recent.size == 3) recent.removeFirst()
        recent.addLast(words.group())
    }
    return recent.joinToString(" ") { it.lowercase() }
}

// JNI copies these 79 floats synchronously. Fill the exact concatenation in
// its final representation, retaining the peer blend's double arithmetic.
internal fun rankParameters(peer:Update,delta:DoubleArray,learned:DoubleArray,samples:Int,swipe:DoubleArray?=null):FloatArray {
    require(delta.size==9 && learned.size==64 && (swipe==null || swipe.size==6))
    val result=FloatArray(79)
    val remote=peer.n
    val share=if(remote==0)0.0 else remote.toDouble()/(remote+samples.coerceIn(0,256))
    for(i in delta.indices)result[i]=(if(remote==0)delta[i] else delta[i]+share*(peer.values[i]-delta[i])).toFloat()
    if(swipe!=null)for(i in swipe.indices)result[i+9]=swipe[i].toFloat()
    for(i in learned.indices)result[i+15]=(if(remote==0)learned[i] else learned[i]+share*(peer.values[i+15]-learned[i])).toFloat()
    return result
}

class Model : AutoCloseable {
    companion object {
        internal fun ensureNativeLoaded() = Unit
        init {
            if(System.getProperty("java.vm.name")=="Dalvik") System.loadLibrary("mykb")
            else {
                val temp=java.io.File.createTempFile("mykb",".so")
                temp.deleteOnExit()
                java.io.File("build/neural/libmykb.so").copyTo(temp,true)
                System.load(temp.absolutePath)
            }
        }
    }
    private external fun openNet(weights:Array<ByteArray>?,generation:String):Long
    private external fun improvesThirdNet(h:Long,path:FloatArray,a:String,b:String,c:String,extra:String):Boolean
    internal fun improvesThird(path:FloatArray,words:List<SwipeWord>,extra:String)=
        handle!=0L && words.size==3 && improvesThirdNet(handle,path,words[0].word,words[1].word,words[2].word,extra)
    private external fun closeNet(h:Long)
    private external fun updateNet(h:Long,before:String,word:String,old:String,n:Int,peer:Boolean,path:FloatArray?):Boolean
    private external fun rankNet(h:Long,before:String,p:String,mode:Int,d:FloatArray,path:FloatArray?,only:String):String
    private external fun evidenceNet(h:Long,before:String,word:String,old:String,n:Int,path:FloatArray?):ByteArray
    private external fun installNet(h:Long,blob:ByteArray):Boolean
    external fun fitNet(blob:ByteArray,batch:ByteArray):ByteArray?
    val ready get()=handle!=0L
    fun install(blob:ByteArray)=ready && installNet(handle,blob)
    fun evidence(e:Example,path:FloatArray?=null)=if(!ready)ByteArray(0) else evidenceNet(handle,
        e.phrase.substringBeforeLast(' ',"").substringAfterLast(' ').lowercase(),
        e.word.lowercase(),e.typo.lowercase(),e.weight,path)
    fun trainingRows(e:Example)=buildList {
        val word=e.word.lowercase()
        if(' ' in e.phrase)add(evidence(e.copy(typo="")))
        add(evidence(e.copy(typo=e.typo.ifEmpty {word})))
        if(word.length>1)add(evidence(Example(word,"",e.weight)))
    }
    private external fun adapter(h:Long):FloatArray
    private var learned=DoubleArray(64)
    private var handle=0L
    var modelId=ModelIdentity.legacy
        private set
    override fun close() {
        val old=handle
        handle=0
        if(old!=0L)closeNet(old)
    }
    protected fun finalize(){close()}
    private val spelling=mutableMapOf<String,String>()
    private val variants=mutableMapOf<String,MutableMap<String,Int>>()
    private fun cue(before:String,word:String)=before.substringAfterLast(' ')+"|"+word.lowercase().replace("'","")
    private val delta=DoubleArray(9)
    private var samples=0
    private var peer=Update()
    fun seed(generation:String=ModelIdentity.legacy,open:(String)->java.io.InputStream) {
        check(handle==0L)
        handle=openNet(null,generation)
        if(handle==0L) handle=openNet(arrayOf("context.bin","letters.bin","trace.bin","fusion.bin","words.bin").map { name->
            open(name).use {it.readBytes()}
        }.toTypedArray(),generation)
        if(handle!=0L)modelId=generation
    }
    private fun rank(before:String,p:String,mode:Int,path:FloatArray?=null,swipe:DoubleArray?=null,only:String=""):List<SwipeWord>{
        if(handle==0L)return emptyList()
        return rankNet(handle,before,p,mode,rankParameters(peer,delta,learned,samples,swipe),path,only)
            .lineSequence().filter {it.isNotEmpty()}.map {
                val row=it.split(' ')
                SwipeWord(row[0],DoubleArray(6){i->row[i+2].toDouble()},row[1].toDouble())
            }.toList()
    }
    fun observe(e:Example,peer:Boolean=false) {
        val w=e.word.lowercase()
        if(w.isEmpty() || handle==0L)return
        val before=context(e.phrase.dropLast(e.word.length))
        val known=updateNet(handle,before,w,e.typo.lowercase(),e.weight,peer,null)
        // Sentence starts and Caps Lock are editor state, not dictionary spelling.
        if(!known && e.word.any(Char::isLowerCase))spelling[w]=e.word
        if(' ' in e.phrase && w.length in 2..12){
            val counts=variants.getOrPut(cue(before,w)){mutableMapOf()}
            counts[e.word]=(counts[e.word] ?: 0)+e.weight
        }
        if(!peer && ' ' in e.phrase) {
            val a=adapter(handle)
            learned=DoubleArray(64){a[it].toDouble()}
            samples=minOf(256,samples+1)
        }
    }
    fun learn(text:String) = observe(Example(text))
    fun display(word:String)=spelling[word] ?: word
    fun suggest(text:String,correct:Boolean=true):List<String>{
        val raw=prefix(text)
        val p=raw.lowercase()
        val before=context(text.dropLast(raw.length))
        val words=rank(before,p,0).filter {correct || it.word.startsWith(p)}.map {
            val w=display(it.word)
            if(raw.firstOrNull()?.isUpperCase()==true)w.replaceFirstChar(Char::uppercaseChar) else w
        }
        val contextual=variants[cue(before,p)]?.entries?.sortedByDescending {it.value}?.map {it.key}.orEmpty()
        val alternatives=when(p){
            "id" -> listOf("ID","I'd")
            "imo" -> listOf("IMO","imo")
            else -> emptyList()
        }
        return (contextual+alternatives+words).distinct().take(3)
    }
    fun fix(text:String):Fix? {
        val raw=prefix(text)
        val left=text.dropLast(raw.length)
        if(raw.length<3 || raw.drop(1).any {it.isUpperCase()} || raw.any {it.lowercaseChar() !in 'a'..'z'} ||
            left.lastOrNull()?.isWhitespace()==false)return null
        return rank(context(left),raw.lowercase(),1).firstOrNull()?.let {Fix(raw,it.word,it.score)}
    }
    fun snapshotNet()=Update(samples,0,delta+DoubleArray(6)+learned).encode()
    fun peerNet(update:Update){peer=update}
    fun feedback(typed:String,word:String,yes:Boolean){
        val hit=rank("",typed.lowercase(),1).firstOrNull() ?: return
        val gradient=.12*((if(yes && hit.word==word.lowercase())1.0 else 0.0)-hit.score)
        val x=hit.x+doubleArrayOf(1.0,hit.x[0],hit.x[3])
        for(i in delta.indices)delta[i]=(.997*delta[i]+gradient*x[i]).coerceIn(-.18,.18)
        samples=minOf(256,samples+1)
    }
    fun loadRepair(row:String) {
        val fields=row.split('\t')
        if(fields.size!=4 || handle==0L)return
        val shape=fields[3].split(' ').mapNotNull {it.toIntOrNull()?.div(1000f)}
        if(shape.size==65)updateNet(handle,"",fields[0],fields[1],0,false,shape.toFloatArray())
    }
    fun trace(keys:String)=swipe(letters(keys),DoubleArray(6)).map {it.word}
    fun swipe(path:List<Pair<Double,Double>>,delta:DoubleArray,times:List<Long> = emptyList()):List<SwipeWord> {
        val input=sample(path,times) ?: return emptyList()
        return swipe(input,delta)
    }
    fun swipe(input:FloatArray,delta:DoubleArray)=rank("","",2,input,delta)
    fun replay(path:List<Pair<Double,Double>>,word:String,delta:DoubleArray,times:List<Long> = emptyList())=
        sample(path,times)?.let {rank("","",2,it,delta,word).firstOrNull()}
}
