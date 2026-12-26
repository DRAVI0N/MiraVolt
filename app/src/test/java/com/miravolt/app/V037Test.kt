package com.miravolt.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.3.7: corrupt-row safety. One bad row in history/sessions/
 * chargers must be skipped, never drop the rows after it (the old
 * loader kept only rows before the bad one, then the next save
 * overwrote the file and lost the rest for good).
 */
class V037Test {

    private fun historyRow(t: Long, level: Int): Map<String, Any?> = mapOf(
        "t" to t, "l" to level, "c" to false, "temp" to 31.5,
        "s" to true, "mah" to 5000, "w" to 0.0
    )

    @Test fun historyCorruptRowInMiddleKeepsRest() {
        val rows = listOf(
            historyRow(1000L, 80),
            mapOf<String, Any?>("t" to "broken", "l" to 79), // corrupt
            historyRow(2000L, 78),
            historyRow(3000L, 77)
        )
        val parsed = Logic.parseHistoryRows(rows)
        assertEquals(1, parsed.badRows)
        assertEquals(listOf(1000L, 2000L, 3000L), parsed.items.map { it.t })
        assertEquals(listOf(80, 78, 77), parsed.items.map { it.level })
    }

    @Test fun historyNonObjectRowCountsAsOneBadRow() {
        // Store turns a non-object JSON row into an empty map.
        val parsed = Logic.parseHistoryRows(
            listOf(historyRow(1000L, 80), emptyMap(), historyRow(2000L, 79))
        )
        assertEquals(1, parsed.badRows)
        assertEquals(2, parsed.items.size)
    }

    @Test fun historyOptionalFieldsAndWrongTypes() {
        // Old files without s/mah/w still parse with old defaults.
        val old = Logic.parseHistoryRows(
            listOf(mapOf("t" to 1000L, "l" to 80, "c" to true, "temp" to 30))
        )
        assertEquals(0, old.badRows)
        assertEquals(false, old.items[0].screenOn)
        assertNull(old.items[0].chargeMah)
        assertEquals(0f, old.items[0].watts)
        // Present-but-wrong-type optional fields are a bad row, and
        // only that row is lost.
        val mixed = Logic.parseHistoryRows(
            listOf(
                historyRow(1000L, 80),
                historyRow(2000L, 79) + ("mah" to "lots"),
                historyRow(3000L, 78)
            )
        )
        assertEquals(1, mixed.badRows)
        assertEquals(listOf(1000L, 3000L), mixed.items.map { it.t })
    }

    @Test fun historyAllBadAndEmpty() {
        assertEquals(0, Logic.parseHistoryRows(emptyList()).items.size)
        val allBad = Logic.parseHistoryRows(
            listOf(emptyMap(), mapOf("t" to 1L))
        )
        assertEquals(2, allBad.badRows)
        assertTrue(allBad.items.isEmpty())
    }

    private fun sessionRow(start: Long, end: Long): Map<String, Any?> = mapOf(
        "start" to start, "end" to end, "sl" to 20, "el" to 90,
        "pw" to 25.0, "pt" to 38.0, "mah" to 4000.0,
        "charger" to "c1", "plugged" to 1
    )

    @Test fun sessionsCorruptRowInMiddleKeepsRestNewestFirst() {
        val rows = listOf(
            sessionRow(1000L, 2000L),
            mapOf<String, Any?>("start" to 3000L), // corrupt: no end/sl/el
            sessionRow(5000L, 9000L),
            sessionRow(3000L, 4000L)
        )
        val parsed = Logic.parseSessionRows(rows)
        assertEquals(1, parsed.badRows)
        // Newest first, same order the old loader returned.
        assertEquals(listOf(9000L, 4000L, 2000L), parsed.items.map { it.end })
    }

    @Test fun sessionsOptionalFieldsDefault() {
        val parsed = Logic.parseSessionRows(
            listOf(mapOf("start" to 1L, "end" to 2L, "sl" to 10, "el" to 90))
        )
        assertEquals(0, parsed.badRows)
        assertEquals("", parsed.items[0].chargerId)
        assertEquals(0, parsed.items[0].plugged)
        assertEquals(0f, parsed.items[0].peakWatts)
    }

