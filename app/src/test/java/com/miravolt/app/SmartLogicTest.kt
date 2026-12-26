package com.miravolt.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartLogicTest {

    private fun charger(
        id: String = "c1", plugged: Int = 1, mv: Int = 9000, peak: Float = 25f
    ) = SmartLogic.ChargerProfile(id, "Ghar", plugged, mv, peak, 0, 0)

    private fun session(
        chargerId: String, gained: Int = 40, hours: Float = 1f,
        peakW: Float = 25f, peakTemp: Float = 36f
    ) = Logic.Session(
        start = 0, end = (hours * 3600000).toLong(),
        startLevel = 40, endLevel = 40 + gained,
        peakWatts = peakW, peakTempC = peakTemp, chargeMah = 2000f,
        chargerId = chargerId, plugged = 1
    )

    @Test
    fun fingerprintBucketsAndMatching() {
        assertEquals(9000, SmartLogic.voltageBucket(8800))
        assertEquals(5000, SmartLogic.voltageBucket(5100))
        assertEquals(25f, SmartLogic.powerBucket(27f), 0.01f)
        val profiles = listOf(charger(), charger("c2", plugged = 2, mv = 5000, peak = 10f))
        // Same AC 9V charger, weaker reading near full: matches.
        assertEquals("c1", SmartLogic.matchCharger(profiles, 1, 9100, 8f)?.id)
        // USB plug: matches the USB one, not AC.
        assertEquals("c2", SmartLogic.matchCharger(profiles, 2, 5000, 9f)?.id)
        // Much stronger AC charger at 20V: no match.
        assertNull(SmartLogic.matchCharger(profiles, 1, 20000, 65f))
        // Not plugged: never matches.
        assertNull(SmartLogic.matchCharger(profiles, 0, 9000, 20f))
    }

    @Test
    fun chargerRatingAndFlags() {
        val fast = SmartLogic.chargerStats(
            charger(), listOf(session("c1"), session("c1"), session("other"))
        )
        assertEquals(2, fast.sessions)
        assertNotNull(fast.rating)
        assertTrue(fast.rating!! >= 60)
        // One session only: still learning.
        val learning = SmartLogic.chargerStats(charger(), listOf(session("c1")))
        assertNull(learning.rating)
        assertEquals("Learning", learning.ratingLabel)
        // Hot + slow: flagged.
        val bad = SmartLogic.chargerStats(
            charger(),
            listOf(
                session("c1", gained = 10, hours = 2f, peakTemp = 47f),
                session("c1", gained = 10, hours = 2f, peakTemp = 46f)
            )
        )
        assertTrue(bad.flag.contains("hot"))
    }

    @Test
    fun overnightPrediction() {
        // Screen off 8h, 80 -> 72 = 1%/h idle.
        val samples = (0..8).map { h ->
            Logic.Sample(h * 3600000L, 80 - h, false, 30f, false)
        }
        val idle = SmartLogic.idleEstimate(samples)
        assertEquals(1f, idle.perHour!!, 0.01f)
        assertTrue(idle.observedHours >= 8f)
        val pred = SmartLogic.predictMorning(90, false, idle, 8f)
        assertEquals(82, pred.morningLevel)
        assertEquals("Good", pred.confidence)
        // Low level: advice to charge.
        val low = SmartLogic.predictMorning(20, false, idle, 8f)
        assertEquals(12, low.morningLevel)
        assertTrue(low.advice.contains("Charge tonight"))
        // No data: honest state.
        val none = SmartLogic.predictMorning(90, false, SmartLogic.idleEstimate(emptyList()), 8f)
        assertNull(none.morningLevel)
        assertEquals("Not enough data", none.confidence)
        // Charging: no prediction.
        assertNull(SmartLogic.predictMorning(90, true, idle, 8f).morningLevel)
    }

    @Test
    fun hoursUntilWakeWraps() {
        val day = 24L * 3600 * 1000
        // 23:00 local, wake 7:00 -> 8h.
        assertEquals(8f, SmartLogic.hoursUntilWake(23 * 3600000L, 7, 0), 0.01f)
        // 06:00 local, wake 7:00 -> 1h.
        assertEquals(1f, SmartLogic.hoursUntilWake(6 * 3600000L, 7, 0), 0.01f)
        assertTrue(SmartLogic.hoursUntilWake(day + 1000, 7, 0) in 0.5f..24f)
    }

    @Test
    fun vampireRanking() {
        val apps = listOf(
            SmartLogic.AppActivity("com.good", 3600000, 3600000, 0),
            SmartLogic.AppActivity("com.vampire", 600000, 7200000, 3600000),
            SmartLogic.AppActivity("com.tiny", 0, 30000, 0)
        )
        val ranked = SmartLogic.rankVampires(apps)
        assertEquals(1, ranked.size)
        assertEquals("com.vampire", ranked[0].pkg)
        assertEquals(100f, ranked[0].score, 0.01f)
        assertTrue(SmartLogic.rankVampires(emptyList()).isEmpty())
    }

    @Test
    fun hzCompare() {
        fun seg(hz: Int, drop: Int, mins: Long) = SmartLogic.HzSegment(
            0, mins * 60000, 90, 90 - drop, hz
        )
        assertEquals(60, SmartLogic.hzBucket(59.9f))
        assertEquals(120, SmartLogic.hzBucket(119.8f))
        // 60Hz: 5%/h, 120Hz: 8%/h -> 60% faster drain.
        val cmp = SmartLogic.compareHz(listOf(seg(60, 5, 60), seg(120, 8, 60)))
        assertEquals(5f, cmp.lowPerHour!!, 0.01f)
        assertEquals(8f, cmp.highPerHour!!, 0.01f)
        assertTrue(cmp.verdict.contains("60% faster"))
        // One bucket only.
        val one = SmartLogic.compareHz(listOf(seg(120, 8, 60)))
        assertNull(one.highPerHour)
        assertTrue(one.verdict.contains("repeat"))
        // Too short segment is unusable.
        assertNull(seg(60, 1, 5).perHour)
        assertTrue(SmartLogic.compareHz(emptyList()).verdict.contains("No test yet"))
    }

    @Test
    fun streakLogic() {
        assertTrue(SmartLogic.streakSuccess(85, 85))
        assertTrue(SmartLogic.streakSuccess(80, 85))
        assertTrue(SmartLogic.streakSuccess(90, 85))
        assertFalse(SmartLogic.streakSuccess(100, 85))
        assertFalse(SmartLogic.streakSuccess(70, 85))
        val days = setOf(100L, 101L, 102L, 105L, 106L)
        assertEquals(3, SmartLogic.currentStreak(days, 102))
        // Today missing, yesterday present: streak still alive.
        assertEquals(3, SmartLogic.currentStreak(days, 103))
        // Gap of a full day: streak dead.
        assertEquals(0, SmartLogic.currentStreak(days, 104))
        assertEquals(3, SmartLogic.bestStreak(days))
        assertEquals(0, SmartLogic.bestStreak(emptySet()))
    }

    @Test
    fun cableVerdicts() {
        fun sample(mv: Int, ma: Int) =
            SmartLogic.CableSample(mv, ma, Logic.watts(ma, mv))
        // Fast steady 9V/2.7A ~24W.
        val fast = SmartLogic.cableVerdict(List(6) { sample(9000, 2700) })
        assertEquals("Fast", fast.label)
        assertEquals(100, fast.stabilityPercent)
        // Slow 5V/0.9A ~4.5W.
        val slow = SmartLogic.cableVerdict(List(6) { sample(5000, 900) })
        assertEquals("Slow", slow.label)
        assertTrue(slow.reasons.any { it.contains("5 V only") })
        // Unstable current.
        val unstable = SmartLogic.cableVerdict(
            listOf(sample(9000, 2700), sample(8200, 900), sample(9000, 2600),
                sample(8000, 800), sample(9000, 2700), sample(8100, 950))
        )
        assertTrue(unstable.stabilityPercent < 60)
        assertTrue(unstable.reasons.any { it.contains("unstable") || it.contains("sagged") })
        // Too few readings: Unknown, never faked.
        assertEquals("Unknown", SmartLogic.cableVerdict(listOf(sample(9000, 2700))).label)
        assertEquals("Unknown", SmartLogic.cableVerdict(emptyList()).label)
    }
}
