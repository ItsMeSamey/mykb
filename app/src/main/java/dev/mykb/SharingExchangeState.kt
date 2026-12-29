package dev.mykb

import java.util.concurrent.atomic.AtomicBoolean

/** Main-thread state. Worker may only check the exact retained ticket and
 * mark entry into the one actual external write. An Offer arriving while a
 * request is active is a bounded hint, never a queued clipboard snapshot. */
internal class SharingExchangeState<O : Any> {
    internal class Ticket<O : Any> internal constructor(
        val owner: O, val epoch: Long, val page: Int, val ack: String, val outbound: String, val query:String="",
    ) {
        private val entered = AtomicBoolean(false)
        internal fun markWriteEntered(): Boolean = entered.compareAndSet(false,true)
        val writeEntered: Boolean get() = entered.get()
    }

    @Volatile private var owner: O? = null
    @Volatile private var active: Ticket<O>? = null
    @Volatile private var admissionEpoch = 1L
    private var deferred: O? = null
    private var pending = ""
    private var ack = ""
    private var query=""
    var requestedPage = 0
        private set
    var resultVersion = 0L
        private set

    /** Only an actually verified replacement installation calls this. A
     * temporary failure to observe an owner is not proof of replacement. */
    @Synchronized fun bind(next: O) {
        if(owner===next)return
        owner=next
        pending="";ack="";requestedPage=0;query=""
        invalidateObserved()
        // An old in-flight worker retains its ticket until completion, but
        // cannot publish to or clear any state of this replacement.
    }

    /** A trusted local selection/lock/package event retires the admitted
     * observation even if the same installation is seen again. Unsent
     * original commands and unrelated ACK do not become a new owner. */
    @Synchronized fun invalidateObserved() {
        admissionEpoch=Math.addExact(admissionEpoch,1)
        deferred=null
        resultVersion=Math.addExact(resultVersion,1)
    }

    /** Actual package replacement/removal/change notification is a
     * conservative original installation retirement, not a temporary lock.
     * No command or ACK from that installation is adopted by a successor. */
    @Synchronized fun retireInstallation(original: O) {
        if(owner!==original)return
        owner=null
        pending="";ack="";requestedPage=0;query=""
        invalidateObserved()
    }

    fun sameOwner(original: O): Boolean = owner===original

    fun enqueue(original: O, command: String): Boolean {
        if(owner!==original || pending.isNotEmpty() || command.isEmpty())return false
        pending=command
        return true
    }

    fun search(value:String):Boolean {
        if(value==query)return false
        query=value
        requestedPage=0
        return true
    }

    fun navigate(original: O, delta: Int): Boolean {
        if(owner!==original)return false
        requestedPage=maxOf(0,requestedPage+delta)
        return true
    }

    @Synchronized fun offer(original: O): Ticket<O>? {
        if(owner!==original)return null
        if(active!=null) {
            deferred=original
            return null
        }
        return Ticket(original,admissionEpoch,requestedPage,ack,pending,query).also{active=it}
    }

    fun admits(ticket: Ticket<O>): Boolean =
        owner===ticket.owner && active===ticket && admissionEpoch==ticket.epoch
    /** Synchronous original admission only. No IO or await under this
     * lock. Invalidation before this exact mark denies the write; a stop
     * after admission sees original uncertain debt, never a replay permit. */
    @Synchronized fun enterWrite(ticket: Ticket<O>): Boolean =
        admits(ticket) && ticket.markWriteEntered()
    fun hasActive(): Boolean = active!=null
    fun displayPage(ticket: Ticket<O>): Boolean = admits(ticket) && requestedPage==ticket.page && query==ticket.query
    fun applyCommand(ticket: Ticket<O>, id: String): Boolean =
        admits(ticket) && id.isNotEmpty() && id!=ack
    fun acknowledged(ticket: Ticket<O>, id: String) {
        check(admits(ticket) && id.isNotEmpty())
        ack=id
    }
    fun observed(ticket: Ticket<O>) {
        check(admits(ticket))
        resultVersion=Math.addExact(resultVersion,1)
    }

    /** Exactly one original worker completes on main. Once the external
     * write was entered, its command outcome may be unknown; do not resend
     * that command automatically. A never-entered or newer command is not
     * cleared. ACK history is independent of outbound command completion. */
    @Synchronized fun complete(ticket: Ticket<O>): O? {
        if(active!==ticket)return null
        if(owner===ticket.owner && ticket.writeEntered && pending==ticket.outbound)
            pending=""
        active=null
        val next=deferred
        deferred=null
        return next?.takeIf{owner===it}
    }
}
