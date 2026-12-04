package com.openvibes.printify

import com.openvibes.printify.ui.formatPageSet
import com.openvibes.printify.ui.parsePageSet
import org.junit.Assert.assertEquals
import org.junit.Test

class PagesTest {
    @Test fun parse() {
        assertEquals(setOf(1, 2, 3, 5), parsePageSet("1-3,5", 6))
        assertEquals(setOf(4, 5, 6), parsePageSet("4-", 6))
        assertEquals((1..6).toSet(), parsePageSet("", 6))
        assertEquals((1..6).toSet(), parsePageSet("junk", 6))
        assertEquals(setOf(2), parsePageSet("2,9", 6))
    }

    @Test fun format() {
        assertEquals("1-3,5", formatPageSet(setOf(5, 1, 2, 3), 6))
        assertEquals("", formatPageSet((1..6).toSet(), 6))
        assertEquals("2,4,6", formatPageSet(setOf(2, 4, 6), 6))
        assertEquals("1-2,4-6", formatPageSet(setOf(1, 2, 4, 5, 6), 7))
    }

    @Test fun roundTrip() {
        for (spec in listOf("1", "1-4", "2,4-5,7")) assertEquals(spec, formatPageSet(parsePageSet(spec, 8), 8))
    }
}
