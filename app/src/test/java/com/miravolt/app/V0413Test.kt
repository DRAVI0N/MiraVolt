package com.miravolt.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.4.13 Chowkidar FAIL fix probes. Each test was written against
 * the 0.4.12 logic first and failed there.
 * Design capacity 7500 mAh unless stated.
 */
class V0413Test {

    private val hour = 3600000L
    private fun s(
        t: Long, level: Int, charging: Boolean, screen: Boolean,
        mah: Int? = null
    ) = Logic.Sample(t, level, charging, 30f, screen, mah)

    @Test
    fun healthRangeContainsCentreAbove110() {
        // 3 agreeing suspect-high sessions: 3600 mAh per +40% =>
        // capacity 9000 = 120% of design 7500. Health centre is
        // 120%, so the range must contain 120%, not clamp to
        // 110-110% (0.4.12 range bounds were still 110 while
        // healthPercent itself clamps at 130).
        fun sess(end: Long) = Logic.Session(
            end - hour, end, 20, 60, 10f, 30f, 3600f
        )
        val est = Logic.healthEstimate(
            listOf(sess(hour), sess(2 * hour), sess(3 * hour)), 7500
        )
        assertEquals(9000f, est.estimatedMah!!, 1f)
        assertEquals(120f, Logic.healthPercent(est.estimatedMah!!, 7500), 0.1f)
        assertTrue(
            "lo=${est.rangeLowPercent} hi=${est.rangeHighPercent}",
            est.rangeLowPercent!! <= 120f && est.rangeHighPercent!! >= 120f
        )
        assertTrue(est.rangeLowPercent!! > 110f)
        val text = Logic.healthRangeText(est, 7500)!!
        assertTrue(text, !text.startsWith("110"))
        // Points-based range text has the same bound.
        val pts = listOf(hour to 9000f, 2 * hour to 9000f, 3 * hour to 9000f)
        assertEquals(
            "118–122% (est. range, 3 sessions)",
            Logic.healthRangeText(pts, 7500)
        )
        // Low centre still contained (degraded battery, 35%).
        val low = Logic.healthRangeText(
            listOf(hour to 2625f, 2 * hour to 2625f, 3 * hour to 2625f), 7500
        )!!
        assertEquals("33–37% (est. range, 3 sessions)", low)
    }

    @Test
    fun periodStatsFallbackMahMatchesPercent() {
        // Segment 1 sane counter 75 mAh (-1%), segment 2 missing
        // counter (-3%): Used % fell back to 4.0% in 0.4.12 but
        // mAh stayed 75, so the pair read "4.0% (75 mAh)". The
        // fallback segment's level-implied mAh (3% of 7500 = 225)
        // must join the mAh total: 300 mAh.
        val p = Logic.periodStats(
            listOf(
                s(0, 80, false, true, 6000),
                s(hour, 79, false, false, 5925),
                s(2 * hour, 76, false, false, null)
            ), 0, 2 * hour, false, 7500
        )
        assertEquals(4f, p.totalPercent!!, 0.15f)
        assertEquals(300f, p.totalMah!!, 1f)
        // Screen split pairs too: seg1 75 split half/half by the
        // 30m cap, seg2 225 all screen-off.
        // v0.4.36: both 1h segments land in unknown.
        assertEquals(300f, p.unknownMah!!, 1f)
        assertEquals(
            p.totalMah!!,
            p.screenOnMah!! + p.screenOffMah!! + p.unknownMah!!, 1f
        )
        // Fallback segment FIRST, sane segment after: same total
        // (evidence learned later must still count).
        val q = Logic.periodStats(
            listOf(
                s(0, 80, false, false, null),
                s(hour, 77, false, false, 5775),
                s(2 * hour, 76, false, false, 5700)
            ), 0, 2 * hour, false, 7500
        )
        assertEquals(4f, q.totalPercent!!, 0.15f)
        assertEquals(300f, q.totalMah!!, 1f)
        // Capacity unknown: implied mAh cannot be computed, so
        // mAh is honestly null instead of a partial pair.
        val u = Logic.periodStats(
            listOf(
                s(0, 80, false, true, 6000),
                s(hour, 79, false, false, 5925),
                s(2 * hour, 76, false, false, null)
            ), 0, 2 * hour, false, 0
        )
        assertEquals(4f, u.totalPercent!!, 0.15f)
        assertNull(u.totalMah)
        // No counter evidence at all: mAh stays null (never a
        // fake design-implied number).
        val bare = Logic.periodStats(
            listOf(
                s(0, 80, false, false, null),
                s(hour, 76, false, false, null)
            ), 0, hour, false, 7500
        )
        assertEquals(4f, bare.totalPercent!!, 0.15f)
        assertNull(bare.totalMah)
    }

