package dev.mykb

// A peer replaces only its own snapshot. Never re-export imported evidence.
const val MODEL = "fed1-8082d66f-501ff53b-ed6a7b0d-c1c3e712"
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
    val fix = old.takeIf { near(it.lowercase(),raw.lowercase()) }.orEmpty()
    return Example(phrase,fix,if (accepted) 3 else if (fix.isNotEmpty()) 2 else 1)
}
private fun List<String>.takeLastWhileValid() = asReversed().takeWhile { valid.matches(it) }.reversed()

fun near(a:String,b:String):Boolean {
    if (minOf(a.length,b.length)<2 || a==b || kotlin.math.abs(a.length-b.length)>1) return false
    val i=a.commonPrefixWith(b).length
    return when {
        a.length>b.length -> a.removeRange(i,i+1)==b
        b.length>a.length -> b.removeRange(i,i+1)==a
        else -> a.drop(i+1)==b.drop(i+1) ||
            (i+1<a.length && a[i]==b[i+1] && a[i+1]==b[i] && a.drop(i+2)==b.drop(i+2))
    }
}

fun snapshot(events:String):String {
    val sums=linkedMapOf<String,Int>()
    for (line in events.lineSequence()) {
        val e=Example.parse(line) ?: continue
        val key=e.word+"\t"+e.typo
        sums[key]=minOf(32,(sums.remove(key) ?: 0)+e.weight)
    }
    return sums.entries.toList().takeLast(512).joinToString("\n") { it.key+"\t"+it.value }
}
fun compatible(version:String,rows:String) = version==MODEL && rows.length<=36000 &&
    (rows.isEmpty() || rows.lines().let { it.size<=512 && it.all { row -> Example.parse(row,true)!=null } })

// Only local updates are exported. Replacing a peer snapshot is idempotent.
data class Update(val n:Int=0,val swipes:Int=0,val values:DoubleArray=DoubleArray(15)) {
    fun encode()="$n $swipes "+values.joinToString(" ")
    fun merge(local:DoubleArray,count:Int,start:Int=0):DoubleArray {
        val remote=if(start==0) n else swipes
        if(remote==0) return local
        val share=remote.toDouble()/(remote+count.coerceIn(0,256))
        return DoubleArray(local.size){i->local[i]+share*(values[start+i]-local[i])}
    }
    companion object {
        fun parse(line:String):Update? {
            if(line.length>768) return null
            val a=line.split(' ')
            if(a.size!=17) return null
            val n=a[0].toIntOrNull() ?: return null
            val k=a[1].toIntOrNull() ?: return null
            if(n !in 0..256 || k !in 0..256) return null
            val v=DoubleArray(15)
            for(i in v.indices) {
                val x=a[i+2].toDoubleOrNull() ?: return null
                val limit=if(i<9) {if(n==0) 0.0 else .18} else if(k==0) 0.0 else .5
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
    return Update(net.n,p.getInt("swipeCount",0),net.values.take(9).toDoubleArray()+swipe)
}
