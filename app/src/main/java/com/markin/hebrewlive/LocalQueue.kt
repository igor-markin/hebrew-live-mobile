package com.markin.hebrewlive

/**
 * The order in which the other side's translation is said to Igor (0.24.7, after the call of 06.12 18:25: lag median
 * 5.1 s, max 12.2 s; one phrase waited 10.4 s behind menu items that came after it). Not thread-safe: the caller locks.
 *
 * - First come, first said; menu items next to each other are said as one, «один — WhatsApp; два — запись».
 * - One ordinary phrase waits at most: a newer one replaces it (as since 0.24.1), and so does the next phrase the
 *   rest of a long one.
 * - A menu item said already in this call ([Item.repeat]) is dropped when an ordinary phrase waits behind it: what
 *   is new goes first.
 * - Anything said while something waits, that waited longer than [CATCH_UP_AFTER_MS], or a repeat, is said at the
 *   catch-up rate.
 */
class LocalQueue {
    class Item(val card: Int, val text: String, val voice: String, val queuedNs: Long, val rest: List<String> = emptyList(),
               val menu: Char? = null, val repeat: Boolean = false, val part: Int = 0)

    var speaking: Item? = null
        private set
    private val pending = ArrayDeque<Item>()
    /** Called with each phrase that is dropped and why. */
    var dropped: (Item, String) -> Unit = { _, _ -> }

    val busy: Boolean get() = speaking != null || pending.isNotEmpty()
    val waiting: Int get() = pending.size

    /** Queues `item`; returns it when it is to be said now. */
    fun add(item: Item): Item? {
        if (speaking == null && pending.isEmpty()) { speaking = item; return item }
        if (item.menu != null) {
            pending.removeAll { it.menu == item.menu }
        } else {
            pending.filter { it.menu == null }.forEach { dropped(it, "newer phrase") }
            pending.removeAll { it.menu == null }
        }
        pending += item
        return if (speaking == null) next() else null
    }

    /** `item` was said (or stopped): returns what is said next, or null. */
    fun done(item: Item, nowNs: Long): Item? {
        if (speaking !== item) return null
        speaking = null
        // the rest of a long phrase is a phrase of its own, unless a newer phrase waits already
        if (item.rest.isNotEmpty() && pending.none { it.menu == null }) {
            pending.addFirst(Item(item.card, item.rest.first(), item.voice, nowNs, item.rest.drop(1), part = item.part + 1))
        }
        return next()
    }

    private fun next(): Item? {
        if (pending.any { it.menu == null }) {
            pending.filter { it.repeat }.forEach { dropped(it, "menu repeat, a phrase waits") }
            pending.removeAll { it.repeat }
        }
        val head = pending.removeFirstOrNull() ?: return null
        val say = if (head.menu == null) head else {
            val items = mutableListOf(head)
            while (pending.firstOrNull()?.menu != null) items += pending.removeFirst()
            if (items.size == 1) head
            else Item(items.last().card, items.joinToString("; ") { it.text }, items.last().voice, head.queuedNs,
                menu = items.last().menu, repeat = items.all { it.repeat })
        }
        speaking = say
        return say
    }

    /** The speech rate of `item` now. */
    fun rate(item: Item, nowNs: Long): Float {
        val waited = (nowNs - item.queuedNs) / 1_000_000
        return if (item.repeat || pending.isNotEmpty() || waited > CATCH_UP_AFTER_MS) CATCH_UP_RATE else LOCAL_RATE
    }

    fun clear() {
        speaking = null
        pending.clear()
    }

    companion object {
        /** Faster than the voice's own pace: an answering machine says its phrases over each other. */
        const val LOCAL_RATE = 1.4f
        /** When the queue is behind. */
        const val CATCH_UP_RATE = 1.8f
        const val CATCH_UP_AFTER_MS = 1500L
    }
}