    private fun chargerRow(id: String): Map<String, Any?> = mapOf(
        "id" to id, "name" to "Charger $id", "plugged" to 1, "mv" to 9000,
        "pw" to 25.0, "first" to 1000L, "last" to 2000L,
        "verdict" to "Good", "note" to ""
    )

    @Test fun chargersCorruptRowInMiddleKeepsRest() {
        val rows = listOf(
            chargerRow("a"),
            mapOf<String, Any?>("name" to "no id"), // corrupt
            chargerRow("b"),
            chargerRow("c") + ("pw" to "fast") // corrupt type
        )
        val parsed = SmartLogic.parseChargerRows(rows)
        assertEquals(2, parsed.badRows)
        assertEquals(listOf("a", "b"), parsed.items.map { it.id })
    }

    @Test fun chargersOptionalFieldsDefault() {
        val parsed = SmartLogic.parseChargerRows(listOf(mapOf("id" to "x")))
        assertEquals(0, parsed.badRows)
        assertEquals("Charger", parsed.items[0].name)
        assertEquals(5000, parsed.items[0].typicalVoltageMv)
    }

    @Test fun hzSegmentsAndStreakSkipBadEntries() {
        val hz = SmartLogic.parseHzSegmentRows(
            listOf(
                mapOf("s" to 1L, "e" to 2L, "sl" to 90, "el" to 80, "hz" to 60),
                mapOf("s" to 3L), // corrupt
                mapOf("s" to 4L, "e" to 5L, "sl" to 80, "el" to 70, "hz" to 120)
            )
        )
        assertEquals(1, hz.badRows)
        assertEquals(listOf(60, 120), hz.items.map { it.refreshHz })

        val streak = SmartLogic.parseStreakDays(listOf(10L, "oops", 12, null))
        assertEquals(2, streak.badRows)
        assertEquals(listOf(10L, 12L), streak.items)
    }

    @Test fun validRowsParseIdenticallyToOldLoader() {
        // Numbers/types the old getLong/getInt/opt* loader produced.
        val parsed = Logic.parseHistoryRows(
            listOf(
                mapOf(
                    "t" to 1700000000000L, "l" to 55, "c" to true,
                    "temp" to 36.25, "s" to false, "mah" to 4123, "w" to 18.5
                )
            )
        )
        val s = parsed.items.single()
        assertEquals(1700000000000L, s.t)
        assertEquals(55, s.level)
        assertEquals(true, s.charging)
        assertEquals(36.25f, s.tempC)
        assertEquals(false, s.screenOn)
        assertEquals(4123, s.chargeMah)
        assertEquals(18.5f, s.watts)
    }

    // ---- fix round 2: non-finite / out-of-range stored values ----
    // org.json turns 1e999 into Infinity; keeping it made the next
    // JSONObject.put throw on save and wedged the write queue.

    @Test fun historyNonFiniteAndOutOfRangeRowsSkipped() {
        val rows = listOf(
            historyRow(1000L, 80),
            historyRow(2000L, 79) + ("temp" to Double.NaN),
            historyRow(3000L, 78) + ("temp" to Double.POSITIVE_INFINITY),
            historyRow(4000L, 999), // level out of range
            historyRow(5000L, 77) + ("mah" to 1e20),
            historyRow(6000L, 76) + ("w" to Double.NaN),
            historyRow(7000L, 75) + ("temp" to 500.0),
            mapOf<String, Any?>(
                "t" to Double.POSITIVE_INFINITY, "l" to 74,
                "c" to false, "temp" to 31.5
            ),
            historyRow(8000L, 73)
        )
        val parsed = Logic.parseHistoryRows(rows)
        assertEquals(7, parsed.badRows)
        assertEquals(listOf(1000L, 8000L), parsed.items.map { it.t })
        assertTrue(parsed.items.all {
            it.tempC.isFinite() && it.watts.isFinite() && it.level in 0..100
        })
    }

