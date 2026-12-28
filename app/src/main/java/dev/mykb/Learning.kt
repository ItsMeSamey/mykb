package dev.mykb

// A peer replaces only its own snapshot. Never re-export imported evidence.
const val MODEL = "fed2-open20"
private val valid = Regex("[\\p{L}][\\p{L}'’]{0,31}")
data class Example(val phrase:String, val typo:String="", val weight:Int=1) {
    val word get() = phrase.substringAfterLast(' ')
    fun line() = "$phrase\t$typo\t$weight"
    companion object {
        fun parse(s:String, shared:Boolean=false): Example? {
            val p = s.split('\t')
            if (p.size!=3 || p[0].length>98 || p[0].split(' ').any { !valid.matches(it) } ||
                shared && ' ' in p[0] || p[1].isNotEmpty() && !valid.matches(p[1])) return null
            val n = p[2].toIntOrNull() ?: return null
            return if (n in 1..(if(shared) 32 else 3)) Example(p[0],p[1],n) else null
        }
    }
}

fun example(text:String, old:String, accepted:Boolean): Example? {
    val raw = prefix(text)
    if (!valid.matches(raw) || text.dropLast(raw.length).lastOrNull()?.let { !it.isWhitespace() && it !in "(“\"" } == true) return null
    val words = text.split(Regex("[.!?\\n]")).last().trim().split(Regex("\\s+")).takeLast(3)
    val phrase = words.takeLastWhileValid().joinToString(" ")
    if (phrase.isEmpty()) return null
    val fix = old.takeIf { valid.matches(it) && !it.equals(raw,true) }.orEmpty()
    return Example(phrase,fix,if (accepted) 3 else if (fix.isNotEmpty()) 2 else 1)
}
private fun List<String>.takeLastWhileValid() = asReversed().takeWhile { valid.matches(it) }.reversed()


fun snapshot(events:String):String {
    val sums=linkedMapOf<String,Int>()
    for (line in events.lineSequence()) {
        val e=Example.parse(line) ?: continue
        val key=e.word+"\t"+e.typo
        sums[key]=minOf(32,(sums.remove(key) ?: 0)+e.weight)
    }
    return sums.entries.toList().takeLast(2048).joinToString("\n") { it.key+"\t"+it.value }
}
fun compatible(version:String,rows:String) = version==MODEL && rows.length<=280000 &&
    (rows.isEmpty() || rows.lines().let { it.size<=2048 && it.all { row -> Example.parse(row,true)!=null } })

// Only local updates are exported. Replacing a peer snapshot is idempotent.
data class Update(val n:Int=0,val swipes:Int=0,val values:DoubleArray=DoubleArray(79)) {
    fun encode()="$n $swipes "+values.joinToString(" ")
    fun merge(local:DoubleArray,count:Int,start:Int=0):DoubleArray {
        val remote=if(start!=9) n else swipes
        if(remote==0) return local
        val share=remote.toDouble()/(remote+count.coerceIn(0,256))
        return DoubleArray(local.size){i->local[i]+share*(values[start+i]-local[i])}
    }
    companion object {
        fun parse(line:String):Update? {
            if(line.length>3072) return null
            val a=line.split(' ')
            if(a.size!=81) return null
            val n=a[0].toIntOrNull() ?: return null
            val k=a[1].toIntOrNull() ?: return null
            if(n !in 0..256 || k !in 0..256) return null
            val v=DoubleArray(79)
            for(i in v.indices) {
                val x=a[i+2].toDoubleOrNull() ?: return null
                val limit=if(i<9) {if(n==0) 0.0 else .18} else if((if(i<15)k else n)==0) 0.0 else .5
                if(!x.isFinite() || kotlin.math.abs(x)>limit) return null
                v[i]=x
            }
            return Update(n,k,v)
        }
    }
}
fun localUpdate(p:android.content.SharedPreferences):Update {
    val net=Update.parse(p.getString("trained","")!!) ?: Update()
    val swipe=DoubleArray(6){p.getFloat("swipe$it",0f).toDouble()}
    return Update(net.n,p.getInt("swipeCount",0),net.values.copyOf().apply {swipe.copyInto(this,9)})
}
