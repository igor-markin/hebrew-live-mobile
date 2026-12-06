package com.markin.hebrewlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** 0.24.7: the order of what is said to Igor (the call of 06.12 18:25: a phrase waited 10.4 s behind menu items). */
class LocalQueueTest {
    private fun phrase(card: Int, at: Long = 0, rest: List<String> = emptyList()) = LocalQueue.Item(card, "фраза $card", "v", at, rest)
    private fun menu(card: Int, d: Char, repeat: Boolean = false, at: Long = 0) = LocalQueue.Item(card, "$d — пункт", "v", at, menu = d, repeat = repeat)

    /** Card 6 came before menu item 7: it is said first, not after every item that arrives meanwhile. */
    @Test fun firstComeFirstSaid() {
        val q = LocalQueue()
        val first = q.add(menu(5, '0'))!!
        assertNull(q.add(phrase(6)))
        assertNull(q.add(menu(7, '1')))
        assertEquals(6, q.done(first, 0)!!.card)
    }

    @Test fun menuItemsInARowAreOne() {
        val q = LocalQueue()
        val first = q.add(phrase(1))!!
        q.add(menu(2, '1')); q.add(menu(3, '2'))
        val next = q.done(first, 0)!!
        assertEquals("1 — пункт; 2 — пункт", next.text)
        assertNull(q.done(next, 0))
    }

    /** The menu's next round gives way to a new phrase; the first round does not. */
    @Test fun repeatDroppedWhenAPhraseWaits() {
        val q = LocalQueue()
        val dropped = mutableListOf<Int>()
        q.dropped = { item, _ -> dropped += item.card }
        val first = q.add(phrase(1))!!
        q.add(menu(2, '1', repeat = true)); q.add(menu(3, '2')); q.add(phrase(4))
        val next = q.done(first, 0)!!
        assertEquals(listOf(2), dropped)
        assertEquals(3, next.card)
        assertEquals(4, q.done(next, 0)!!.card)
    }

    @Test fun repeatSaidWhenNothingElseWaits() {
        val q = LocalQueue()
        val first = q.add(phrase(1))!!
        q.add(menu(2, '1', repeat = true))
        val next = q.done(first, 0)!!
        assertEquals(2, next.card)
        assertEquals(LocalQueue.CATCH_UP_RATE, q.rate(next, 0), 0f)
    }

    @Test fun newerPhraseReplacesTheWaitingOne() {
        val q = LocalQueue()
        val first = q.add(phrase(1, rest = listOf("хвост")))!!
        q.add(phrase(2)); q.add(phrase(3))
        assertEquals(3, q.done(first, 0)!!.card)   // 2 dropped, and the rest of 1 gives way to 3
    }

    @Test fun restOfALongPhrase() {
        val q = LocalQueue()
        val first = q.add(phrase(1, rest = listOf("часть 2")))!!
        val next = q.done(first, 5)!!
        assertEquals("часть 2", next.text)
        assertEquals(1, next.part)
    }

    @Test fun rates() {
        val q = LocalQueue()
        val first = q.add(phrase(1, at = 0))!!
        assertEquals(LocalQueue.LOCAL_RATE, q.rate(first, 1_000_000_000), 0f)
        assertEquals(LocalQueue.CATCH_UP_RATE, q.rate(first, 2_000_000_000), 0f)   // waited 2 s
        q.add(phrase(2))
        assertEquals(LocalQueue.CATCH_UP_RATE, q.rate(first, 0), 0f)               // something waits
        assertSame(first, q.speaking)
    }
}
