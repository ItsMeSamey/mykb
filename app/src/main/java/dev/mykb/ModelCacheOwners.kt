package dev.mykb

/** Native model-file leases, separate from learned data/model identities.
 * A queued native seed is a reader too; a new active owner cannot retire its
 * files until that pending operation or old live owner has released them. */
internal class ModelCacheOwners<T:Any> {
    class Owner<T:Any> internal constructor() {
        internal var active:T?=null
        internal val pending=mutableMapOf<T,Int>()
    }
    data class Snapshot<T:Any>(val confirmed:T?,val protected:Set<T>)
    private val live=mutableSetOf<Owner<T>>()
    private var confirmed:T?=null
    @Synchronized fun open()=Owner<T>().also{live.add(it)}
    @Synchronized fun isLive(owner:Owner<T>)=owner in live
    @Synchronized fun pin(owner:Owner<T>,ref:T,readable:()->Boolean={true}):Boolean {
        if(owner !in live || !readable())return false
        owner.pending[ref]=(owner.pending[ref]?:0)+1
        return true
    }
    @Synchronized fun complete(owner:Owner<T>,ref:T,ready:Boolean) {
        if(owner !in live)return
        val count=checkNotNull(owner.pending[ref])
        if(count==1)owner.pending.remove(ref) else owner.pending[ref]=count-1
        if(ready){owner.active=ref;confirmed=ref}
    }
    @Synchronized fun close(owner:Owner<T>) {
        if(live.remove(owner)){owner.pending.clear();owner.active=null}
    }
    /** Final short rename/unlink fence. Never perform a network fetch or
     * full file hash while this owner lock is held. */
    @Synchronized fun ifUnprotected(expected:T,matches:(T)->Boolean,action:()->Boolean):Boolean {
        if(confirmed!=expected || live.any {owner->owner.active?.let(matches)==true || owner.pending.keys.any(matches)})return false
        return action()
    }
    @Synchronized fun snapshot():Snapshot<T> = Snapshot(confirmed,buildSet {
        for(owner in live){owner.active?.let{add(it)};addAll(owner.pending.keys)}
    })
}
