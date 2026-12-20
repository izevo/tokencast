package dev.tokencast

import android.os.Handler
import android.os.Looper
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

/**
 * In-process bus of router events, fed by [RouterServer] while a request is in flight. [Router.Hit] only exists once a
 * request is over; these arrive as it happens, so the Router tab's mesh can draw each request as it travels.
 * Every event is a real one: nothing here is ever generated for decoration.
 * Listeners are called on the main thread.
 */
object RouterEvents {
    sealed class Ev { abstract val id: Long; abstract val at: Long }
    /** Request accepted. */
    data class Start(override val id: Long, override val at: Long, val promptTokens: Int, val stream: Boolean) : Ev()
    /** About to call a provider ([PHONE] for this phone's model). */
    data class Attempt(override val id: Long, override val at: Long, val provider: String, val model: String) : Ev()
    /** A provider fell over; [reason] is the same text as [Router.lastError]. */
    data class Fail(override val id: Long, override val at: Long, val provider: String, val code: Int, val reason: String) : Ev()
    /** First byte of the answer from the provider. */
    data class First(override val id: Long, override val at: Long, val provider: String, val ms: Long) : Ev()
    /** Running completion tokens so far (estimated from the streamed text), at most 10 a second. */
    data class Chunk(override val id: Long, override val at: Long, val provider: String, val tokens: Long) : Ev()
    /** Finished. The same fields as [Router.Hit]. */
    data class Done(override val id: Long, override val at: Long, val provider: String, val model: String, val tokens: Long, val ms: Long, val fellBack: Boolean) : Ev()
    /** Nothing could answer. */
    data class Dead(override val id: Long, override val at: Long, val code: Int) : Ev()

    const val PHONE = "phone"

    fun interface Listener { fun on(e: Ev) }

    private val listeners = CopyOnWriteArrayList<Listener>()
    private val main = Handler(Looper.getMainLooper())
    private val ids = AtomicLong(System.currentTimeMillis())
    private val log = ArrayDeque<Ev>()
    private val doneAt = ArrayDeque<Long>()

    fun nextId() = ids.incrementAndGet()

    fun emit(e: Ev) {
        synchronized(log) {
            log.addLast(e); while (log.size > 200) log.removeFirst()
            if (e is Done) { doneAt.addLast(e.at); while (doneAt.size > 2000) doneAt.removeFirst() }
        }
        if (listeners.isNotEmpty()) main.post { listeners.forEach { runCatching { it.on(e) } } }
    }

    fun add(l: Listener) { if (l !in listeners) listeners += l }
    fun remove(l: Listener) { listeners -= l }

    /** The last 200 events, oldest first. */
    fun recent(): List<Ev> = synchronized(log) { log.toList() }

    /** Requests answered in the last minute: a real count of [Done] events. */
    fun perMinute(now: Long = System.currentTimeMillis()): Int = synchronized(log) { doneAt.count { now - it < 60_000 } }
}
