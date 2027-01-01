package dev.mykb

/** The three display candidates in semantic rank order, not their visual order.
 * Rank context includes any logical deferred separator. No changes to visual keys. */
internal fun expectedLetters(rankContext:String,ranked:List<String>):String {
    val p=prefix(rankContext).lowercase()
    val result=StringBuilder(3)
    for(i in 0 until minOf(3,ranked.size)){
        val word=ranked[i].lowercase()
        if(!word.startsWith(p))continue
        val key=word.getOrNull(p.length) ?: continue
        if(key in 'a'..'z' && result.indexOf(key)<0) result.append(key)
    }
    return result.toString()
}
