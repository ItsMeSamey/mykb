package dev.mykb

import kotlin.math.*

class Verifier {
    private var layers=listOf<DoubleArray>()
    fun load(lines:List<String>) {layers=lines.map {row->row.split(' ').map(String::toDouble).toDoubleArray()}}
    private val delta=DoubleArray(9)
    private var samples=0
    var peer=Update()
    fun snapshot()=Update(samples,0,delta+DoubleArray(6)).encode()
    fun confidence(p:String,w:String,count:Int,rival:Int,known:Boolean,label:Boolean?=null):Double {
        if(layers.isEmpty() || p.isEmpty() || w.isEmpty()) return 0.0
        fun bit(b:Boolean)=if(b)1.0 else 0.0
        val i=p.commonPrefixWith(w).length
        val same=p.length==w.length
        val swap=same && i+1<p.length && p[i]==w[i+1] && p[i+1]==w[i]
        var x=doubleArrayOf(ln1p(count.toDouble())/10,ln1p(rival.toDouble())/10,min(1.0,p.length/10.0),
            i.toDouble()/p.length,bit(swap),bit(p.length<w.length),bit(p.length>w.length),
            if(same && !swap && i<p.length) distance(p[i],w[i])/8 else 0.0,bit(i>0),bit(p.last()==w.last()),bit('\'' in w),bit(known))
        for(layer in layers) {
            val n=layer.size/(x.size+1)
            if(n==1) {
                // Normalized logistic gradient on the output layer. Limit logit drift.
                val h=x+1.0
                val norm=sqrt(h.sumOf {it*it})
                val base=h.indices.sumOf {layer[it]*h[it]}
                val params=if(label==null) peer.merge(delta,samples) else delta
                val shift=h.indices.sumOf {params[it]*h[it]}/norm
                val prob=1/(1+exp(-base-shift))
                if(label!=null) {
                    samples=min(256,samples+1)
                    val step=.18*(bit(label)-prob)/norm
                    for(k in h.indices) delta[k]=(.997*delta[k]+step*h[k]).coerceIn(-.18,.18)
                }
                return prob
            }
            x=DoubleArray(n) { j->
                var z=layer[n*x.size+j]
                for(k in x.indices) z+=layer[j*x.size+k]*x[k]
                if(n>1) max(0.0,z) else z
            }
        }
        return 1/(1+exp(-x.single()))
    }
}

data class Fix(val typed:String,val word:String,val score:Double)
fun shouldFix(score:Double,limit:Double,opportunity:Int)=
    score>=limit || (opportunity>0 && opportunity%100==0 && score>=max(.94,limit-.015))
fun thresholdAfter(limit:Double,accepted:Boolean)=(limit+if(accepted) -.002 else .02).coerceIn(.94,.9999)
