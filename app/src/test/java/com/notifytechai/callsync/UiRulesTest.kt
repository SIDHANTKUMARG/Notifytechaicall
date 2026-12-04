package com.notifytechai.callsync

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class UiRulesTest {
    @Test fun unknownDurationIsNotInventedAsZero() {
        assertEquals("—", UiRules.duration(Double.NaN))
        assertEquals("—", UiRules.duration(-1.0))
        assertEquals("0s", UiRules.duration(0.0))
    }
    @Test fun durationsRoundAndFormatConnectedCallAverage() {
        assertEquals("1m 23s", UiRules.duration(82.5))
        assertEquals("1m 0s", UiRules.duration(59.9))
        assertEquals("2h 1m", UiRules.duration(7260.0))
    }
    @Test fun targetRingIsClampedButAchievementLabelCanExceedOneHundred() {
        assertEquals(100, UiRules.progress(148.0))
        assertEquals("148", UiRules.percentLabel(148.0))
        assertEquals(0, UiRules.progress(-50.0))
        assertEquals(0, UiRules.progress(Double.POSITIVE_INFINITY))
    }
    @Test fun rangeIsInclusiveAndBounded() {
        val d=LocalDate.of(2026,1,1)
        assertTrue(UiRules.validRange(d,d))
        assertTrue(UiRules.validRange(d,d.plusDays(365)))
        assertFalse(UiRules.validRange(d,d.plusDays(366)))
        assertFalse(UiRules.validRange(d,d.minusDays(1)))
    }
    @Test fun originRequiresHttpsAndRejectsCredentialPathsQueryAndFragment() {
        assertEquals("https://calls.example.com", UiRules.serverOrigin(" https://calls.example.com/ "))
        assertEquals("https://calls.example.com:8443", UiRules.serverOrigin("https://calls.example.com:8443"))
        for (bad in listOf("http://calls.example.com", "https://user:password@calls.example.com", "https://calls.example.com/login", "https://calls.example.com/#overview", "https://calls.example.com?token=bad", "not a server")) assertNull(bad, UiRules.serverOrigin(bad))
    }
    @Test fun initialsNeverUseFabricatedNames() {
        assertEquals("ME", UiRules.initials(""))
        assertEquals("AS", UiRules.initials("Aarav Sharma"))
        assertEquals("A", UiRules.initials("  Aarav  "))
    }
}
