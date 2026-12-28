package com.miravolt.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v0.3.3 dashboard: last-24h summary, health quality, temp range, sparkline. */
class V033Test {

    private val hour = 3600000L
    private fun s(t: Long, level: Int, charging: Boolean, temp: Float = 34f, watts: Float = 0f) =
        Logic.Sample(t, level, charging, temp, true, null, watts)

    @Test
    fun last24hUsedAndCharged() {
        val now = 100 * hour
        val samples = listOf(
            s(now - 30 * hour, 50, false),          // outside window: ignored
            s(now - 20 * hour, 80, false),
            s(now - 18 * hour, 70, false),          // used 10
            s(now - 17 * hour, 65, true),           // used 5 (flip segment, sign rules)
            s(now - 15 * hour, 90, true),           // charged 25
            s(now - 4 * hour, 88, false)            // used 2
        )
        val d = Logic.last24hSummary(samples, now)
        assertEquals(17, d.usedPercent)
        assertEquals(25, d.chargedPercent)
        assertEquals(now - 24 * hour, d.windowStartMs)
        assertEquals(now - 20 * hour, d.firstSampleMs)
        assertTrue(d.hasData)
    }

    @Test
    fun last24hEmptyAndStaleGap() {
        val now = 100 * hour
        val empty = Logic.last24hSummary(emptyList(), now)
        assertEquals(0, empty.usedPercent)
        assertEquals(0, empty.chargedPercent)
        assertNull(empty.firstSampleMs)
        assertTrue(!empty.hasData)
        // A >12h gap is unobserved: its level jump is not attributed.
        val stale = Logic.last24hSummary(
            listOf(s(now - 23 * hour, 20, true), s(now - 1 * hour, 95, true)), now
        )
        assertEquals(0, stale.chargedPercent)
        assertTrue(stale.hasData)
    }

    @Test
    fun healthQualityThresholds() {
        assertEquals("Excellent", Logic.healthQuality(94f))
        assertEquals("Excellent", Logic.healthQuality(90f))
        assertEquals("Good", Logic.healthQuality(89.9f))
        assertEquals("Good", Logic.healthQuality(80f))
        assertEquals("Fair", Logic.healthQuality(79f))
        assertEquals("Fair", Logic.healthQuality(70f))
        assertEquals("Poor", Logic.healthQuality(69f))
        assertEquals("Poor", Logic.healthQuality(45f))
        assertNull(Logic.healthQuality(null))
        assertNull(Logic.healthQuality(0f))
    }

    @Test
    fun tempRangeLast24h() {
        val now = 100 * hour
        val samples = listOf(
            s(now - 30 * hour, 50, false, temp = 20f), // outside: ignored
            s(now - 5 * hour, 60, false, temp = 32.6f),
            s(now - 2 * hour, 58, false, temp = 34.6f),
            s(now - 1 * hour, 57, false, temp = 34.0f)
        )
        val r = Logic.tempRange(samples, now)!!
        assertEquals(32.6f, r.first, 0.01f)
        assertEquals(34.6f, r.second, 0.01f)
        assertNull(Logic.tempRange(emptyList(), now))
        assertNull(Logic.tempRange(listOf(s(now - 30 * hour, 50, false)), now))
    }

    @Test
    fun sparklineValuesRecentOnly() {
        val now = 100 * hour
        val samples = listOf(
            s(now - 30 * hour, 50, true, watts = 50f), // outside 24h
            s(now - 3 * hour, 60, true, watts = 10f),
            s(now - 2 * hour, 65, true, watts = 0f),   // not reported: skipped for power
            s(now - 1 * hour, 70, true, watts = 5f)
        )
        assertEquals(
            listOf(10f, 5f),
            Logic.recentValues(samples, now, 24 * hour) { it.watts.takeIf { w -> w > 0f } }
        )
        // Temperature keeps every sample in window.
        assertEquals(
            listOf(34f, 34f, 34f),
            Logic.recentValues(samples, now, 24 * hour) { it.tempC }
        )
    }

    // ---- screenshot bugs ----

    @Test
    fun preciseLevelDesignFallback() {
        // Phone case: counter 5611 mAh, level 80%, bad est capacity 3150
        // (42% health) hid the value. Design 7500 gives 74.8%.
        assertEquals(74.81f, Logic.precisePercent(5611, 3150, 80, 7500)!!, 0.01f)
        // Good estimate still wins over design.
        assertEquals(80.16f, Logic.precisePercent(5611, 7000, 80, 7500)!!, 0.01f)
        // No design known: old behaviour.
        assertNull(Logic.precisePercent(5611, 3150, 80))
    }

