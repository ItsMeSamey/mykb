package dev.mykb

import java.util.UUID

/** An empty never-published local word set is not a new upload. An empty
 * replacement of a previously acknowledged nonempty set remains work. */
internal fun unsentTrainingWords(rowsPresent:Boolean, digest:String, receipt:String):Boolean =
    (rowsPresent || receipt.isNotEmpty()) && digest!=receipt

/** Keep migration/uncertain original rows eligible for the Wi-Fi job, but
 * do not create an archive merely to test for work in a clipboard exchange. */
internal fun unadoptedTrainingArchive(origin:String?,through:Long,legacyRows:Boolean):Boolean {
    if(through!=0L)return true
    if(origin==null)return legacyRows
    return !runCatching{UUID.fromString(origin).toString()==origin}.getOrDefault(false)
}

/** Local feature batches and unacknowledged words take priority. The archive
 * check is lazy and isolated from the Batches monitor. */
internal inline fun needMeteredTrainingTransfer(localPending:Boolean,archivePending:()->Boolean):Boolean =
    localPending || archivePending()

internal enum class ArchiveDemand { PENDING, SETTLED, UNADOPTED }

/** Cache metadata only, never learning rows. The caller owns the exact
 * SQLite incarnation and invalidates before every supported mutation.
 * Unknown observation is not cached and is never treated as settled. */
internal class ArchiveDemandMemo<K:Any> {
    private var entry:Pair<K,ArchiveDemand>?=null
    fun invalidate(){entry=null}
    fun observe(key:K,read:()->ArchiveDemand?):ArchiveDemand? {
        entry?.let{if(it.first==key)return it.second}
        entry=null
        return read()?.also{entry=key to it}
    }
}
