package dev.mykb

import de.bwaldvogel.liblinear.*
import kotlin.math.*

private val positions = buildMap {
    listOf("qwertyuiop","asdfghjkl","zxcvbnm").forEachIndexed { y,row ->
        row.forEachIndexed { x,c -> put(c,x+(10-row.length)*.5 to y.toDouble()) }
    }
}
fun distance(a:Char,b:Char):Double {
    val x=positions[a] ?: return 2.0
    val y=positions[b] ?: return 2.0
    return hypot(x.first-y.first,x.second-y.second)
}
private fun nodes(x:DoubleArray) = Array<Feature>(x.size) { FeatureNode(it+1,x[it]) }

// Pairwise ranking. The training buffer never contains full editor text.
class Ranker(private val words:Map<String,Int>) {
    private val samples=ArrayDeque<Pair<String,String>>()
    private var fit:de.bwaldvogel.liblinear.Model?=null
    private var added=0
    private fun candidates(p:String):Set<String> = buildSet {
        if(p.length !in 3..20) return@buildSet
        fun candidate(w:String) { if(w!=p && w in words) add(w) }
        for(i in 0..p.length) {
            val left=p.take(i)
            val right=p.drop(i)
            if(right.isNotEmpty()) candidate(left+right.drop(1))
            if(right.length>=2) candidate(left+right[1]+right[0]+right.drop(2))
            for(c in "abcdefghijklmnopqrstuvwxyz'") {
                candidate(left+c+right)
                if(right.isNotEmpty() && (distance(p[i],c)<1.9 || c=='\'')) candidate(left+c+right.drop(1))
            }
        }
    }
    private fun features(p:String,w:String):DoubleArray {
        val i=p.commonPrefixWith(w).length
        val same=p.length==w.length
        val swap=same && i+1<p.length && p[i]==w[i+1] && p[i+1]==w[i]
        return doubleArrayOf(ln1p((words[w] ?: 0).toDouble()), i.toDouble()/p.length,
            if(swap) 1.0 else 0.0, if(same && !swap && i<p.length) distance(p[i],w[i]) else 0.0,
            if(w.length<p.length) 1.0 else 0.0, if(w.first()==p.first()) 1.0 else 0.0,
            if(w.last()==p.last()) 1.0 else 0.0, if('\'' in w) 1.0 else 0.0)
    }
    fun record(e:Example) {
        val w=e.word.lowercase()
        val typed=when {
            e.typo.isNotEmpty() -> e.typo.lowercase()
            e.weight==3 && w.length>=4 -> w.dropLast(1)
            else -> return
        }
        if(typed.length<3 || typed==w) return
        if(samples.size>=768) samples.removeFirst()
        samples.addLast(typed to w)
        added++
    }
    fun train(seed:List<String> = emptyList()) {
        if(fit==null) {
            for((i,w) in seed.withIndex()) {
                if(w.length !in 4..10) continue
                val j=1+i%(w.length-2)
                val p=when(i%4) {
                    0 -> w.removeRange(j,j+1)
                    1 -> w.take(j)+w[j+1]+w[j]+w.drop(j+2)
                    2 -> w.take(j)+w[j]+w.drop(j)
                    else -> w.replaceRange(j,j+1,positions.keys.first { distance(w[j],it) in 0.5..1.3 }.toString())
                }
                if(p!=w) samples.addLast(p to w)
                if(samples.size>=400) break
            }
        } else if(added<24) return
        val x=mutableListOf<Array<Feature>>()
        val y=mutableListOf<Double>()
        for((p,target) in samples) {
            val yes=features(p,target)
            val rivals=candidates(p).filter { it!=target }.sortedByDescending { words[it] }.take(4)
            for (r in rivals) {
                val no=features(p,r)
                for(sign in listOf(1.0,-1.0)) {
                    x.add(nodes(DoubleArray(yes.size) { sign*(yes[it]-no[it]) }))
                    y.add(sign)
                }
            }
        }
        if(x.isEmpty()) return
        val data=Problem().apply {
            l=x.size; n=x.first().size
            this.x=x.toTypedArray(); this.y=y.toDoubleArray()
        }
        Linear.disableDebugOutput()
        fit=Linear.train(data,Parameter(SolverType.L2R_LR,1.0,0.01))
        added=0
    }
    fun byFrequency(p:String)=candidates(p).sortedByDescending { words[it] }.take(3)
    fun corrections(p:String,context:(String)->Double):List<String> {
        val m=fit ?: return emptyList()
        return byFrequency(p).map { w ->
            val score=DoubleArray(2)
            Linear.predictValues(m,nodes(features(p,w)),score)
            w to (score[0]+ln1p(500*context(w)))
        }.sortedByDescending { it.second }.map { it.first }
    }
}

data class SwipeWord(val word:String,val x:DoubleArray,val score:Double)

fun sample(path:List<Pair<Double,Double>>):DoubleArray? {
    if(path.size<2) return null
    val sums=DoubleArray(path.size)
    for(i in 1 until path.size) sums[i]=sums[i-1]+hypot(path[i].first-path[i-1].first,path[i].second-path[i-1].second)
    if(sums.last()<.01) return null
    var j=1
    return DoubleArray(32) { i ->
        val at=(i/2)*sums.last()/15
        while(j<sums.lastIndex && at>=sums[j]) j++
        val a=path[j-1]; val b=path[j]
        val t=(at-sums[j-1])/(sums[j]-sums[j-1]).coerceAtLeast(.00001)
        if(i%2==0) a.first+(b.first-a.first)*t else a.second+(b.second-a.second)*t
    }
}

