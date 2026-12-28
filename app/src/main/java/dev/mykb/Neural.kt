package dev.mykb

import kotlin.math.*


data class Fix(val typed:String,val word:String,val score:Double)
fun shouldFix(score:Double,limit:Double,opportunity:Int)=
    score>=limit || (opportunity>0 && opportunity%100==0 && score>=max(.94,limit-.015))
fun thresholdAfter(limit:Double,accepted:Boolean)=(limit+if(accepted) -.002 else .02).coerceIn(.94,.9999)