    @Test fun sessionsNonFiniteAndOutOfRangeRowsSkipped() {
        val rows = listOf(
            sessionRow(1000L, 2000L),
            sessionRow(3000L, 4000L) + ("pw" to Double.NaN),
            sessionRow(5000L, 6000L) + ("pt" to Double.POSITIVE_INFINITY),
            sessionRow(7000L, 8000L) + ("mah" to 1e20),
            sessionRow(9000L, 10000L) + ("sl" to 999),
            sessionRow(11000L, 12000L) + ("el" to -5),
            sessionRow(13000L, 14000L)
        )
        val parsed = Logic.parseSessionRows(rows)
        assertEquals(5, parsed.badRows)
        assertEquals(listOf(14000L, 2000L), parsed.items.map { it.end })
        assertTrue(parsed.items.all {
            it.peakWatts.isFinite() && it.peakTempC.isFinite() &&
                it.chargeMah.isFinite()
        })
    }

    @Test fun chargersNonFiniteAndOutOfRangeRowsSkipped() {
        val rows = listOf(
            chargerRow("a"),
            chargerRow("b") + ("pw" to Double.POSITIVE_INFINITY),
            chargerRow("c") + ("pw" to Double.NaN),
            chargerRow("d") + ("mv" to 999999),
            chargerRow("e") + ("first" to -1L),
            chargerRow("f") + ("plugged" to 999),
            chargerRow("g")
        )
        val parsed = SmartLogic.parseChargerRows(rows)
        assertEquals(5, parsed.badRows)
        assertEquals(listOf("a", "g"), parsed.items.map { it.id })
        assertTrue(parsed.items.all { it.peakWatts.isFinite() })
    }

    @Test fun hzAndStreakNonFiniteAndOutOfRangeSkipped() {
        val hz = SmartLogic.parseHzSegmentRows(
            listOf(
                mapOf("s" to 1L, "e" to 2L, "sl" to 90, "el" to 80, "hz" to 60),
                mapOf("s" to 3L, "e" to 4L, "sl" to 90, "el" to 80, "hz" to 9999),
                mapOf(
                    "s" to 5L, "e" to 6L, "sl" to 90, "el" to 80,
                    "hz" to Double.NaN
                ),
                mapOf("s" to 7L, "e" to 8L, "sl" to 999, "el" to 80, "hz" to 120),
                mapOf("s" to 9L, "e" to 10L, "sl" to 80, "el" to 70, "hz" to 120)
            )
        )
        assertEquals(3, hz.badRows)
        assertEquals(listOf(60, 120), hz.items.map { it.refreshHz })

        val streak = SmartLogic.parseStreakDays(
            listOf(10L, -5L, Double.NaN, Double.POSITIVE_INFINITY, 1e20, 12)
        )
        assertEquals(4, streak.badRows)
        assertEquals(listOf(10L, 12L), streak.items)
    }

    @Test fun drainWriteQueueContinuesAfterThrowingSnapshot() {
        // One bad snapshot throws (serialization); later snapshots
        // must still be written and the drain must finish normally
        // so Store's finally can reset the queued flag.
        val pending = ArrayDeque(listOf("bad", "good1", "good2"))
        val written = mutableListOf<String>()
        val errors = mutableListOf<Exception>()
        Logic.drainWriteQueue(
            next = { pending.removeFirstOrNull() },
            write = { item ->
                if (item == "bad") throw IllegalStateException("boom")
                written.add(item)
            },
            onError = { errors.add(it) }
        )
        assertEquals(listOf("good1", "good2"), written)
        assertEquals(1, errors.size)
        assertTrue(pending.isEmpty())
    }

    @Test fun validEdgeRowsStillParse() {
        // Boundary values import accepts must survive stored parsing.
        val history = Logic.parseHistoryRows(
            listOf(
                mapOf<String, Any?>(
                    "t" to 1000L, "l" to 0, "c" to false,
                    "temp" to -20.0, "mah" to 0, "w" to 0.0
                ),
                mapOf<String, Any?>(
                    "t" to 2000L, "l" to 100, "c" to true,
                    "temp" to 80.0, "mah" to 30000, "w" to 300.0
                )
            )
        )
        assertEquals(0, history.badRows)
        assertEquals(2, history.items.size)
        val streak = SmartLogic.parseStreakDays(listOf(0L, 20000L))
        assertEquals(0, streak.badRows)
        assertEquals(listOf(0L, 20000L), streak.items)
    }
}
