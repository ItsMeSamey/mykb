package dev.mykb

// A peer replaces only its own snapshot. Never re-export imported evidence.
const val MODEL = "count2-93e8140c-95138855"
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
