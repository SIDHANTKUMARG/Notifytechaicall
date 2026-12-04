package com.notifytechai.callsync

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Fixture captured from the real FastAPI route with an isolated synthetic test database. No tokens. */
class ReportContractTest {
    private fun fixture() = JSONObject(javaClass.getResource("/employee-report.json")!!.readText())
    @Test fun realServerReportParsesIncludingEmptyDayAndNoTargets() {
        val report = EmployeeReport.parse(fixture())
        assertEquals("Test Agent", report.name)
        assertEquals("2026-11-10", report.start)
        assertEquals(3L, report.metrics.total)
        assertEquals(2L, report.metrics.outgoing)
        assertEquals(1L, report.metrics.unique)
        assertEquals(2L, report.metrics.connected)
        assertEquals(180.0, report.metrics.talk, .001)
        assertEquals(90.0, report.metrics.average, .001)
        assertEquals(2, report.days.size)
        assertEquals(0L, report.days[1].actual.total)
        assertFalse(report.days[0].assigned)
        assertNull(report.days[0].outgoing.target)
        assertNull(report.days[0].outgoing.percentage)
    }
    @Test fun goalsPreserveOverachievementAndServerRemaining() {
        val goal = Goal.parse(JSONObject("""{"target":10,"actual":15,"remaining":0,"percent":150.0}"""))
        assertEquals(10L, goal.target)
        assertEquals(15L, goal.actual)
        assertEquals(0L, goal.remaining)
        assertEquals(150.0, goal.percentage!!, .001)
    }
    @Test fun missingMetricsFailInsteadOfInventingZeros() {
        val j = fixture(); j.getJSONObject("summary").remove("average_talk_seconds")
        assertTrue(runCatching { EmployeeReport.parse(j) }.isFailure)
    }
    @Test fun timestampsUseIstAndMissingIsExplicit() {
        assertEquals("10 Nov, 10:30 AM IST", ReportRepository.timeLabel("2026-11-10T05:00:00Z"))
        assertEquals("Not yet synced", ReportRepository.timeLabel(null))
        assertEquals("Timestamp unavailable", ReportRepository.timeLabel("bad date"))
    }
}
