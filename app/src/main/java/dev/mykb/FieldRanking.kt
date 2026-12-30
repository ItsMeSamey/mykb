package dev.mykb

// Stable top three: each matching field is scored once, and equal scores
// retain the same encounter order as sortedByDescending. Never retain all
// matching field values or re-read their nested account counts in comparisons.
internal fun topFieldMatches(candidates:Iterator<String>,prefix:String,score:(String)->Int):List<String>{
    val names=arrayOfNulls<String>(3)
    val scores=IntArray(3)
    var size=0
    while(candidates.hasNext()){
        val text=candidates.next()
        if(!text.startsWith(prefix,true) || text==prefix)continue
        val value=score(text)
        var index=0
        while(index<size && scores[index]>=value)index++
        if(index==names.size)continue
        if(size<names.size)size++
        for(i in size-1 downTo index+1){
            names[i]=names[i-1];scores[i]=scores[i-1]
        }
        names[index]=text;scores[index]=value
    }
    return List(size){names[it]!!}
}