class Glide(private val words:Map<String,Int>) {
    // Group equal endpoints so each live frame can skip distant paths in bulk.
    private val paths=HashMap<Pair<Char,Char>,MutableMap<String,DoubleArray>>()
    private lateinit var layers:List<DoubleArray>
    private lateinit var prior:DoubleArray
    fun seed(line:String,weights:String) {
        prior=weights.trim().split(" ").map {it.toDouble()}.toDoubleArray()
        layers=line.trim().lines().map {row->row.split(" ").map {it.toDouble()}.toDoubleArray()}
        words.keys.forEach(::add)
    }
    fun add(w:String) {
        if(w.length !in 2..32)return
        val keys=java.text.Normalizer.normalize(w,java.text.Normalizer.Form.NFD)
            .filterNot {it=='\'' || it=='’' || it.category==CharCategory.NON_SPACING_MARK}
        if(keys.length<2 || !keys.all {it in positions})return
        val group=paths.getOrPut(keys.first() to keys.last()){linkedMapOf()}
        if(w !in group)sample(letters(keys))?.let {group[w]=it}
    }
    fun letters(s:String)=s.mapNotNull {positions[it]}
    private fun score(features:DoubleArray):Double {
        var x=features
        for(layer in layers) {
            val n=layer.size/(x.size+1)
            x=DoubleArray(n) { j ->
                var z=layer[x.size*n+j]
                for(i in x.indices) z+=x[i]*layer[i*n+j]
                if(n==1) z else max(0.0,z)
            }
        }
        return x[0]+prior.indices.sumOf {prior[it]*features[it]}
    }
    fun decode(trace:List<Pair<Double,Double>>, adjustment:DoubleArray,personal:Map<String,Int>,only:String?=null,times:List<Long> = emptyList()):List<SwipeWord> {
        val input=sample(trace) ?: return emptyList()
        val best=mutableListOf<SwipeWord>()
        val timed=times.size==trace.size && times.last()-times.first()>=60
        val duration=if(timed)(times.last()-times.first()).coerceAtMost(2000L) else 0L
        // A pause near a key is stronger evidence than crossing it in transit.
        val dwell=if(timed) (1..trace.lastIndex).mapNotNull {i->
            val dt=(times[i]-times[i-1]).coerceIn(0,120)
            val a=trace[i-1];val b=trace[i]
            if(dt<16 || hypot(b.first-a.first,b.second-a.second)>.28)null else
                positions.minByOrNull {(_,v)->hypot(v.first-b.first,v.second-b.second)}?.key?.let {it to dt}
        }.groupBy({it.first},{it.second}).mapValues {it.value.sum().coerceAtMost(150)} else emptyMap()
        if(only!=null) add(only)
        for(group in paths.values) {
            val edge=group.values.firstOrNull() ?: continue
            fun error(i:Int):Double {val d=edge[i]-input[i];return d*d}
            val first=error(0)+error(1)
            val last=error(30)+error(31)
            if(only==null && first+last>16)continue
            if(only!=null && only !in group)continue
            candidate@ for((w,path) in group) {
                if(only!=null && only!=w)continue
                fun sq(i:Int):Double {val d=path[i]-input[i];return d*d}
                var sum=0.0;var worst=0.0;var diff=0.0
                var start=0.0;var mid=0.0;var end=0.0;var dy=0.0
                for(i in 0..30 step 2) {
                    val e=sq(i)+sq(i+1)
                    sum+=e
                    if(only==null && sum>64)continue@candidate
                    worst=max(worst,e)
                    dy+=path[i+1]-input[i+1]
                    when(i){in 4..10->start+=e;in 12..18->mid+=e;in 20..26->end+=e}
                    if(i>0) for(k in i..i+1) {
                        val d=path[k]-input[k]-path[k-2]+input[k-2]
                        diff+=d*d
                    }
                }
                val x=doubleArrayOf(sqrt(first),sqrt(last),sqrt(sum/16),sqrt(worst),sqrt(diff/15),ln1p((words[w] ?: 0).toDouble()),
                    sqrt(start/4),sqrt(mid/4),sqrt(end/4),abs(path[0]-input[0]),abs(path[30]-input[30]),abs(dy/16))
                val tempo=if(!timed)0.0 else {
                    val expected=70.0+42.0*w.length
                    val pauses=dwell.entries.sumOf { (letter,ms)->if(letter in w) ms*.004 else -ms*.005 }
                    pauses.coerceIn(-1.6,1.6)-.32*abs(ln(duration/expected))
                }
                val score=score(x)+tempo+adjustment.indices.sumOf { x[it]*adjustment[it] }+ln1p((personal[w] ?: 0).toDouble())
                if(best.size==3 && score<=best.last().score) continue
                best.add(SwipeWord(w,x,score))
                best.sortByDescending {it.score}
                if(best.size>3) best.removeAt(3)
            }
        }
        return best
    }
}

// One bounded pairwise logistic step when the writer chooses a different swipe.
fun adapt(delta:DoubleArray,chosen:SwipeWord,other:SwipeWord):DoubleArray {
    val rate=.045/(1+exp(chosen.score-other.score))
    return DoubleArray(delta.size) { i -> (delta[i]*.998+rate*(chosen.x[i]-other.x[i])).coerceIn(-.5,.5) }
}
