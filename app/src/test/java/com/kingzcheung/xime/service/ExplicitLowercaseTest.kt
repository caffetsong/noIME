package com.kingzcheung.xime.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExplicitLowercaseTest {
    @Test fun `picked lowercase letter skips auto capital once`() {
        ExplicitLowercase.mark("a", now = 100)
        assertTrue(ExplicitLowercase.consume("a", now = 150))
        assertFalse(ExplicitLowercase.consume("a", now = 160))
    }

    @Test fun `other letter or stale mark does not count`() {
        ExplicitLowercase.mark("a", now = 100)
        assertFalse(ExplicitLowercase.consume("b", now = 150))
        assertFalse(ExplicitLowercase.consume("a", now = 160))
        ExplicitLowercase.mark("a", now = 100)
        assertFalse(ExplicitLowercase.consume("a", now = 1200))
    }

    @Test fun `uppercase pick is not marked`() {
        ExplicitLowercase.mark("A", now = 100)
        assertFalse(ExplicitLowercase.consume("A", now = 150))
    }

    @Test fun `marked lowercase word skips auto capital once within a second`() {
        ExplicitLowercase.markWord(now = 1_000)
        assertTrue(ExplicitLowercase.consumeWord(now = 1_400))
        assertFalse(ExplicitLowercase.consumeWord(now = 1_450))
        ExplicitLowercase.markWord(now = 2_000)
        assertFalse(ExplicitLowercase.consumeWord(now = 3_500))
    }
}
