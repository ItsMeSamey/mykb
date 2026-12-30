package dev.mykb

/** Main-thread wake admission. A provider wake is only an authenticated
 * hint; the following Offer captures the actual current values. Keep one
 * in-flight owner and one fresh later hint, not an unbounded work queue.
 * A retired owner may complete its original ticket but cannot admit work. */
internal class SharingWakeState<O:Any> {
    internal class Ticket<O:Any>(val owner:O)
    private var owner:O?=null
    private var active:Ticket<O>?=null
    private var deferred:O?=null

    fun bind(next:O?) {
        if(owner===next)return
        owner=next
        deferred=null
    }

    fun request(original:O):Ticket<O>? {
        if(owner!==original)return null
        if(active!=null){
            deferred=original
            return null
        }
        return Ticket(original).also{active=it}
    }

    fun complete(ticket:Ticket<O>):O? {
        if(active!==ticket)return null
        active=null
        val next=deferred
        deferred=null
        return next?.takeIf{owner===it}
    }
}
