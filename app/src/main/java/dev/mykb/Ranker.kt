package dev.mykb


import kotlin.math.*

private val positions = buildMap {
    listOf("qwertyuiop","asdfghjkl","zxcvbnm").forEachIndexed { y,row ->
        row.forEachIndexed { x,c -> put(c,x+(10-row.length)*.5 to y.toDouble()) }
    }
}
data class SwipeWord(val word:String,val x:DoubleArray,val score:Double)
fun letters(s:String)=s.mapNotNull {positions[it]}
fun sample(path:List<Pair<Double,Double>>,times:List<Long> = emptyList()):FloatArray? {
    if(path.size<2)return null
    val timed=times.size==path.size && times.last()>times.first()
    fun at(i:Int)=if(timed) (times[i]-times.first()).toDouble() else 80.0*i
    val duration=at(path.lastIndex)
    val out=FloatArray(65)
    out[64]=(duration/1000).toFloat()
    // Coalesced events may share either endpoint timestamp.
    out[0]=path.first().first.toFloat()
    out[32]=path.first().second.toFloat()
    out[31]=path.last().first.toFloat()
    out[63]=path.last().second.toFloat()
    var j=1
    for(i in 1..30) {
        val target=i*duration/31
        while(j<path.lastIndex && target>=at(j))j++
        val t=((target-at(j-1))/(at(j)-at(j-1)).coerceAtLeast(.001)).coerceIn(0.0,1.0)
        val a=path[j-1];val b=path[j]
        out[i]=(a.first+(b.first-a.first)*t).toFloat()
        out[32+i]=(a.second+(b.second-a.second)*t).toFloat()
    }
    return out
}
// One bounded pairwise logistic step when the writer chooses a different swipe.
fun adapt(delta:DoubleArray,chosen:SwipeWord,other:SwipeWord):DoubleArray {
    val rate=.045/(1+exp(chosen.score-other.score))
    return DoubleArray(delta.size) { i -> (delta[i]*.998+rate*(chosen.x[i]-other.x[i])).coerceIn(-.5,.5) }
}