    @Test
    fun healthAbsurdSessionStaysLearning() {
        fun sess(end: Long, gained: Int, mah: Float) =
            Logic.Session(end - 3600000, end, 20, 20 + gained, 10f, 35f, mah)
        // Phone case: 1 session, 36% charged, 1141 mAh -> implied 3169
        // (42% of 7500 design). Must be Learning, not 42% health.
        val one = Logic.healthEstimate(listOf(sess(1, 36, 1141f)), designMah = 7500)
        assertNull(one.estimatedMah)
        assertEquals(0, one.validSessions)
        // Two suspect sessions still not enough.
        val two = Logic.healthEstimate(
            listOf(sess(1, 36, 1141f), sess(2, 40, 1300f)), designMah = 7500
        )
        assertNull(two.estimatedMah)
        // Three agreeing low sessions: probably real, accept.
        val three = Logic.healthEstimate(
            listOf(sess(1, 36, 1141f), sess(2, 40, 1300f), sess(3, 50, 1600f)),
            designMah = 7500
        )
        assertTrue(three.estimatedMah != null)
        assertEquals(3, three.validSessions)
        // A normal session alongside one suspect: suspect excluded,
        // and the single remaining source does not set health (v0.4.9).
        val mixed = Logic.healthEstimate(
            listOf(sess(1, 36, 1141f), sess(2, 50, 3500f)), designMah = 7500
        )
        assertNull(mixed.estimatedMah)
        assertEquals(1, mixed.validSessions)
        assertEquals(1, mixed.sourceCount)
    }

    @Test
    fun drainInstantEstimateAndCounterRate() {
        // 843 mA on 7500 mAh = 11.24 %/h.
        assertEquals(11.24f, Logic.instantDrainPerHour(-843, 7500)!!, 0.01f)
        assertNull(Logic.instantDrainPerHour(null, 7500))
        assertNull(Logic.instantDrainPerHour(0, 7500))
        assertNull(Logic.instantDrainPerHour(-843, 0))
        assertEquals(8 * hour, Logic.estimatedSotMs(12.5f)!!)
        assertNull(Logic.estimatedSotMs(null))
        // Counter-based drain: level flat at 80% for 10 min but counter
        // drops 75 mAh (1% of 7500) -> 6 %/h, not "learning".
        val t0 = 100 * hour
        val samples = listOf(
            Logic.Sample(t0, 80, false, 34f, true, 6000),
            Logic.Sample(t0 + 600000, 80, false, 34f, true, 5925)
        )
        val stats = Logic.drainStats(samples, capacityMah = 7500)
        assertEquals(6f, stats.activePerHour!!, 0.01f)
    }

    @Test
    fun healthConfidenceLabels() {
        assertEquals("Learning", Logic.healthConfidence(0, 0))
        assertEquals("Learning", Logic.healthConfidence(1, 36))
        assertEquals("Estimated", Logic.healthConfidence(2, 90))
        assertEquals("Estimated", Logic.healthConfidence(5, 150))
        assertEquals("Estimated", Logic.healthConfidence(5, 220))
        assertEquals("Verified", Logic.healthConfidence(5, 320))
        assertEquals("Verified", Logic.healthConfidence(8, 400))
    }

    @Test
    fun quietHoursWrapMidnight() {
        assertTrue(Logic.isQuietHour(23, 22, 7))
        assertTrue(Logic.isQuietHour(3, 22, 7))
        assertTrue(Logic.isQuietHour(22, 22, 7))
        assertTrue(!Logic.isQuietHour(7, 22, 7))
        assertTrue(!Logic.isQuietHour(12, 22, 7))
        assertTrue(Logic.isQuietHour(13, 12, 14))
        assertTrue(!Logic.isQuietHour(12, 12, 12))
    }

    @Test
    fun overnightReportLastNight() {
        val cal = java.util.Calendar.getInstance()
        cal.set(2026, 0, 15, 9, 0, 0) // 15 Jan 09:00 local
        cal.set(java.util.Calendar.MILLISECOND, 0)
        val now = cal.timeInMillis
        fun at(day: Int, h: Int, level: Int, charging: Boolean): Logic.Sample {
            val c = java.util.Calendar.getInstance()
            c.set(2026, 0, day, h, 0, 0)
            c.set(java.util.Calendar.MILLISECOND, 0)
            return s(c.timeInMillis, level, charging)
        }
        val samples = listOf(
            at(14, 22, 90, false),
            at(15, 2, 84, false),   // used 6
            at(15, 7, 80, false),   // used 4
            at(15, 8, 78, false)    // after window: ignored
        )
        val r = Logic.overnightReport(samples, now)
        assertTrue(r.hasData)
        assertEquals(10, r.usedPercent)
        assertEquals(0, r.chargedPercent)
        assertEquals(9 * hour, r.observedMs)
        assertTrue(!Logic.overnightReport(emptyList(), now).hasData)
    }
}
