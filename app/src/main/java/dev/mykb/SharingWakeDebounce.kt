package dev.mykb

/** Worker and main callers share one pending Handler callback. Handler's
 * individual operations are thread-safe, but remove + post is not atomic.
 * Hold only this tiny lock around enqueue/cancel; the callback runs on main
 * outside it and may reenter, or admit a real later in-flight hint. */
internal class SharingWakeDebounce(
    private val remove:()->Unit,
    private val post:(Long)->Unit,
) {
    @Synchronized fun changed(delay:Long) {
        remove()
        post(delay)
    }
}