    @Test
    fun chargingDetailMissingMidCounterUsesGainedEvidence() {
        // Mid sample has no counter, so no segment has a sane
        // counter pair, but the direct plug->now counter gain
        // (1500 mAh for +20%) is real evidence. 0.4.12 showed
        // gained 1500 with screen split mAh null/null.
        val t0 = 1_000_000L
        val samples = listOf(
            s(t0, 50, true, true, 3750),
            s(t0 + 30 * 60000, 60, true, false, null),
            s(t0 + hour, 70, true, false, 5250)
        )
        val d = Logic.chargingDetail(
            samples, t0, t0 + hour, 50, 70, 7500, 1500f
        )
        assertEquals(1500f, d.gainedMah!!, 1f)
        assertEquals(750f, d.screenOnMah!!, 1f)
        assertEquals(750f, d.screenOffMah!!, 1f)
        assertTrue(d.screenOnAvgMa != null && d.screenOffAvgMa != null)
        // Split sums to the measured gain, not design-implied:
        // a degraded battery gaining 1200 mAh for +20% splits
        // 600/600, not 750/750.
        val deg = Logic.chargingDetail(
            samples, t0, t0 + hour, 50, 70, 7500, 1200f
        )
        assertEquals(600f, deg.screenOnMah!!, 1f)
        assertEquals(600f, deg.screenOffMah!!, 1f)
        // Glitch direct gain (6000 mAh for +20%) is not evidence:
        // gained and split stay honestly null.
        val glitch = Logic.chargingDetail(
            samples, t0, t0 + hour, 50, 70, 7500, 6000f
        )
        assertNull(glitch.gainedMah)
        assertNull(glitch.screenOnMah)
        assertNull(glitch.screenOffMah)
    }

    @Test
    fun sessionChargeMahSmallGainSanityAndNanGuard() {
        // Gained 2% but direct counter delta 300 mAh implies a
        // 15000 mAh battery (200% of design). The glitch guard
        // allows it (implied 4% <= 2+3) and 0.4.12 skipped the
        // capacity sanity under 5% gain, so 300 won over a sane
        // integrated 140. Even allowing +-1% level coarseness,
        // 300 mAh over at most 3% implies 10000 > 130% design.
        assertEquals(
            140f,
            Logic.sessionChargeMah(0, hour, 2, 7500, 300f, 140f, emptyList()),
            1f
        )
        // Sane small-gain counter still wins (150 mAh / +2%).
        assertEquals(
            150f,
            Logic.sessionChargeMah(0, hour, 2, 7500, 150f, 140f, emptyList()),
            1f
        )
        // Coarse level: 100 mAh over a displayed +1% can be a
        // real ~1.3% gain on a 7500 battery; keep it.
        assertEquals(
            100f,
            Logic.sessionChargeMah(0, hour, 1, 7500, 100f, 90f, emptyList()),
            1f
        )
        // Absurdly low full-coverage delta also rejected:
        // 30 mAh over +4% implies at most ~1000 mAh capacity.
        assertEquals(
            300f,
            Logic.sessionChargeMah(0, hour, 4, 7500, 30f, 300f, emptyList()),
            1f
        )
        // NaN / infinite integrated estimate must never become
        // the session charge (NaN poisoned display + totals).
        assertEquals(
            0f,
            Logic.sessionChargeMah(
                0, hour, 36, 7500, -1f, Float.NaN, emptyList()
            ), 0.01f
        )
        assertEquals(
            0f,
            Logic.sessionChargeMah(
                0, hour, 36, 7500, -1f, Float.POSITIVE_INFINITY, emptyList()
            ), 0.01f
        )
    }
}
