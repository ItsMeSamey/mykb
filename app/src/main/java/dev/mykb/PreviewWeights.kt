package dev.mykb

// Owned by the serial prediction worker. Only the decoded network is
// reusable. Local corrections and their weight can change on each swipe.
internal class PreviewWeights {
    private var encoded=""
    private var remote:Update?=null

    fun merge(line:String,local:DoubleArray,count:Int):DoubleArray {
        if(line.length>3072)return local
        if(line!=encoded){
            remote=Update.parse(line)
            encoded=line
        }
        return remote?.merge(local,count,9) ?: local
    }
}
