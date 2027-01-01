package com.miravolt.app

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Pure calculations, kept Android-free so they can be unit tested on the JVM. */
object Logic {

    data class Sample(
        val t: Long,
        val level: Int,
        val charging: Boolean,
        val tempC: Float,
        val screenOn: Boolean,
        val chargeMah: Int? = null, // remaining charge counter, if reported
        val watts: Float = 0f, // live power at sample time; 0 = not reported (v0.3)
        val voltageMv: Int = 0, // v0.4.9: battery voltage; 0 = not reported
        val voltageCoarse: Boolean = false, // true = whole-volts only (OPPO)
        // v0.4.37 period identity: plugged state at sample time
        // (-1 = old row, unknown) and monotonic clock bases, so
        // the period and deep sleep derive from history across
        // service restart / install-over instead of resetting.
        val plugged: Int = -1,
        val elapsedMs: Long = -1L,
        val uptimeMs: Long = -1L
    ) {
        /** Charge side of the period: plug state wins over the
         *  charging status (status flickers, plugged-not-charging
         *  at a charge limit is still plugged in). Old rows have
         *  no plug state and fall back to the charging flag. */
        val periodSide: Boolean
            get() = if (plugged >= 0) plugged != 0 else charging
    }

    data class Session(
        val start: Long,
        val end: Long,
        val startLevel: Int,
        val endLevel: Int,
        val peakWatts: Float,
        val peakTempC: Float,
        val chargeMah: Float,
        val chargerId: String = "",   // v0.2 charger pehchan; "" = unknown/old
        val plugged: Int = 0
    ) {
        val gained: Int get() = endLevel - startLevel
        val durationMs: Long get() = max(0L, end - start)
        val speedPerHour: Float
            get() = if (durationMs > 0) gained * 3600000f / durationMs else 0f
        /** Estimated full capacity from this session, or null if too small to trust. */
        val estimatedCapacityMah: Float?
            get() = if (gained >= 20 && chargeMah > 0f) chargeMah * 100f / gained else null
    }

    data class DrainStats(
        val activePerHour: Float?,
        val idlePerHour: Float?,
        val screenOnMs: Long,
        val totalDrop: Int,
        val estimatedTotalSotMs: Long?
    )

    /**
     * Active (screen-on) vs idle (screen-off) drain from stored samples.
     * Only discharging segments of at most 30 minutes are counted, so gaps
     * where the app was not running do not distort the rates.
     */

    /**
     * Shared charge-counter glitch guard (v0.4.9), used by drain AND
     * health paths: a counter delta implying far more percent than the
     * level actually moved (more than levelDelta + 3%) is a counter
     * reset/glitch, not real charge. A flat level with a sane small
     * counter delta still passes (fractional % is real).
     */
    fun counterImpliedPercent(
        counterDeltaMah: Float, referenceCapacityMah: Int
    ): Float? {
        if (referenceCapacityMah !in 500..20000) return null
        if (!counterDeltaMah.isFinite()) return null
        return kotlin.math.abs(counterDeltaMah) * 100f / referenceCapacityMah
    }

    fun isCounterGlitch(
        counterDeltaMah: Float, levelDeltaPercent: Int,
        referenceCapacityMah: Int
    ): Boolean {
        val implied = counterImpliedPercent(
            counterDeltaMah, referenceCapacityMah) ?: return true
        return implied > kotlin.math.abs(levelDeltaPercent) + 3f
    }

    /**
     * Guard reference when capacity/design is unknown (v0.4.14):
     * remaining counter / level estimates full capacity, the
     * same derivation dischargePeriods has used since v0.4.12.
     * Null when the pair cannot imply a plausible capacity
     * (500..20000) — the counter reading is then unguardable
     * and must not count, instead of counting unguarded (the
     * 0.4.13 bug: capacity 0 switched the glitch guard off and
     * a 2000 mAh reset read as real usage). Not coerced into
     * range: an out-of-range derivation is itself evidence the
     * counter/level pair is inconsistent.
     */
    private fun derivedCapacityMah(counterMah: Int?, level: Int): Int? {
        if (counterMah == null || counterMah <= 0) return null
        if (level !in 1..100) return null
        return (counterMah * 100 / level).takeIf { it in 500..20000 }
    }

    /**
     * One robust reference capacity for a period/session when
     * capacity/design is unknown (v0.4.17, guarded v0.4.18).
     * Only own-state samples count — a stale opposite-state
     * sample poisoned the reference in both periodStats
     * (v0.4.16) and chargingDetail's direct-gain guard. The
     * earliest sample alone is not trusted either: it can be
     * the glitch (2000 mAh at 80% before sane 6000 -> 5925
     * read 3.0% for 75 mAh). Derived counter/level references
     * vote by median, except a counter reset makes the
     * post-reset majority wrong (7500, then 5063/5032) — sane
     * segment deltas (75 mAh per 1% = 7500) then pick the
     * derived reference closest to them.
     *
     * v0.4.18 guards on that exception, because a consistent
     * glitch pair abused it: 2000 at 80% -> 1975 at 79% was
     * the lone segment candidate (2500) and beat a sane
     * ~7500 majority, so Used read "7.0% (175 mAh)" for a 1%
     * drop and a sane 1500 mAh charging gain was rejected.
     * A candidate far from the median may override it only
     * when (a) a derived reference OUTSIDE the candidate
     * segment corroborates it (the pre-reset sample does;
     * the glitch pair only corroborates itself), (b) a strict
     * derived majority's own segment slope is the candidate
     * (post-reset samples slope to 7500 while their absolute
     * derived value is offset; a sane majority never slopes
     * to the glitch pair's candidate), and (c) the picked
     * reference fits every segment's level movement at least
     * as well as the median (flat 75 mAh segments imply 3%
     * against 2500 while the level never moved).
     *
     * Exactly two derived references that disagree by more
     * than 25% have no majority at all — the upper median
     * arbitrarily picked 20000 over 7500 and a glitch direct
     * gain of 4000 mAh for +20% was accepted (v0.4.18).
     * That is honestly null. Null = no honest reference.
     *
     * v0.4.19 guards the bypass of (a)+(b): a glitch trio
     * (1250/1275/1275, derived 2500 x3) plus a sane strict
     * majority (4500/4525, derived ~7500 x5) whose only
     * level move was one stuck segment (25 mAh / 1%, slope
     * 2500) — the duplicate trio sample corroborated the
     * candidate, the stuck segment satisfied (b), level fit
     * tied, and 2500 beat the 5-vs-3 majority (sane 1500
     * mAh gain null, glitch 500 accepted; tie 3-vs-3 too).
     * Now an override must also: (d) respect direction and
     * physics — a below-median candidate backed by 3+
     * candidate-valued samples is the stuck/glitch-trio
     * shape and the derived majority wins (the lone-witness
     * counter jump-up of v0.4.14, candidate below an offset
     * median, still overrides), and majority remaining
     * counters must fit inside the candidate capacity
     * (4500 mAh remaining kills a 2500 candidate);
     * (e) be corroborated by a sample that
     * is not part of the same contiguous candidate cluster
     * as a candidate segment (a duplicate trio member is
     * not an independent witness; the pre-reset sample is);
     * and (f) match the majority cluster's aggregate slope
     * over all its level moves, not one stuck/jump segment
     * while the rest contradict it — and when 3+ derived
     * samples back the candidate, the majority must slope
     * to it over at least 2% of level movement, so a lone
     * stuck segment cannot outvote a derived majority.
     *
     * v0.4.20 fixes the count variant of that hole: (f)'s
     * 2% requirement was keyed on candidate backing, so a
     * glitch pair (7500 at 50% x2, derived 15000) or a
     * single witness (3000 at 60%, derived 5000) plus a
     * strict sane majority of 5-6 whose only level move
     * was one 1% jump/stuck segment still overrode the
     * majority (glitch 3000/1000 mAh accepted, sane 1500
     * null; below-pair 1250 at 50% x2 against a low-level
     * majority whose counters fit inside the 2500
     * candidate, sane 1500 null, glitch 500 accepted;
     * discharge mirrors wrong too). The requirement is
     * now keyed on the majority itself: a majority of 3+
     * derived votes must slope to the candidate over at
     * least 2% of level movement, however few samples
     * corroborate the candidate. Only a majority of 2 —
     * the counter-reset (6000 at 80% -> 4000 at 79% ->
     * 3925 at 78%) and counter jump-up (3750 at 50% ->
     * 5750 at 51% -> 5825 at 52%) shapes — may still
     * override on a single 1% slope segment.
     *
     * v0.4.21 fixes four round-5 variants. (1) The
     * candidate-agrees-with-median early return used a
     * loose 25% tolerance, so a single witness derived
     * 6000/9000 within 25% of a strict sane majority of
     * 5-6 (~7500) flipped it through one stuck/jump
     * segment (glitch 1200/1800 accepted, sane 1500
     * null); agreement is now the same 15% cluster
     * tolerance as everywhere else, and anything looser
     * goes through the full override guards. (2) An
     * above tie (derived 15000 x3-4 vs ~7500 x3-4) let
     * the upper median arbitrarily pick the glitch
     * cluster (glitch 3000 accepted, sane 1500 null); a
     * median cluster with no strict majority over far
     * votes, when the slope candidate agrees with it (or
     * there is no slope candidate), is honestly null,
     * like two disagreeing samples. (3) Spread sane
     * votes with a tight median cluster of only 2 let a
     * 1% stuck/jump segment override five sane votes
     * (glitch 3000/500 accepted, sane 1500 null;
     * discharge "7.0% (1050 mAh)"); the 2% requirement
     * now counts every derived vote that disagrees with
     * the candidate, not just the tight cluster, and an
     * override also fails when spread non-candidate
     * votes at least match the tight cluster. (4) One
     * flat duplicate of the last sample inflated the
     * reset/jump-up offset majority from 2 to 3 and the
     * 2% rule blocked the override (2.481%/1.670%
     * instead of 2.0%); a single exact flat repeat in
     * that shape — witness level-adjacent before the
     * offset cluster, continuous level progression —
     * carries no new evidence and does not count toward
     * the 2% threshold.
     *
     * v0.4.22 is a principled redesign of the vote, after
     * round 6 showed the patches fighting each other.
     * Flat repeats still vote (persistence is majority
     * evidence, v0.4.19/20), so the fixes are in how a
     * tie, an ambiguous candidate and a duplicate-heavy
     * offset majority are judged. (1) A clean tie (a far
     * cluster at least matching the median cluster) is
     * resolved by slope evidence, not by the arbitrary
     * upper median: self-consistent slope segments
     * (slope and both endpoint derived values agreeing)
     * moving at least 2% and outmoving the opposing
     * side pick that side — a glitch cluster of flat
     * repeats (15000 x3) tying a sane cluster sloping
     * to 7500 over 2% read sane 1500 null / glitch 3000
     * accepted, discharge "1.0% (150 mAh)" for a 2%
     * drop. With only weak slope evidence a
     * below-median candidate still cannot flip the
     * median (the v0.4.19 stuck-trio tie, and a stale
     * 2500 pair against a 20-21% majority), while a
     * candidate at/above the median in a tie is
     * honestly null (v0.4.21 above tie). (2)
     * Disagreement is 15% everywhere: two samples 20%
     * apart (9000 vs 7500) and a 20-25% tie (9000 x3
     * flat vs sane ~7500, jump segment sloping to 9000)
     * are no majority, where the old 25% far threshold
     * let the upper median stand and glitch 1800 was
     * accepted. (3) Candidate agreement within 15%
     * returns the median vote, not the picked minority
     * witness (6520 picked over a ~7483 majority: sane
     * 1500 null, glitch 1304 accepted). (4) An override
     * candidate only 15-25% from the median is ambiguous
     * small-offset/stuck evidence and the majority wins
     * — a sane majority of 3 with one flat duplicate
     * was flipped by a single 6000/9000 witness through
     * the v0.4.21 duplicate discount; a real counter
     * reset/jump-up offset is far (>25%: 7500 vs
     * 5063/11201). (5) The corroborating witness must
     * sit next to the majority cluster in derived order
     * with a continuous level (within 1%): a stale
     * witness far from the cluster corroborates
     * nothing. (6) Flat duplicates of the reset/jump-up
     * last sample (x3 read 2.490%/1.670% instead of
     * 2.0%) count once toward the 2%-slope threshold
     * when the witness is level-adjacent in progression
     * (80 -> 79, 50 -> 51) — distinct evidence, not
     * persistence, is what that threshold measures; a
     * same-level witness gets no such discount.
     *
     * v0.4.23 fixes the round-7 variants of that design.
     * (1) Both tie clusters sloping self-consistently
     * (glitch 15000 over 2% vs sane 7500 over 1%) won
     * the span contest for the glitch (sane 1500 null,
     * glitch 3000 accepted; 4 vs 4 and discharge the
     * same): slope evidence on both sides is evidence
     * for neither, whatever the span difference, and
     * the tie is honestly null — while sane slope
     * against glitch flat repeats still picks sane.
     * (2) Equal tight clusters within 15% (8400 x3 flat
     * vs sane 7500 sloping; exact-15% 8625; two samples
     * 12-15% apart) merged into one loose cluster and
     * the upper median stood (sane 1500 null, glitch
     * 1680 accepted): equal tight clusters are a tie at
     * any separation, resolved by slope evidence or
     * honestly null, with no 15% discontinuity. (3) A
     * same-level or level-gap-2 reset/jump-up witness
     * with a duplicated last sample (5925 at 79% ->
     * 4000 at 79% -> 3925 at 78% twice read 1.48%
     * instead of 1.0% (75 mAh); gap-2 6075 at 81% read
     * 3.48% for 3%) got no duplicate discount and, at
     * gap 2, no corroboration: a counter-discontinuity
     * witness next to the offset cluster now counts at
     * any level gap, guarded by the offset size so the
     * v0.4.20 stuck shape still cannot flip a majority.
     * (4) Wide-spread votes with no tight majority
     * (7500, 7500, 9000, 10000, 11000, 12000, 15000,
     * 15000) made the isolated upper median 11000 a
     * fake consensus (sane 1500 null, glitch 2200
     * accepted): a median with no tight pair of votes
     * near it is not a consensus and reads honestly
     * null, while spread votes around a tight pair at
     * the median (v0.4.21) still stand.
     *
     * v0.4.24 fixes the round-8 variants. (1) Slope
     * span was summed over segment traversals, so
     * oscillation manufactured it: a glitch cluster
     * derived 15000 x4 by bouncing 7500 at 50% ->
     * 7650 at 51% twice read as a 2% slope span and
     * beat sane flat repeats in a tie (sane 1500 null,
     * glitch 3000 accepted), and a sane majority
     * oscillating 4500 at 60% -> 4550 at 61% twice let
     * one stuck segment meet the override's 2%
     * majority-slope requirement (sane 1500 null,
     * glitch 1000 accepted). Span is now distinct
     * level intervals covered, never summed repeats —
     * in the tie span, the clean-tie self-consistent
     * spans, the override agreeing span and aggregate
     * (per-interval median delta), the candidate-slope
     * target (per-interval median slope) and the
     * level-fit excess (per interval range). (2) The
     * median's tight pair only had to sit within 15%
     * of it, so wide-spread votes 7500, 7500, 9600,
     * 9800, 11000, 12000, 15000, 15000 supported the
     * fake 11000 median with the 9600/9800 pair ~13%
     * below it (sane 1500 null, glitch 2200 accepted):
     * the pair must now sit tight to the median
     * itself, within 5%.
     *
     * v0.4.25 fixes the round-9 drift variants of (1):
     * distinct intervals alone still manufactured a
     * span when the level drifted instead of bouncing
     * on one interval — a glitch cluster 7500 at 50%
     * -> 7650 at 51% -> 7350 at 49% -> 7500 at 50%
     * covers distinct intervals 50 and 49 and beat
     * sane flat repeats in a tie (sane 1500 null,
     * glitch 3000 accepted), and a sane majority
     * drifting 4500 at 60% -> 4550 at 61% -> 4450 at
     * 59% -> 4500 at 60% met the override's 2%
     * majority-slope requirement the same way (sane
     * 1500 null, glitch 1000 accepted; counter-varying,
     * 3-interval and discharge mirrors the same).
     * Slope span is now only the distinct intervals
     * of one contiguous monotonic run, capped by the
     * net directional movement of the relevant
     * samples — in the tie span and segment-slopes-to
     * check, the clean-tie self-consistent spans and
     * median-agreement check, and the override
     * agreeing span. A monotonic up-2 run then fully
     * undone nets to zero and counts for nothing, the
     * same family. Genuine monotonic movement, the
     * reset/jump-up net 1% segment and partial
     * overlap ending net positive keep their span.
     *
     * v0.4.26 fixes the round-10 variants of that cap.
     * (1) The net cap ran over every relevant sample,
     * so a distant or interleaved same-cluster sample
     * inflated it: a drifting glitch cluster plus a
     * later 7800 at 52% won a tie, and an earlier
     * majority 4350 at 58% before the witness let a
     * drifting majority meet the override's 2%. Span
     * is now one run inside one contiguous block of
     * relevant samples, net of that block only.
     * (2) A run joined segments across gaps and
     * interleaves, so segments over noncontiguous
     * intervals {50, 53} read as span 2 and flipped
     * tie and override; adjacent segments join only
     * with contiguous intervals and no forward jump.
     * (3) Drift ending net +1 capped a recovery span
     * of 2 to a decisive genuine-looking 1% on the
     * low side and in the segment-slopes-to check; a
     * run whose net is below its span now counts for
     * nothing. Genuine monotonic 1%/2%, flat pause,
     * partial overlap net +2 and the reset net 1%
     * segment keep their span.
     *
     * v0.4.27 fixes the round-11 block-splitter bypass
     * of (1): judging a run only inside its own block
     * hid relevant samples in other blocks, so one
     * interleaved sample from the other cluster split
     * the block and a trough/drift recovery read as
     * genuine slope (tie glitch 3000 / low 1000,
     * override recovery glitch 1000, a split stuck
     * drift blocking a genuine low 1% through
     * segment-slopes-to, a run undone in another block
     * still winning, discharge 4.0% (600 mAh)). A run
     * now counts only for retained new territory over
     * ALL relevant samples: how far its end goes past
     * the prior relevant maximum (and its own start),
     * minus the later undo below its end among later
     * relevant samples, must reach its span. That is
     * deliberately not the global net over relevant
     * samples — a distant same-cluster sample after a
     * drift (the round-10 hole) cannot inflate it,
     * because the recovery still reaches no territory
     * past the prior peak. Genuine monotonic movement
     * retained in flat repeats in another block, a
     * genuine majority slope past an earlier lower
     * majority sample and the reset net 1% segment
     * keep their span.
     *
     * v0.4.28 fixes the round-12 assignment and
     * retained-credit holes. (1) The relevant set was
     * the exact tight group (tie) or the 15% cluster
     * (clean tie / override), so a prior/later sample
     * derived 6-7% off its cluster — or 12500 against
     * a 15000 target, 8790 against a 7500 majority,
     * just outside 15% — was invisible to the retained
     * cap and a recovery/undone run won (tie glitch
     * 3000 / low 1000, segment-slopes-to blocking a
     * genuine low, discharge 4.0% (600 mAh), override
     * glitch 1000). Relevant samples and segment
     * endpoints are now assigned to the nearest
     * competing cluster centre in log space (geometric
     * midpoint boundary), with no 5%/15% membership
     * flip: a sample nearer this cluster than the
     * competing one is this cluster's territory
     * evidence, however far outside the tight group.
     * (2) A genuine run split by an interleave, then a
     * partial dip and recovery to its end, was
     * destroyed by the later trough while the same
     * dip+recover in one block stood. Retained
     * territory is now credited when the dip never
     * reaches the run start and the level recovers to
     * the run end; a dip to the run start is a full
     * undo and earns no credit even if it recovers
     * again, split or in one block — oscillation
     * stays honestly null, partial overlap stands.
     *
     * v0.4.29 fixes the round-13 midpoint flip of that
     * assignment: a prior/later/peak sample derived just
     * on the other side of the geometric midpoint (10200
     * against 15000/7500, midpoint 10607; 6300/5950
     * against 7500/5000, midpoint 6124) was assigned to
     * the wrong side only, so its peak/trough never
     * capped the recovery/undone run (tie glitch 3000 /
     * low 1000, segment-slopes-to blocking a genuine
     * low, override glitch 1000, discharge 4.0%
     * (600 mAh), clean-tie glitch 3000, a band recovery
     * sample destroying a genuine dip+recover, a band
     * full undo reading as a partial dip). A sample
     * within the tight 5% tolerance of the midpoint —
     * the app's corroboration resolution, so its
     * log-distance to the two centres differs by less
     * than that resolution — and tight to neither
     * centre is honestly ambiguous and assigned to
     * both sides, capping both. Outside the band the
     * nearer centre still owns the sample: a genuine
     * run past a clearly other-side peak (9500 against
     * 15000/7500, 7000 against 5000/7500) and the
     * 14038/12500/8790 near-cluster cases keep their
     * outcomes.
     */
    private fun robustReferenceMah(
        samples: List<Sample>, charging: Boolean
    ): Int? {
        val own = samples.filter { it.charging == charging }
            .sortedBy { it.t }
        // Derived reference per own sample, keeping the sample
        // index so candidate corroboration can tell a segment's
        // own endpoints from an independent witness.
        val derivedPairs = own.mapIndexedNotNull { i, smp ->
            derivedCapacityMah(smp.chargeMah, smp.level)
                ?.let { i to it }
        }
        val derived = derivedPairs.map { it.second }
        if (derived.isEmpty()) return null
        fun median(values: List<Int>): Int =
            values.sorted()[values.size / 2]
        fun close(a: Int, b: Int, percent: Int): Boolean =
            a * 100 <= b * (100 + percent) &&
                b * 100 <= a * (100 + percent)
        // Nearest-cluster assignment (v0.4.28, midpoint
        // ambiguity band v0.4.29): a derived value belongs
        // to the competing cluster centre it is nearest
        // in log space; the boundary is the geometric
        // midpoint sqrt(centre * other), checked in exact
        // integer arithmetic. No tight-group or 15%
        // membership threshold, so a prior/later sample
        // 6-7% off its cluster (or 12500 against 15000,
        // 8790 against 7500) is still that cluster's
        // relevant territory evidence. But the exact
        // midpoint must not flip the assignment: a value
        // within the tight 5% tolerance of the midpoint
        // (value/midpoint in [1/1.05, 1.05], i.e.
        // value^2/(centre*other) in [1/1.1025, 1.1025])
        // is nearer one centre by less than the app's
        // corroboration resolution, so unless it is tight
        // to a centre itself it is honestly ambiguous and
        // assigned to both sides, capping both. Outside
        // the band the nearer centre owns the sample, so
        // a genuine run past a clearly other-side peak
        // still stands.
        fun assignedTo(
            value: Int, centre: Int, others: List<Int>
        ): Boolean = others.all { other ->
            if (other == centre) true
            else {
                val nearer = if (centre <= other)
                    value.toLong() * value <=
                        centre.toLong() * other
                else value.toLong() * value >=
                    centre.toLong() * other
                val valueSq = value.toLong() * value
                val midpointSq =
                    centre.toLong() * other
                val ambiguousBand =
                    !close(value, centre, 5) &&
                        !close(value, other, 5) &&
                        10000L * valueSq <=
                            11025L * midpointSq &&
                        11025L * valueSq >=
                            10000L * midpointSq
                nearer || ambiguousBand
            }
        }
        fun assignedIdx(
            centre: Int, others: List<Int>
        ): List<Int> = derivedPairs
            .filter { assignedTo(it.second, centre, others) }
            .map { it.first }
        // Two samples disagreeing by more than the 15%
        // cluster tolerance have no majority at all
        // (v0.4.22; the old 25% threshold let 9000 vs 7500
        // stand as a 9000 reference). Honestly null.
        if (derived.size == 2 &&
            !close(derived[0], derived[1], 15)
        ) return null
        val medianDerived = median(derived)
        // Clean tie (v0.4.22): a far cluster (votes more
        // than 15% from the median, agreeing with each
        // other within 15%) at least matching the tight
        // median cluster, the two clusters together
        // holding most votes, means the upper median is
        // an arbitrary pick between two clusters, not a
        // consensus. Spread votes around a tight cluster
        // of 2 (v0.4.21 hole 3) are not a tie — the
        // median cluster is the only consensus there is,
        // and the override guards below protect it.
        val medianClusterCount = derived.count {
            close(it, medianDerived, 15)
        }
        val farVotes = derived.filter {
            !close(it, medianDerived, 15)
        }
        val farClusterCount = farVotes.maxOfOrNull { v ->
            farVotes.count { close(it, v, 15) }
        } ?: 0
        // Tight clusters (v0.4.23): sorted votes split at
        // gaps over 5% — a cluster whose votes corroborate
        // each other tightly, unlike the loose 15% cluster
        // above. Two equal tight clusters holding most
        // votes are a tie at ANY separation: within 15%
        // they used to merge into one loose cluster and
        // the upper median arbitrarily picked the higher
        // one (8400 x3 flat vs sane 7500 sloping: sane
        // 1500 null, glitch 1680 accepted; exact-15% and
        // two samples 12-15% apart the same). Slope
        // evidence or honest null decides such a tie,
        // with no threshold discontinuity at 15%.
        val tightGroups = mutableListOf<MutableList<Int>>()
        for (v in derived.sorted()) {
            val last = tightGroups.lastOrNull()
            if (last == null || v * 100 > last.last() * 105)
                tightGroups += mutableListOf(v)
            else last += v
        }
        val tightCounts = tightGroups.map { it.size }
            .sortedDescending()
        val equalTightTie = tightGroups.size >= 2 &&
            tightCounts[0] == tightCounts[1] &&
            (tightCounts[0] + tightCounts[1]) * 2 >
                derived.size
        val cleanTie = equalTightTie ||
            (farClusterCount > 0 &&
                farClusterCount >= medianClusterCount &&
                (medianClusterCount + farClusterCount) * 2 >
                    derived.size)
        // Median support (v0.4.23, tightened v0.4.24):
        // the median vote is a consensus only when a
        // tight pair of votes sits tight to the median
        // itself, within 5%. Wide-spread votes (7500,
        // 7500, 9000, 10000, 11000, 12000, 15000, 15000)
        // have tight pairs only far from the isolated
        // upper median 11000, which nobody corroborates
        // — sane 1500 read null and glitch 2200 was
        // accepted against that fake consensus. The
        // 9600/9800 variant corroborated each other ~13%
        // below the median and passed the old 15% window
        // (sane 1500 null, glitch 2200 accepted): a pair
        // tight to each other but far from the median
        // supports itself, not the median. Spread votes
        // around a tight pair at the median (v0.4.21:
        // 7500/7622) are supported and stand. A single
        // vote is the only evidence there is and stands
        // alone.
        val medianTightSupport = derived.size == 1 ||
            derived.indices.any { i ->
                derived.indices.any { j ->
                    j > i &&
                        close(derived[i], derived[j], 5) &&
                        close(derived[i], medianDerived, 5) &&
                        close(derived[j], medianDerived, 5)
                }
            }
        fun medianOrNull(): Int? =
            if (medianTightSupport) medianDerived else null
        // Segment slope candidates: value + endpoint
        // indices + level movement.
        val candidates = mutableListOf<IntArray>()
        for (i in 0 until own.size - 1) {
            val a = own[i]; val b = own[i + 1]
            if (a.chargeMah == null || b.chargeMah == null) continue
            val levelDelta = if (charging) b.level - a.level
                else a.level - b.level
            val delta = if (charging) b.chargeMah - a.chargeMah
                else a.chargeMah - b.chargeMah
            if (levelDelta >= 1 && delta > 0) {
                (delta * 100 / levelDelta)
                    .takeIf { it in 500..20000 }
                    ?.let {
                        candidates += intArrayOf(
                            it, i, i + 1, levelDelta)
                    }
            }
        }
        if (candidates.isEmpty())
            return if (cleanTie) null else medianOrNull()
        // Distinct level intervals (v0.4.24): a segment
        // covers the unit intervals between its endpoint
        // levels (50% -> 52% covers 50 and 51). Slope
        // span is never the sum over traversals —
        // oscillating 50% -> 51% -> 50% -> 51% covers
        // one interval, not a 2% span, however often it
        // repeats. The candidate target uses distinct
        // intervals, so repeats manufacture nothing.
        fun segmentIntervals(c: IntArray): Set<Int> {
            val a = own[c[1]].level
            val b = own[c[2]].level
            return (min(a, b) until max(a, b)).toSet()
        }
        // Monotonic-run span (v0.4.25, block rules
        // v0.4.26, retained-territory cap v0.4.27):
        // distinct intervals alone still let
        // drift manufacture a span — 50% -> 51% -> 49%
        // -> 50% covers the distinct intervals 50 and
        // 49, and a recovery 48% -> 49% -> 50% after a
        // drop is even a contiguous run, yet the
        // movement nets to zero. Slope span is only
        // the distinct intervals of one run inside one
        // contiguous block of relevant samples
        // (consecutive sample indices): a distant or
        // interleaved same-cluster sample outside the
        // block cannot inflate the net cap (drift plus
        // a later 7800 at 52%, an earlier majority
        // 4350 at 58% before the witness). Adjacent
        // segments join one run only when their
        // intervals are contiguous with the run so far
        // and the next segment does not jump forward
        // past the previous segment's end — segments
        // over {50, 53}, across a level gap or across
        // interleaved samples, are separate runs, never
        // one span of 2. Flat pauses and partial
        // overlap (dip inside the run range, ending
        // net +2) still join. A run counts only when
        // both its own net movement and its block's
        // net movement reach its span and the block
        // stays inside its net range: drift ending
        // net +1 with a recovery span of 2 is not a
        // genuine decisive 1% (low side or
        // segment-slopes-to), and a monotonic up-2 run
        // then undone counts for nothing. Genuine
        // monotonic 1%/2%, pause, partial overlap net
        // +2 and the reset/jump-up net 1% segment keep
        // their span. Every span path below (tie,
        // clean tie, override) uses this.
        //
        // Retained-territory cap (v0.4.27): the block
        // rules alone are split by one interleaved
        // sample from the other cluster, hiding prior
        // drift/trough and later undo in other blocks —
        // a recovery run in its own block then reads as
        // genuine. So a run also counts only when its
        // retained new territory over ALL relevant
        // samples reaches its span: its end past the
        // prior relevant maximum (and its own start,
        // so an earlier lower sample cannot credit a
        // jump into the run), minus the later undo
        // below its end among later relevant samples.
        // Not the global net over relevant samples: a
        // distant same-cluster sample after a drift
        // cannot inflate the cap, because the recovery
        // reaches no territory past the prior peak.
        // Retained territory below the span counts for
        // nothing, never as a decisive smaller span.
        fun monotonicSpan(
            cs: Collection<IntArray>,
            relevantIdx: Collection<Int>
        ): Int {
            if (cs.isEmpty()) return 0
            fun pos(level: Int): Int =
                if (charging) level else -level
            // Contiguous blocks of relevant samples:
            // maximal runs of consecutive indices.
            val relevant = relevantIdx.toSet().ifEmpty {
                cs.flatMap { listOf(it[1], it[2]) }.toSet()
            }
            val blockOf = mutableMapOf<Int, IntRange>()
            var blockStart: Int? = null
            var prevIdx: Int? = null
            fun closeBlock() {
                val start = blockStart ?: return
                val range = start..prevIdx!!
                for (i in range) blockOf[i] = range
                blockStart = null
            }
            for (idx in relevant.sorted()) {
                if (prevIdx == null || idx != prevIdx!! + 1) {
                    closeBlock()
                    blockStart = idx
                }
                prevIdx = idx
            }
            closeBlock()
            // Group segments by their block; a segment
            // whose endpoints are not in one relevant
            // block is its own block.
            val byBlock = mutableMapOf<IntRange,
                MutableList<IntArray>>()
            for (c in cs) {
                val block = blockOf[c[1]]
                    ?.takeIf { c[2] in it }
                    ?: (c[1]..c[2])
                byBlock.getOrPut(block) {
                    mutableListOf()
                } += c
            }
            var best = 0
            for ((block, segs) in byBlock) {
                val blockFirstPos = pos(own[block.first].level)
                val blockLastPos = pos(own[block.last].level)
                val blockNet = blockLastPos - blockFirstPos
                // Drift excursion: the block leaves the
                // range its net movement spans (overshoot
                // then undo, undershoot then recovery).
                val rangeLo = min(blockFirstPos, blockLastPos)
                val rangeHi = max(blockFirstPos, blockLastPos)
                val excursion = block.any {
                    pos(own[it].level) !in rangeLo..rangeHi
                }
                if (excursion) continue
                var runSegs = mutableListOf<IntArray>()
                var runIntervals = mutableSetOf<Int>()
                fun flushRun() {
                    if (runSegs.isEmpty()) return
                    val span = runIntervals.size
                    val runStartIdx = runSegs.first()[1]
                    val runEndIdx = runSegs.last()[2]
                    val runStartPos =
                        pos(own[runStartIdx].level)
                    val runEndPos =
                        pos(own[runEndIdx].level)
                    val runNet = runEndPos - runStartPos
                    // Retained new territory (v0.4.27,
                    // dip+recover credit v0.4.28): prior
                    // relevant samples in other blocks cap
                    // the run at the territory past their
                    // maximum. Later relevant samples undo
                    // it by where they leave it: a partial
                    // dip that never reaches the run start
                    // and recovers to the run end retains
                    // the territory (the split form of the
                    // in-block partial overlap), a partial
                    // dip left unrecovered retains only
                    // what is left, and a dip to the run
                    // start is a full undo earning no
                    // credit even if the level recovers
                    // again — oscillation, split or in
                    // one block, is not slope evidence.
                    val priorMaxPos = relevant
                        .filter { it < runStartIdx }
                        .maxOfOrNull { pos(own[it].level) }
                    val basePos = max(runStartPos,
                        priorMaxPos ?: runStartPos)
                    val newTerritory = runEndPos - basePos
                    val laterPositions = relevant
                        .filter { it > runEndIdx }
                        .sorted()
                        .map { pos(own[it].level) }
                    val laterTrough =
                        laterPositions.minOrNull()
                    var retained = when {
                        laterTrough == null -> newTerritory
                        laterTrough <= runStartPos ->
                            min(newTerritory,
                                laterTrough - basePos)
                        else -> min(newTerritory,
                            laterPositions.last() - basePos)
                    }
                    // Full undo inside the run itself
                    // (v0.4.28): segments joined across a
                    // return to the run start after first
                    // reaching the run end are the same
                    // oscillation as the split form, not
                    // a partial overlap. A dip that stays
                    // above the start still joins.
                    val firstPeakIdx =
                        (runStartIdx..runEndIdx)
                            .firstOrNull {
                                it in relevant &&
                                    pos(own[it].level) >=
                                        runEndPos
                            }
                    if (firstPeakIdx != null &&
                        (firstPeakIdx..runEndIdx).any {
                            it in relevant &&
                                pos(own[it].level) <=
                                    runStartPos
                        }
                    ) retained = min(retained, 0)
                    if (span > best && runNet >= span &&
                        blockNet >= span && retained >= span
                    ) best = span
                }
                for (c in segs.sortedBy { it[1] }) {
                    val intervals = segmentIntervals(c)
                    val prev = runSegs.lastOrNull()
                    val joins = prev != null &&
                        pos(own[c[1]].level) <=
                            pos(own[prev[2]].level) &&
                        intervals.min() <=
                            runIntervals.max() + 1 &&
                        intervals.max() >=
                            runIntervals.min() - 1
                    if (!joins) {
                        flushRun()
                        runSegs = mutableListOf()
                        runIntervals = mutableSetOf()
                    }
                    runSegs += c
                    runIntervals += intervals
                }
                flushRun()
            }
            return best
        }
        // Candidate target from per-interval median
        // slopes: one vote per distinct interval, so
        // re-traversing a stuck interval cannot outvote
        // genuine segments over other intervals.
        val intervalSlopes =
            mutableMapOf<Int, MutableList<Int>>()
        for (c in candidates)
            for (interval in segmentIntervals(c))
                intervalSlopes.getOrPut(interval) {
                    mutableListOf()
                } += c[0]
        val target = median(
            intervalSlopes.values.map { median(it) }
        )
        val picked = derived.minByOrNull {
            kotlin.math.abs(
                kotlin.math.ln(it.toDouble() / target)
            )
        } ?: return medianOrNull()
        // Equal tight-cluster tie (v0.4.23): two tight
        // clusters of equal size holding most votes, at
        // any separation. Self-consistent slope span per
        // cluster (segments sloping to the cluster value
        // with both endpoints in the cluster) is the only
        // evidence that can break the tie. Both clusters
        // sloping — glitch 15000 over 2% against sane
        // 7500 over 1%, any span difference — is evidence
        // for neither: honestly null both, where the old
        // span contest picked the wider span. One cluster
        // sloping over at least 2% against flat repeats
        // picks that cluster. A 1% slope on the low side
        // overturns the arbitrary upper median unless the
        // high cluster's own segment slopes to the low
        // value (the v0.4.19 stuck segment: the high
        // cluster is the sane majority and stands); a 1%
        // slope on the high side only confirms the
        // arbitrary upper median and is honestly null
        // (v0.4.21 above tie). No slope at all is null,
        // except the high cluster sloping to the low
        // candidate with no low slope of its own (stale
        // pair against a low-level majority), where the
        // median cluster stands.
        if (equalTightTie) {
            val derivedByIdx = derivedPairs.toMap()
            val sides = tightGroups
                .sortedWith(
                    compareByDescending<List<Int>> { it.size }
                        .thenByDescending { median(it) }
                )
                .take(2)
                .sortedBy { median(it) }
            val low = sides[0]; val high = sides[1]
            // Relevant set and segment endpoints by
            // nearest-cluster assignment (v0.4.28), not
            // exact tight-group membership: a prior/later
            // sample 6-7% off the cluster is still nearer
            // it than the other cluster, so its peak /
            // trough caps the run.
            fun groupIdx(group: List<Int>): List<Int> =
                assignedIdx(
                    median(group),
                    listOf(median(
                        if (group === low) high else low))
                )
            fun slopeSpan(group: List<Int>): Int =
                monotonicSpan(
                    candidates.filter { c ->
                        val da = derivedByIdx[c[1]]
                        val db = derivedByIdx[c[2]]
                        val other = median(
                            if (group === low) high else low)
                        da != null && db != null &&
                            assignedTo(
                                da, median(group),
                                listOf(other)) &&
                            assignedTo(
                                db, median(group),
                                listOf(other)) &&
                            close(c[0], median(group), 15)
                    },
                    groupIdx(group)
                )
            // A segment sloping to the other cluster is
            // slope evidence only as a monotonic run
            // with net directional movement (v0.4.25):
            // a drifting cluster whose stuck segments
            // slope to the low value but net to zero
            // corroborates nothing.
            fun segmentSlopesTo(
                from: List<Int>, to: List<Int>
            ): Boolean = monotonicSpan(
                candidates.filter { c ->
                    val da = derivedByIdx[c[1]]
                    val db = derivedByIdx[c[2]]
                    da != null && db != null &&
                        assignedTo(
                            da, median(from),
                            listOf(median(to))) &&
                        assignedTo(
                            db, median(from),
                            listOf(median(to))) &&
                        close(c[0], median(to), 15)
                },
                groupIdx(from)
            ) >= 1
            val lowSpan = slopeSpan(low)
            val highSpan = slopeSpan(high)
            val highReference =
                if (medianDerived in high) medianDerived
                else median(high)
            return when {
                lowSpan > 0 && highSpan > 0 -> null
                lowSpan >= 2 -> median(low)
                highSpan >= 2 -> median(high)
                lowSpan == 1 &&
                    !segmentSlopesTo(high, low) ->
                    median(low)
                lowSpan == 1 -> highReference
                highSpan == 1 -> null
                segmentSlopesTo(high, low) -> highReference
                else -> null
            }
        }
        // Clean tie (v0.4.22): no majority, so slope
        // evidence decides, not the arbitrary upper
        // median. Self-consistent slope segments (slope
        // and both endpoint derived values agreeing
        // within 15%) for the candidate side moving at
        // least 2% of level and outmoving the opposing
        // side's self-consistent slope pick that side —
        // flat glitch repeats tying a sane cluster that
        // slopes to its own derived value. One stuck/jump
        // segment in an offset cluster is not slope
        // evidence for its slope value. With only weak
        // slope evidence, a below-median candidate cannot
        // flip the median (v0.4.19 stuck-trio tie; stale
        // pair against a low-level majority), unless the
        // candidate side alone slopes self-consistently
        // and the median cluster has no agreeing segment
        // of its own. A candidate at/above the median in
        // a tie is honestly null (v0.4.21 above tie;
        // 20-25% tie whose jump segment slopes to the
        // glitch cluster).
        if (cleanTie) {
            val derivedByIdx = derivedPairs.toMap()
            // Monotonic-run spans (v0.4.25, distinct
            // intervals v0.4.24): oscillation or drift
            // over distinct intervals is never a
            // manufactured 2% span on either side.
            // Relevant sets and segment endpoints by
            // nearest-cluster assignment (v0.4.28), not
            // the 15% cluster: a prior/later 12500
            // against a 15000 target is nearer the target
            // than the opposing 7500 cluster, so its peak
            // / trough caps the run with no flip at the
            // 15% boundary. The opposing centre is the
            // median vote outside the target's 15%
            // cluster — the median vote itself may be
            // the near sample (12500), which must not
            // become its own competing centre.
            val opposingVotes = derived.filter {
                !close(it, target, 15)
            }
            val opposingCentre =
                if (opposingVotes.isEmpty()) medianDerived
                else median(opposingVotes)
            // The median centre competes with the
            // opposing centre only when they are not the
            // same cluster.
            val medianOthers =
                if (close(medianDerived, opposingCentre, 15))
                    listOf(target)
                else listOf(target, opposingCentre)
            val agreeSegments = mutableListOf<IntArray>()
            val opposeSegments = mutableListOf<IntArray>()
            val medianAgreeSegments =
                mutableListOf<IntArray>()
            for (c in candidates) {
                val da = derivedByIdx[c[1]]
                val db = derivedByIdx[c[2]]
                if (da == null || db == null) continue
                if (close(c[0], target, 15) &&
                    assignedTo(
                        da, target, listOf(opposingCentre)) &&
                    assignedTo(
                        db, target, listOf(opposingCentre))
                ) agreeSegments += c
                else if (!close(c[0], target, 15) &&
                    assignedTo(da, c[0],
                        if (close(c[0], opposingCentre, 15))
                            listOf(target)
                        else listOf(target, opposingCentre)) &&
                    assignedTo(db, c[0],
                        if (close(c[0], opposingCentre, 15))
                            listOf(target)
                        else listOf(target, opposingCentre))
                ) opposeSegments += c
                if (close(c[0], target, 15) &&
                    assignedTo(da, medianDerived,
                        medianOthers) &&
                    assignedTo(db, medianDerived,
                        medianOthers)
                ) medianAgreeSegments += c
            }
            val selfAgree = monotonicSpan(
                agreeSegments,
                assignedIdx(target, listOf(opposingCentre))
            )
            val opposeCentre =
                if (opposeSegments.isEmpty()) null
                else median(opposeSegments.map { c -> c[0] })
            val selfOppose = monotonicSpan(
                opposeSegments,
                if (opposeCentre == null) emptyList()
                else assignedIdx(
                    opposeCentre,
                    if (close(
                            opposeCentre, opposingCentre, 15)
                    ) listOf(target)
                    else listOf(target, opposingCentre)
                ) + opposeSegments.flatMap {
                    listOf(it[1], it[2])
                }
            )
            // A median-cluster segment sloping to the
            // candidate blocks the below-median pick
            // only with net directional movement
            // (v0.4.25): drift segments netting to zero
            // are not agreement.
            val medianSegmentAgrees = monotonicSpan(
                medianAgreeSegments,
                assignedIdx(medianDerived, medianOthers)
            ) >= 1
            val sideVotes = derived.filter {
                close(it, target, 15)
            }
            // Both sides sloping self-consistently is
            // evidence for neither (v0.4.23), whatever
            // the span difference.
            if (selfAgree > 0 && selfOppose > 0) return null
            if (selfAgree >= 2 && selfAgree > selfOppose &&
                sideVotes.isNotEmpty()
            ) return median(sideVotes)
            if (picked < medianDerived &&
                !close(picked, medianDerived, 15)
            ) {
                return if (selfAgree >= 1 &&
                    !medianSegmentAgrees &&
                    sideVotes.isNotEmpty()
                ) median(sideVotes) else medianOrNull()
            }
            return null
        }
        // Candidate agrees with the median vote: no
        // override, nothing to guard — and the reference
        // is the median vote itself, not the picked
        // minority witness closest to the slope (v0.4.22:
        // picked 6520 within 15% of a ~7483 majority
        // flipped sane/glitch gains).
        if (close(picked, medianDerived, 15))
            return medianOrNull()
        // Ambiguous band (v0.4.22): an override candidate
        // only 15-25% from the median is small-offset or
        // stuck/jump-segment evidence, not a clear counter
        // reset/jump-up (those offsets are far: 7500 vs
        // 5063/11201). The majority wins.
        if (close(picked, medianDerived, 25))
            return medianOrNull()
        val agreeing = candidates.filter { close(it[0], target, 15) }
        val endpointIdx = agreeing.flatMap { listOf(it[1], it[2]) }
            .toSet()
        val targetIdx = derivedPairs
            .filter { close(it.second, target, 15) }
            .map { it.first }.toSet()
        // Direction (v0.4.19): a candidate below the median
        // backed by 3+ candidate-valued samples is the
        // stuck-counter/glitch-trio shape — it must not beat
        // the derived majority. Below-median override stays
        // possible only for the lone-witness counter jump-up
        // shape (3750 at 50%, then 5750/5825 derived ~11200,
        // slope 7500; v0.4.14), and only when the majority
        // counters physically fit inside the candidate:
        // remaining charge cannot exceed full capacity, so
        // a 4500 mAh majority counter kills a 2500 candidate
        // however the stuck segments slope.
        if (picked < medianDerived && targetIdx.size >= 3)
            return medianOrNull()
        val majorityCounterExceeds = derivedPairs.any {
            (idx, value) ->
            close(value, medianDerived, 15) &&
                (own[idx].chargeMah ?: 0) > picked
        }
        if (majorityCounterExceeds) return medianOrNull()
        // Corroboration (v0.4.19, adjacency v0.4.22): the
        // witness must be independent — not an endpoint,
        // and not part of the same contiguous
        // candidate-valued cluster as a candidate segment
        // (a duplicate glitch-trio sample corroborates
        // nothing; the lone pre-reset sample does) — and
        // it must sit next to the majority cluster in
        // derived order with a continuous level, within
        // 1%. A counter reset/jump-up happens between
        // neighbouring samples (80 -> 79, 50 -> 51); a
        // stale witness far from the cluster (1250 at 50%
        // against a 20-21% majority sloping to 2500) is
        // not evidence about this cluster at all.
        fun sameCandidateRun(a: Int, b: Int): Boolean {
            if (a !in targetIdx || b !in targetIdx) return false
            return (min(a, b)..max(a, b)).all { it in targetIdx }
        }
        val majorityIdx = derivedPairs
            .filter { close(it.second, medianDerived, 15) }
            .map { it.first }.toSet()
        val majorityPositions = derivedPairs.indices.filter {
            derivedPairs[it].first in majorityIdx
        }
        val corroborated = derivedPairs.withIndex()
            .any { (pos, pair) ->
                val (idx, value) = pair
                idx !in endpointIdx &&
                    close(value, target, 15) &&
                    endpointIdx.none {
                        sameCandidateRun(idx, it)
                    } &&
                    majorityPositions.any { mp ->
                        kotlin.math.abs(mp - pos) == 1 &&
                            kotlin.math.abs(
                                own[idx].level -
                                    own[derivedPairs[mp].first]
                                        .level
                            ) <= 1
                    }
            }
        // Progression witness (v0.4.22): level-adjacent
        // to the majority cluster in the direction of
        // travel (80 -> 79 discharge, 50 -> 51 charging),
        // the counter reset/jump-up shape. Only then do
        // flat duplicates of the offset majority count
        // once toward the 2%-slope threshold below —
        // distinct evidence is what that threshold
        // measures.
        val step = if (charging) 1 else -1
        val progressionWitness = derivedPairs.withIndex()
            .any { (pos, pair) ->
                val (idx, value) = pair
                idx !in endpointIdx &&
                    close(value, target, 15) &&
                    endpointIdx.none {
                        sameCandidateRun(idx, it)
                    } &&
                    majorityPositions.any { mp ->
                        kotlin.math.abs(mp - pos) == 1 &&
                            own[idx].level ==
                                own[derivedPairs[mp].first]
                                    .level +
                                (if (pos < mp) -step else step)
                    }
            }
        // Discontinuity witness (v0.4.23): the witness
        // sits next to the offset cluster in sample order
        // and the segment between them is a counter
        // discontinuity — counter movement far beyond the
        // level movement at the candidate capacity, in
        // the direction of travel, at any level gap. A
        // same-level witness (5925 at 79% -> 4000 at 79%)
        // and a gap-2 witness (6075 at 81% -> 4000 at
        // 79%) are the same reset as the level-adjacent
        // one, and a duplicated last sample must not
        // break it (1.48%/3.48% instead of 1.0%/3.0%).
        // The distinguishing guard against the v0.4.20
        // single-witness stuck shape is the offset size:
        // the discontinuity excess over the level-expected
        // movement, as % of the candidate capacity, is
        // the offset cluster's implied-level error. A
        // reset/jump-up offset sits within 28 points of
        // the stated level (4000 mAh at 79% against a
        // 7500 candidate implies 53%, 26 points off);
        // the stuck candidate's majority counters sit
        // 30 points off (4500 mAh at 60% against a 5000
        // candidate implies 90%), and a stale witness
        // segment moves the counter the wrong way or far
        // beyond that. Only a discontinuity witness
        // inside the offset bound corroborates at a
        // level gap and earns the duplicate discount.
        val discontinuityWitness = derivedPairs.withIndex()
            .any { (pos, pair) ->
                val (idx, value) = pair
                idx !in endpointIdx &&
                    close(value, target, 15) &&
                    endpointIdx.none {
                        sameCandidateRun(idx, it)
                    } &&
                    majorityPositions.any { mp ->
                        if (kotlin.math.abs(mp - pos) != 1)
                            return@any false
                        val majIdx = derivedPairs[mp].first
                        val a = own[min(idx, majIdx)]
                        val b = own[max(idx, majIdx)]
                        if (a.chargeMah == null ||
                            b.chargeMah == null
                        ) return@any false
                        val levelDelta = if (charging)
                            b.level - a.level
                        else a.level - b.level
                        val delta = if (charging)
                            b.chargeMah - a.chargeMah
                        else a.chargeMah - b.chargeMah
                        val excess = delta -
                            levelDelta * picked / 100f
                        levelDelta >= 0 && delta > 0 &&
                            delta * 100f / picked >
                                levelDelta + 3f &&
                            excess * 100f / picked <= 28f
                    }
            }
        if (!corroborated && !discontinuityWitness)
            return medianOrNull()
        val majorityCount = medianClusterCount
        // Spread sane votes (v0.4.21): the 2% requirement
        // counts every derived vote disagreeing with the
        // candidate, not just the tight median cluster —
        // spread votes around a tight cluster of 2 are
        // still five sane votes against the candidate.
        // And when spread non-candidate votes at least
        // match the tight cluster, the candidate has no
        // consistent offset majority to override with.
        val nonCandidateCount = derived.count {
            !close(it, target, 15)
        }
        if (nonCandidateCount >= 3 &&
            nonCandidateCount - majorityCount >= majorityCount
        ) return medianOrNull()
        // Distinct non-candidate evidence (v0.4.22, witness
        // shapes v0.4.23): with a progression or
        // discontinuity witness, flat duplicates of the
        // offset majority count once toward the 2%-slope
        // threshold, so any number of duplicates of the
        // reset/jump-up last sample keeps the distinct
        // majority at 2. Without one, persistence counts
        // in full (v0.4.20 single witness).
        val effectiveNonCandidateCount =
            if (progressionWitness ||
                discontinuityWitness
            ) derivedPairs
                .filter { !close(it.second, target, 15) }
                .map {
                    own[it.first].level to
                        own[it.first].chargeMah
                }
                .distinct().size
            else nonCandidateCount
        if (majorityCount >= 2 || nonCandidateCount >= 3) {
            // Majority-own-slope consistency (v0.4.19): the
            // median cluster's aggregate slope over ALL its
            // level moves must be the candidate, not one
            // stuck/jump segment while other majority
            // segments slope elsewhere. Applies to a tie
            // cluster too, not only a strict majority. The
            // 2% requirement is keyed on the majority size
            // (v0.4.20), not on candidate backing: a majority
            // of 3+ must slope to the candidate over at
            // least 2% of level movement — a single stuck/
            // jump segment cannot outvote it just because
            // only a glitch pair or one witness corroborates
            // the candidate. A majority of 2 (counter reset
            // / jump-up) may still override on 1%. The count
            // is non-candidate votes (v0.4.21 spread sane
            // votes included), distinct-only with a
            // progression witness (v0.4.22). The aggregate
            // is distinct-interval based (v0.4.24): one
            // interval's delta however often it repeats,
            // so repeats cannot weight the aggregate. The
            // agreeing span is a contiguous monotonic run
            // capped by the majority's net directional
            // movement (v0.4.25): oscillating over one
            // stuck interval, drifting over distinct
            // intervals (60% -> 61% -> 59% -> 60%), a
            // recovery run after a drop, and a monotonic
            // up-2 run then fully undone all net to zero
            // or one interval and cannot meet the 2%
            // requirement.
            val derivedByIdx = derivedPairs.toMap()
            val intervalDeltas =
                mutableMapOf<Int, MutableList<Float>>()
            val agreeingSegments =
                mutableListOf<IntArray>()
            for (i in 0 until own.size - 1) {
                val da = derivedByIdx[i]
                val db = derivedByIdx[i + 1]
                if (da == null || db == null) continue
                // Aggregate consistency stays on the exact
                // 15% majority cluster; the agreeing span's
                // endpoints and relevant set use nearest
                // assignment (v0.4.28) so a majority peak
                // derived 8790 against a 7500 majority
                // still caps a recovery run, with no flip
                // at the 15% boundary.
                val exactMajority =
                    close(da, medianDerived, 15) &&
                        close(db, medianDerived, 15)
                val assignedMajority =
                    assignedTo(
                        da, medianDerived, listOf(target)) &&
                        assignedTo(
                            db, medianDerived, listOf(target))
                if (!exactMajority && !assignedMajority)
                    continue
                val a = own[i]; val b = own[i + 1]
                if (a.chargeMah == null || b.chargeMah == null)
                    continue
                val levelDelta = if (charging) b.level - a.level
                    else a.level - b.level
                if (levelDelta < 1) continue
                val delta = if (charging)
                    b.chargeMah - a.chargeMah
                else a.chargeMah - b.chargeMah
                if (exactMajority) {
                    val intervals =
                        (min(a.level, b.level) until
                            max(a.level, b.level)).toSet()
                    for (interval in intervals)
                        intervalDeltas.getOrPut(interval) {
                            mutableListOf()
                        } += delta.toFloat() / levelDelta
                }
                if (assignedMajority && delta > 0 && close(
                        delta * 100 / levelDelta, target, 15)
                ) agreeingSegments += intArrayOf(
                    delta * 100 / levelDelta, i, i + 1,
                    levelDelta
                )
            }
            val agreeingLevel = monotonicSpan(
                agreeingSegments,
                assignedIdx(medianDerived, listOf(target))
            )
            val aggregate = if (intervalDeltas.isNotEmpty())
                intervalDeltas.values.map { deltas ->
                    deltas.sorted()[deltas.size / 2]
                }.average().toFloat() * 100f else 0f
            if (agreeingLevel == 0 ||
                aggregate !in 500f..20000f ||
                !close(aggregate.roundToInt(), target, 15) ||
                (effectiveNonCandidateCount >= 3 &&
                    agreeingLevel < 2)
            ) return medianOrNull()
        }
        // Level fit: segment counter-implied % against the
        // level movement, allowing +-1% level coarseness.
        // Wrong-direction and both-references-glitch segments
        // are offset breaks, evidence for neither side.
        // Excess counts once per distinct interval range
        // (v0.4.24, per-range median): re-traversing the
        // same interval by oscillation cannot manufacture
        // level-fit evidence for either reference.
        fun levelExcess(reference: Int): Float {
            val excessByRange =
                mutableMapOf<Pair<Int, Int>, MutableList<Float>>()
            for (i in 0 until own.size - 1) {
                val a = own[i]; val b = own[i + 1]
                if (a.chargeMah == null || b.chargeMah == null)
                    continue
                val levelDelta = if (charging) b.level - a.level
                    else a.level - b.level
                val delta = if (charging) b.chargeMah - a.chargeMah
                    else a.chargeMah - b.chargeMah
                if (delta < 0) continue
                val implied = delta * 100f / reference
                val other = delta * 100f /
                    (if (reference == picked) medianDerived
                    else picked)
                val expected = max(levelDelta, 0).toFloat()
                if (implied > expected + 3f &&
                    other > expected + 3f
                ) continue
                val range = min(a.level, b.level) to
                    max(a.level, b.level)
                excessByRange.getOrPut(range) {
                    mutableListOf()
                } += max(
                    0f,
                    kotlin.math.abs(implied - expected) - 1f
                )
            }
            return excessByRange.values.sumOf { excesses ->
                excesses.sorted()[excesses.size / 2].toDouble()
            }.toFloat()
        }
        return if (levelExcess(picked) <=
            levelExcess(medianDerived) + 0.5f
        ) picked else medianOrNull()
    }

    /** Guarded fractional % drop from a counter drop, or null = fall back. */
    fun guardedCounterDropPct(
        counterDropMah: Int, levelDrop: Int, capacityMah: Int
    ): Float? {
        if (capacityMah !in 500..20000) return null
        if (counterDropMah !in 0..capacityMah) return null
        if (isCounterGlitch(counterDropMah.toFloat(), levelDrop, capacityMah))
            return null
        return counterDropMah * 100f / capacityMah
    }

    private fun counterDropPct(
        a: Sample, b: Sample, capacityMah: Int, levelDrop: Int
    ): Float? {
        val am = a.chargeMah ?: return null
        val bm = b.chargeMah ?: return null
        return guardedCounterDropPct(am - bm, levelDrop, capacityMah)
    }

    /**
     * Level reconciliation scale (v0.4.40, user screenshot
     * 2027-01-01: unplugged at 100%, phone at 94%, Used read
     * 8.4% (585 mAh) — 2.4 points extra). Two witnesses
     * disagreed and the counter won unchecked: the percent
     * divisor was the health-estimated capacity (~6975, not
     * design 7500; 585/7500 is already 7.8%), and the raw
     * counter drop itself exceeded the displayed level drop
     * (raw SOC falls faster than the smoothed display level
     * near 100%, and a period-start counter recorded high
     * inflates every later delta). The per-segment glitch
     * guard allows +3% slack per segment, so cumulative
     * divergence was never checked against the net level
     * movement the user actually sees.
     *
     * When the counter-implied total diverges from the net
     * level movement by more than max(1.0, 15% of net) and
     * the net movement is at least 2 points, scale percent
     * AND mAh by net/counterTotal: the total matches the
     * level drop, screen on/off keep their counter-derived
     * share, and %/mAh stay paired on the same capacity
     * basis. Small movements keep fractional counter
     * precision (flat level + 75 mAh still reads 1.0%),
     * because integer level rounding dominates there.
     * Returns 1f = no reconciliation.
     */
    fun levelReconcileScale(
        counterTotalPct: Float, netLevelDelta: Int
    ): Float {
        if (!counterTotalPct.isFinite() || counterTotalPct <= 0f)
            return 1f
        if (netLevelDelta < 2) return 1f
        val net = netLevelDelta.toFloat()
        val tolerance = max(1.0f, net * 0.15f)
        if (kotlin.math.abs(counterTotalPct - net) <= tolerance)
            return 1f
        return net / counterTotalPct
    }

    fun drainStats(samples: List<Sample>, capacityMah: Int = 0): DrainStats {
        var activeDrop = 0f; var activeHours = 0f
        var idleDrop = 0f; var idleHours = 0f
        var screenOnMs = 0L; var totalDrop = 0; var totalDropPct = 0f
        val sorted = samples.sortedBy { it.t }
        for (i in 0 until sorted.size - 1) {
            val a = sorted[i]; val b = sorted[i + 1]
            val dt = b.t - a.t
            // v0.4.36: only observed segments (<=30m) feed a
            // %/h rate. The 2026-12-30 phone test had a 2h20m
            // sample gap; splitting that gap by guess produced
            // a firm-looking Screen off 10.3%/h with no samples
            // behind it. Long gaps are "not observed" (see
            // periodStats unknown bucket), never a rate.
            if (dt <= 0 || dt > OBSERVED_SEGMENT_MAX_MS) continue
            if (a.periodSide || b.periodSide) continue
            val levelDrop = a.level - b.level
            if (levelDrop < 0) continue
            // Charge-counter deltas give fractional % long before the
            // coarse level % moves — without them drain stayed
            // "learning…" for hours (v0.3.3 phone bug).
            val counterDropPct = counterDropPct(a, b, capacityMah, levelDrop)
            val drop = counterDropPct ?: levelDrop.toFloat()
            totalDrop += levelDrop; totalDropPct += drop
            // Observed segment: attributed to the screen state
            // at its start, same rule as periodStats.
            if (a.screenOn) {
                activeDrop += drop
                activeHours += dt / 3600000f
                screenOnMs += dt
            } else {
                idleDrop += drop
                idleHours += dt / 3600000f
            }
        }
        // v0.4.40: Active/Idle %/h reconcile to the counted
        // level drop on the same basis as periodStats Used,
        // so the drain line can never disagree with the
        // screen-split lines (screenshot: Active 6.1%/h and
        // Idle 5.9%/h beside a 6% level drop in 1h23m).
        val reconcile = levelReconcileScale(totalDropPct, totalDrop)
        if (reconcile != 1f) {
            activeDrop *= reconcile
            idleDrop *= reconcile
        }
        fun rate(drop: Float, hours: Float): Float? = when {
            hours >= 0.05f -> drop / hours
            drop > 0.2f && hours >= 0.02f -> drop / hours
            else -> null
        }
        val active = rate(activeDrop, activeHours)
        val idle = rate(idleDrop, idleHours)
        // Est. total SOT from the ACTIVE drop only (v0.4.12): mixing
        // idle drop into the denominator halved the estimate on a
        // day with long screen-off time.
        val estSot = if (activeDrop >= 1f && screenOnMs > 0)
            (screenOnMs * 100.0 / activeDrop).toLong() else null
        return DrainStats(active, idle, screenOnMs, totalDrop, estSot)
    }

    /** Notification must never sit older than this (v0.4.30). */
    const val NOTIF_MAX_STALE_MS = 15 * 60 * 1000L

    /**
     * Watchdog / one-off job cadence (v0.4.38). The chain used
     * to run at exactly the 15-minute stale bound, so a single
     * Doze/ColorOS deferral (2026-12-31 screenshot: 40 minutes
     * old) broke the bound by the whole deferral. 10 minutes
     * leaves one deferral of slack inside the same bound.
     */
    const val WATCHDOG_INTERVAL_MS = 10 * 60 * 1000L

    /** Exact-alarm banner nag limit: dismiss = remind tomorrow. */
    const val EXACT_ALARM_SNOOZE_MS = 24 * 60 * 60 * 1000L

    /** A watchdog fire this late counts as deferred (v0.4.38). */
    const val WATCHDOG_DEFERRED_MS = 2 * 60 * 1000L

    /** Longest sample gap still treated as observed (v0.4.36).
     *  Sampling runs every 5m in the service plus battery
     *  events, so >30m means the engine was not running. */
    const val OBSERVED_SEGMENT_MAX_MS = 30 * 60 * 1000L

    /**
     * Screen-off refresh gate (v0.4.30). "Don't update when
     * screen is off" used to skip every refresh while dark, so
     * the lockscreen showed an 80-minute-old notification
     * (2026-12-28 screenshot, 2:50 PM data at 4:10 PM). The
     * setting still saves battery for same-level ticks, but a
     * plug flip, a level change, or 15 minutes of age always
     * refreshes — lockscreen data is never silently stale.
     */
    fun shouldRefreshNotification(
        screenOn: Boolean, noUpdateScreenOff: Boolean,
        plugFlip: Boolean, levelChanged: Boolean, ageMs: Long
    ): Boolean {
        if (screenOn || !noUpdateScreenOff) return true
        if (plugFlip || levelChanged) return true
        return ageMs >= NOTIF_MAX_STALE_MS
    }

    /** Why a notification refresh posted or was skipped. */
    enum class RefreshDecision {
        POST, SKIP_SCREEN_OFF_GATE, SKIP_THROTTLE, SKIP_MIN_INTERVAL
    }

    /**
     * One refresh decision with its reason (v0.4.38), so every
     * skip lands in the diagnostics log with its cause instead
     * of a silently stale notification. Same rules as before,
     * plus [bypassGate]: wake (screen on / unlock) and service
     * (re)start always post, even when the snapshot still reads
     * screen-off in the SCREEN_ON race or the restart happens
     * dark at the same level — the old code let the gate skip
     * those forced refreshes and left the basic/old copy up.
     * The plain ticker force still respects the gate (battery
     * saving), bounded by the 15-minute age rule.
     */
    fun refreshDecision(
        screenOn: Boolean, noUpdateScreenOff: Boolean,
        plugFlip: Boolean, levelChanged: Boolean, ageMs: Long,
        force: Boolean, bypassGate: Boolean,
        significant: Boolean, refreshMs: Long
    ): RefreshDecision {
        if (!bypassGate && !shouldRefreshNotification(
                screenOn, noUpdateScreenOff, plugFlip,
                levelChanged, ageMs
            )
        ) return RefreshDecision.SKIP_SCREEN_OFF_GATE
        if (!force && !significant && ageMs < refreshMs)
            return RefreshDecision.SKIP_THROTTLE
        if (!force && ageMs < minOf(10000L, refreshMs) && !plugFlip)
            return RefreshDecision.SKIP_MIN_INTERVAL
        return RefreshDecision.POST
    }

    /**
     * Exact-alarm banner (v0.4.38): shown on Home on every open
     * while the permission is missing and monitoring is on,
     * because without it Doze/ColorOS can defer updates for
     * far longer than the stale bound and the guidance used to
     * hide inside Diagnostics. Dismiss snoozes it for a day
     * (nag limit); the Settings/Permissions rows and the
     * Diagnostics button stay visible regardless. Null =
     * Android below 12, exact alarms need no grant.
     */
    fun exactAlarmBannerVisible(
        exactGranted: Boolean?, monitoring: Boolean,
        snoozedUntilMs: Long, nowMs: Long
    ): Boolean =
        exactGranted == false && monitoring && nowMs >= snoozedUntilMs

    /**
     * App standby bucket label (v0.4.38). UsageStatsManager
     * bucket values: 5 exempted, 10 active, 20 working set,
     * 30 frequent, 40 rare, 45 restricted. Rare/restricted is
     * where alarms and jobs get deferred for hours, so the
     * bucket belongs in Background health and the log.
     */
    fun standbyBucketLabel(bucket: Int): String = when {
        bucket <= 0 -> "Unknown"
        bucket <= 5 -> "Exempted"
        bucket <= 10 -> "Active"
        bucket <= 20 -> "Working set"
        bucket <= 30 -> "Frequent"
        bucket <= 40 -> "Rare (updates can be delayed)"
        else -> "Restricted (updates can be delayed)"
    }

    fun standbyBucketRisky(bucket: Int): Boolean = bucket >= 40

    /** Watchdog lateness vs its stored elapsed trigger. */
    fun watchdogLatenessMs(
        expectedElapsedMs: Long, actualElapsedMs: Long
    ): Long =
        if (expectedElapsedMs <= 0L) 0L
        else maxOf(0L, actualElapsedMs - expectedElapsedMs)

    /**
     * Stale recovery (v0.4.38): any lane entry (app open,
     * resume, watchdog, job) posts directly when the copy is
     * at/past the stale bound or was never posted, instead of
     * trusting a possibly-blocked service restart to do it.
     */
    fun staleRecoveryDue(lastNotifMs: Long, nowMs: Long): Boolean =
        lastNotifMs <= 0L || nowMs - lastNotifMs >= NOTIF_MAX_STALE_MS

    /**
     * Watchdog schedule decision (v0.4.35). The one-shot alarm
     * chain stores its next wall-clock trigger; schedule() must
     * be idempotent so every ensureService/onCreate does NOT
     * push the trigger another 15 minutes out (that reset, on
     * top of an inexact repeating alarm Doze/ColorOS can defer
     * for hours, left the lockscreen copy 3 hours old).
     * Schedule only when nothing is pending (0), the pending
     * trigger is already due, or it is absurdly far ahead
     * (clock moved backwards / stale value) — a sane future
     * trigger is left exactly as it is.
     */
    fun watchdogShouldSchedule(
        nextTriggerMs: Long, nowMs: Long,
        intervalMs: Long = WATCHDOG_INTERVAL_MS
    ): Boolean {
        if (nextTriggerMs <= nowMs) return true
        return nextTriggerMs > nowMs + intervalMs + 60_000L
    }

    /** Human age of a background event: "just now", "4m ago",
     *  "3h 12m ago", "2d 3h ago". Future stamps (clock change)
     *  read "just now", never a negative age. */
    fun ageText(eventMs: Long, nowMs: Long): String {
        val ageMs = nowMs - eventMs
        if (eventMs <= 0L) return "never"
        if (ageMs < 60_000L) return "just now"
        return formatDuration(ageMs) + " ago"
    }

    /**
     * Background health rows (v0.4.35), one source for the
     * Diagnostics card and the copied diagnostics text, so a
     * stale notification shows its reason (service dead,
     * watchdog/job not firing, battery optimization not
     * exempt) instead of silently looking fresh.
     */
    fun backgroundHealthRows(
        serviceOn: Boolean,
        lastNotifMs: Long, lastWatchdogMs: Long,
        lastJobMs: Long, lastServiceMs: Long,
        batteryExempt: Boolean, nowMs: Long,
        formatTime: (Long) -> String,
        lastSampleMs: Long = 0L,
        exactAlarmGranted: Boolean? = null,
        nextWatchdogMs: Long = 0L,
        gapHistory: String = "",
        standbyBucket: Int = 0,
        notificationsEnabled: Boolean? = null
    ): List<Pair<String, String>> {
        fun event(ms: Long): String =
            if (ms <= 0L) "Never"
            else "${formatTime(ms)} (${ageText(ms, nowMs)})"
        val rows = mutableListOf(
            "Service" to if (serviceOn) "On" else "Off",
            "Last notification update" to event(lastNotifMs),
            "Last sample" to event(lastSampleMs),
            "Last watchdog" to event(lastWatchdogMs),
            "Last background job" to event(lastJobMs),
            "Service heartbeat" to event(lastServiceMs),
            "Exact alarm" to when (exactAlarmGranted) {
                true -> "Allowed"
                false -> "Not allowed (updates can be delayed)"
                null -> "Not needed on this Android version"
            },
            "Next watchdog" to
                if (nextWatchdogMs <= 0L) "Not scheduled"
                else formatTime(nextWatchdogMs),
            "Battery optimization" to
                if (batteryExempt) "Exempt" else "Not exempt",
            // v0.4.38: the two silent-stale causes that were
            // invisible here — rare/restricted standby bucket
            // (alarms/jobs deferred) and notifications turned
            // off in system settings (notify() no-ops).
            "App standby bucket" to standbyBucketLabel(standbyBucket),
            "Notifications" to when (notificationsEnabled) {
                true -> "Allowed"
                false -> "Not allowed (notification cannot show)"
                null -> "Unknown"
            }
        )
        if (gapHistory.isNotEmpty())
            rows.add("Recent sample gaps" to gapHistory)
        return rows
    }

    /** Gap history text from stored "startMs,gapMs;..." entries. */
    fun gapHistoryText(
        raw: String, formatTime: (Long) -> String
    ): String {
        val parts = raw.split(";").mapNotNull { entry ->
            val f = entry.split(",")
            if (f.size != 2) null else {
                val start = f[0].toLongOrNull() ?: return@mapNotNull null
                val gap = f[1].toLongOrNull() ?: return@mapNotNull null
                if (start <= 0 || gap <= 0) null
                else "${formatTime(start)} (${formatDuration(gap)})"
            }
        }
        return parts.takeLast(5).reversed().joinToString(", ")
    }

    /**
     * Period-split drain fallback %/h (v0.4.30): when segment
     * drain has too little observed time, the period screen
     * split itself (30m, 2.9% in the screenshot) gives an
     * honest estimated rate instead of "Measuring" forever.
     * Needs 5m+ on that side and a real percent.
     */
    fun periodDrainFallback(period: PeriodStats, screenOn: Boolean): Float? {
        // Mostly-unobserved period: no fallback rate (v0.4.36).
        if (period.unknownMs > period.screenOnMs + period.screenOffMs)
            return null
        val ms = if (screenOn) period.screenOnMs else period.screenOffMs
        val pct = if (screenOn) period.screenOnPercent
            else period.screenOffPercent
        if (pct == null || pct <= 0f || ms < 5 * 60 * 1000L) return null
        val rate = pct * 3600000f / ms
        return rate.takeIf { it.isFinite() && it in 0.01f..100f }
    }

    /**
     * Instant drain estimate %/h from live current and capacity.
     * Used (labelled "est.") when history is too short for drainStats.
     */
    fun instantDrainPerHour(currentMa: Int?, capacityMah: Int): Float? {
        if (currentMa == null || currentMa == 0) return null
        if (capacityMah !in 500..20000) return null
        val rate = kotlin.math.abs(currentMa) * 100f / capacityMah
        return rate.takeIf { it.isFinite() && it in 0.01f..100f }
    }

    /**
     * Idle (screen-off) drain estimate %/h from the last 24h of history,
     * for when the current period has no screen-off data yet (v0.3.5:
     * notification sat on "Idle drain: Measuring" all screen-on period).
     * Only discharging screen-off segments count; segments up to 1h are
     * accepted (overnight sampling is sparse). Needs at least 15 minutes
     * of observed screen-off time, or a clear counter/level drop over at
     * least 3 minutes — otherwise null and the UI says Measuring.
     * Callers must label the result as an estimate.
     */
    // ---- v0.3.5 battery / general settings ----

    /**
     * New-session mode: 0 = save after every charge, 1 = only when the
     * charge reached full (99%+), 2 = never save sessions. Plug blips
     * (under a minute, no gain) never save in any mode.
     */
    fun shouldSaveSession(
        mode: Int, endLevel: Int, durationMs: Long, gained: Int
    ): Boolean {
        if (durationMs < 60000 && gained <= 0) return false
        return when (mode) {
            1 -> endLevel >= 99
            2 -> false
            else -> true
        }
    }

    /** Dual-cell phones report one cell; readings double when enabled. */
    fun adjustCurrentMa(ma: Int, dualCell: Boolean): Int =
        if (dualCell) ma * 2 else ma

    fun adjustCapacityMah(mah: Int, dualCell: Boolean): Int =
        if (dualCell) mah * 2 else mah

    /**
     * Cells-in-series phones report combined voltage (~7.8V); halve only
     * implausible >7V readings so a normal 3.9V reading is never touched.
     */
    fun adjustVoltageMv(mv: Int, cellsInSeries: Boolean): Int =
        if (cellsInSeries && mv > 7000) mv / 2 else mv

    /** "Not set", "10 days", "3 months", "1 year 1 month" style age. */
    fun batteryAgeLabel(replacedOnMs: Long, nowMs: Long): String {
        if (replacedOnMs <= 0 || replacedOnMs > nowMs) return "Not set"
        val days = (nowMs - replacedOnMs) / 86400000L
        return when {
            days < 1 -> "Today"
            days < 30 -> "$days day${if (days == 1L) "" else "s"}"
            days < 365 -> {
                val m = days / 30
                "$m month${if (m == 1L) "" else "s"}"
            }
            else -> {
                val y = days / 365
                val m = (days % 365) / 30
                "$y year${if (y == 1L) "" else "s"}" +
                    if (m > 0) " $m month${if (m == 1L) "" else "s"}" else ""
            }
        }
    }

    /**
     * Share of the last 24h the app was observing, from history sample
     * spacing. Gaps count at most 30 minutes (app may have been killed),
     * so this is a floor estimate, labelled as such in the UI.
     */
    fun runningPercent24h(samples: List<Sample>, nowMs: Long): Float {
        val windowStart = nowMs - 24 * 3600 * 1000L
        val sorted = samples.filter { it.t in windowStart..nowMs }
            .sortedBy { it.t }
        var observed = 0L
        for (i in 0 until sorted.size - 1) {
            val dt = sorted[i + 1].t - sorted[i].t
            if (dt > 0) observed += min(dt, 30 * 60 * 1000L)
        }
        // Tail: last sample to now also counts, capped the same way.
        sorted.lastOrNull()?.let {
            val dt = nowMs - it.t
            if (dt > 0) observed += min(dt, 30 * 60 * 1000L)
        }
        return (observed * 100f / (24 * 3600 * 1000L)).coerceIn(0f, 100f)
    }

    fun idleDrainEstimate24h(
        samples: List<Sample>, nowMs: Long, capacityMah: Int = 0
    ): Float? {
        val windowStart = nowMs - 24 * 3600 * 1000L
        val sorted = samples.filter { it.t in windowStart..nowMs }
            .sortedBy { it.t }
        var drop = 0f; var hours = 0f
        for (i in 0 until sorted.size - 1) {
            val a = sorted[i]; val b = sorted[i + 1]
            val dt = b.t - a.t
            if (dt <= 0 || dt > OBSERVED_SEGMENT_MAX_MS) continue
            // Both ends screen-off: a segment ending screen-on turned on
            // somewhere inside it, counting it all as idle dilutes the rate.
            if (a.charging || b.charging || a.screenOn || b.screenOn) continue
            val levelDrop = a.level - b.level
            if (levelDrop < 0) continue
            val counterDropPct = counterDropPct(a, b, capacityMah, levelDrop)
            drop += counterDropPct ?: levelDrop.toFloat()
            hours += dt / 3600000f
        }
        val rate = when {
            hours >= 0.25f -> drop / hours
            drop > 0.2f && hours >= 0.05f -> drop / hours
            else -> return null
        }
        return rate.takeIf { it.isFinite() && it in 0f..100f }
    }

    /** Estimated total screen-on time per full charge from an active rate. */
    fun estimatedSotMs(activePerHour: Float?): Long? =
        if (activePerHour != null && activePerHour > 0.1f)
            (100f / activePerHour * 3600000f).toLong() else null

    /** Recent rate in %/h (positive = charging) from the last [windowMs] of samples. */
    fun recentRatePerHour(samples: List<Sample>, now: Long, windowMs: Long = 3600000L): Float? {
        val recent = samples.filter { it.t >= now - windowMs }.sortedBy { it.t }
        if (recent.size < 2) return null
        val first = recent.first(); val last = recent.last()
        val hours = (last.t - first.t) / 3600000f
        if (hours < 0.05f) return null
        return (last.level - first.level) / hours
    }

    /** Minutes to reach [target] at [ratePerHour]; null when not moving toward it. */
    fun minutesToTarget(level: Int, target: Int, ratePerHour: Float?): Long? {
        if (ratePerHour == null || ratePerHour == 0f) return null
        val diff = target - level
        if (diff == 0) return 0
        if ((diff > 0) != (ratePerHour > 0)) return null
        return (diff / ratePerHour * 60f).toLong().coerceAtLeast(0)
    }

    /**
     * Charge score 0-100 for a finished session.
     * 50 points for ending near full (80-100% is ideal), up to 30 for keeping
     * peak temperature low (full marks at <=35C, zero at >=48C), up to 20 for
     * a gentle-to-moderate speed (full marks <=25%/h, zero at >=80%/h).
     */
    fun chargeScore(s: Session): Int {
        val endPart = when {
            s.endLevel in 80..100 -> 50f
            s.endLevel > 100 -> 50f
            else -> 50f * s.endLevel / 80f
        }
        val tempPart = 30f * (1f - ((s.peakTempC - 35f) / 13f).coerceIn(0f, 1f))
        val speedPart = 20f * (1f - ((s.speedPerHour - 25f) / 55f).coerceIn(0f, 1f))
        return (endPart + tempPart + speedPart).roundToInt().coerceIn(0, 100)
    }

    fun chargingSpeedLabel(watts: Float): String = when {
        watts <= 0f -> "—"
        watts < 7.5f -> "Slow"
        watts < 18f -> "Normal"
        watts < 33f -> "Fast"
        else -> "Very fast"
    }

    /**
     * Sane estimated-capacity range: 500..20000 mAh absolute, and when the
     * design capacity is known also 30%..130% of it. Sessions outside are
     * measurement garbage (bad counter, coarse %) and must not skew health.
     */
    fun isSaneCapacity(capMah: Float, designMah: Int): Boolean {
        if (!capMah.isFinite() || capMah !in 500f..20000f) return false
        if (designMah > 0 && capMah !in designMah * 0.3f..designMah * 1.3f) return false
        return true
    }

    /**
     * Sessions trusted for health: 20%+ gained, measured mAh, sane implied
     * capacity. Implied capacity under 60% of design is suspect (usually
     * integrated current undercounting, e.g. one session implying 42%
     * health on a healthy battery) and is excluded until at least 3 such
     * sessions agree — then it is probably real degradation.
     */
    fun healthSessions(sessions: List<Session>, designMah: Int = 0): List<Session> {
        val sane = sessions.filter {
            it.gained >= 20 && it.chargeMah > 0f &&
                isSaneCapacity(it.chargeMah * 100f / it.gained, designMah)
        }
        if (designMah <= 0) return sane
        val low = sane.filter { it.chargeMah * 100f / it.gained < designMah * 0.6f }
        return if (low.size >= 3) sane else sane - low.toSet()
    }

    /**
     * Health estimate from all sources (charging sessions, discharge
     * runs, full-charge counter). Returns (estimated mAh, source count).
     * A single source never sets health (v0.4.9): estimated is null
     * until at least 2 sources agree through the suspect/bounds filter.
     */
    fun estimatedCapacity(
        sessions: List<Session>, designMah: Int = 0,
        samples: List<Sample> = emptyList()
    ): Pair<Float?, Int> {
        val est = healthEstimate(sessions, designMah, samples)
        return est.estimatedMah to est.sourceCount
    }

    /**
     * Best mAh for a finished charging session (v0.3.4). Integrated current
     * undercounts badly when the app was killed/sparse (health stuck on
     * Learning), so prefer charge-counter evidence: the direct plug->unplug
     * counter delta, and history-sample counter deltas inside the session
     * window scaled by the level coverage of those samples. Candidates whose
     * implied capacity is absurd (outside 30-130% of design) are rejected.
     * Priority (v0.4.12): direct plug->unplug counter delta (full
     * coverage) first, then scaled partial coverage, then raw partial
     * delta. Never "closest to design": that heuristic pushes every
     * degraded battery's health toward 100%. Falls back to the
     * integrated estimate only when no counter evidence exists.
     */
    fun sessionChargeMah(
        startMs: Long, endMs: Long, gainedPercent: Int, designMah: Int,
        directCounterDeltaMah: Float, integratedMah: Float,
        samples: List<Sample>
    ): Float {
        var directCandidate: Float? = null
        var scaledCandidate: Float? = null
        var rawCandidate: Float? = null
        // Shared glitch guard (v0.4.11): a counter reset between plug
        // and unplug must not become the session charge.
        if (directCounterDeltaMah > 0f &&
            (designMah !in 500..20000 ||
                !isCounterGlitch(
                    directCounterDeltaMah, gainedPercent, designMah))
        ) directCandidate = directCounterDeltaMah
        val win = samples.filter {
            it.chargeMah != null && it.t in (startMs - 30 * 60 * 1000L)..(endMs + 30 * 60 * 1000L)
        }.sortedBy { it.t }
        if (win.size >= 2) {
            val first = win.first(); val last = win.last()
            val levelDelta = last.level - first.level
            var posDelta = 0
            var posLevelDelta = 0
            for (i in 0 until win.size - 1) {
                val d = win[i + 1].chargeMah!! - win[i].chargeMah!!
                val segLevel = win[i + 1].level - win[i].level
                // Drop glitch segments (shared guard); the scaled
                // candidate then uses only the sane level coverage.
                if (d > 0 && (designMah !in 500..20000 ||
                        !isCounterGlitch(d.toFloat(), segLevel, designMah))
                ) {
                    posDelta += d
                    if (segLevel > 0) posLevelDelta += segLevel
                }
            }
            if (posDelta > 0) {
                rawCandidate = posDelta.toFloat()
                // Scale partial coverage up to the full session gain.
                val coverage = if (posLevelDelta > 0) posLevelDelta
                    else levelDelta
                if (gainedPercent > 0 && coverage in 5 until gainedPercent) {
                    scaledCandidate =
                        posDelta * gainedPercent.toFloat() / coverage
                }
            }
        }
        fun sane(c: Float?): Float? = c?.takeIf {
            // Implied capacity must sit in 30%..130% of design: sparse
            // samples can also UNDERcount (e.g. 140 mAh for a 40% gain),
            // which must not beat a sane integrated estimate.
            // Under 5% gain the level is coarse, so allow +-1% of
            // real gain (v0.4.13) instead of skipping sanity: 300 mAh
            // over a displayed +2% implies >=10000 mAh capacity even
            // at +3% real, and must not beat the integrated estimate.
            it.isFinite() && it in 1f..30000f && (designMah <= 0 || when {
                gainedPercent >= 5 ->
                    it * 100f / gainedPercent in
                        designMah * 0.3f..designMah * 1.3f
                else ->
                    it * 100f / max(1, gainedPercent + 1) <=
                        designMah * 1.3f &&
                        (gainedPercent <= 1 ||
                            it * 100f / (gainedPercent - 1) >=
                                designMah * 0.3f)
            })
        }
        // Full-coverage witness first; scaled partial coverage next;
        // raw partial delta last (it undercounts by construction).
        sane(directCandidate)?.let { return it }
        sane(scaledCandidate)?.let { return it }
        sane(rawCandidate)?.let { return it }
        // NaN/infinite integrated must never become the session
        // charge (v0.4.13): coerceAtLeast keeps NaN as NaN.
        return if (integratedMah.isFinite())
            integratedMah.coerceAtLeast(0f) else 0f
    }

    fun healthPercent(estimatedMah: Float, designMah: Int): Float =
        // Bounds already applied to candidates (30-130% of design);
        // clamping display at 40% hid a real degraded battery
        // (v0.4.12). Only guard nonsense/non-finite values.
        if (designMah > 0 && estimatedMah.isFinite())
            (estimatedMah * 100f / designMah).coerceIn(0f, 130f) else 0f

    /** Real charge cycles: system extra, else Shizuku, else tracked est. */
    data class Cycles(val text: String, val source: String, val real: Boolean)
    fun resolveCycles(system: Int?, shizuku: Int?, estimate: Float?): Cycles = when {
        system != null && system > 0 -> Cycles("$system", "System", true)
        shizuku != null && shizuku > 0 -> Cycles("$shizuku", "Shizuku", true)
        estimate != null && estimate > 0f ->
            Cycles("%.1f".format(estimate), "Estimated", false)
        else -> Cycles("—", "Not available yet", false)
    }

    /** Cycle count from parsed dumpsys battery fields, null if absent/bad. */
    fun cycleFromDumpsys(fields: Map<String, String>): Int? =
        fields.entries.firstOrNull { it.key.contains("cycle", true) }
            ?.value?.trim()?.toIntOrNull()?.takeIf { it in 1..100000 }

    fun cycleCount(totalChargedMah: Float, designMah: Int): Float =
        if (designMah > 0) totalChargedMah / designMah else 0f

    fun formatDuration(ms: Long): String {
        if (ms <= 0) return "0m"
        val totalMin = ms / 60000
        val h = totalMin / 60; val m = totalMin % 60
        return when {
            h >= 24 -> "${h / 24}d ${h % 24}h"
            h > 0 -> "${h}h ${m}m"
            else -> "${m}m"
        }
    }

    fun formatMinutes(min: Long?): String {
        if (min == null) return "—"
        return formatDuration(min * 60000)
    }

    /** Validate a backup JSON string's basic shape before importing. */
    fun isValidBackup(json: String): Boolean {
        val s = json.trim()
        return s.startsWith("{") && s.contains("\"app\"") &&
            (s.contains("MiraVolt")) && s.contains("\"version\"")
    }

    fun clampLevel(level: Int, scale: Int): Int =
        if (scale > 0) (level * 100 / scale).coerceIn(0, 100) else level.coerceIn(0, 100)

    fun watts(currentMa: Int, voltageMv: Int): Float =
        if (currentMa == 0 || voltageMv <= 0) 0f
        else kotlin.math.abs(currentMa) / 1000f * (voltageMv / 1000f)

    fun avgChargeSpeed(sessions: List<Session>): Float? {
        val valid = sessions.filter { it.gained > 0 && it.durationMs > 60000 }
        if (valid.isEmpty()) return null
        val gained = valid.sumOf { it.gained }
        val hours = valid.sumOf { it.durationMs } / 3600000f
        return if (hours > 0) gained / hours else null
    }

    fun pruneSamples(samples: List<Sample>, now: Long, maxAgeMs: Long = 30L * 24 * 3600 * 1000, cap: Int = 20000): List<Sample> {
        val fresh = samples.filter { it.t >= now - maxAgeMs }.sortedBy { it.t }
        return if (fresh.size > cap) fresh.takeLast(cap) else fresh
    }

    // ---- corrupt-row-safe stored-data parsing (v0.3.7) ----
    // Rows arrive as plain maps (Store converts org.json), so this stays
    // JVM-testable. One bad row is skipped and counted; every other row
    // is kept. Before v0.3.7 the first bad row silently dropped the
    // rest of the file and the next save overwrote it for good.
    data class RowParse<T>(val items: List<T>, val badRows: Int)

    // Stored rows get the same finite+range strictness as backup
    // import (isValidHistorySample/isValidSessionRow/isValidChargerRow
    // below). org.json turns 1e999 into Infinity; keeping a non-finite
    // or out-of-range value would make the next JSONObject.put throw
    // on save, so such a row is corrupt and skipped like any bad row.
    /** Latest plausible stored timestamp (2100-01-01). */
    internal const val MAX_STORED_TS = 4102444800000L

    internal fun integralIn(value: Number?, min: Long, max: Long): Boolean {
        val d = value?.toDouble() ?: return false
        return d.isFinite() && d % 1.0 == 0.0 &&
            d >= min.toDouble() && d <= max.toDouble()
    }

    /**
     * Drain a coalesced write queue: [next] hands out snapshots until
     * null, [write] persists one. A throwing write (e.g. serializing
     * a bad snapshot) is reported via [onError] and draining
     * continues with the next snapshot — one bad snapshot must never
     * block every future save.
     */
    fun <T> drainWriteQueue(
        next: () -> T?, write: (T) -> Unit, onError: (Exception) -> Unit
    ) {
        while (true) {
            val item = next() ?: return
            try {
                write(item)
            } catch (e: Exception) {
                onError(e)
            }
        }
    }

    /** History rows: t/l/c/temp required; s/mah/w optional (old files). */
    fun parseHistoryRows(rows: List<Map<String, Any?>>): RowParse<Sample> {
        val out = mutableListOf<Sample>()
        var bad = 0
        for (o in rows) {
            val t = o["t"] as? Number
            val l = o["l"] as? Number
            val c = o["c"] as? Boolean
            val temp = o["temp"] as? Number
            val s = o["s"]
            val mah = o["mah"]
            val w = o["w"]
            val mv = o["mv"]
            val vc = o["vc"]
            val pl = o["p"]; val el = o["e"]; val up = o["u"]
            if (t == null || l == null || c == null || temp == null ||
                (s != null && s !is Boolean) ||
                (mah != null && mah !is Number) ||
                (w != null && w !is Number) ||
                (mv != null && mv !is Number) ||
                (vc != null && vc !is Boolean) ||
                (pl != null && pl !is Number) ||
                (el != null && el !is Number) ||
                (up != null && up !is Number) ||
                (pl is Number && !integralIn(pl, -1, 31)) ||
                (el is Number && !integralIn(el, -1, MAX_STORED_TS)) ||
                (up is Number && !integralIn(up, -1, MAX_STORED_TS)) ||
                (mv is Number && !integralIn(mv, 0, 30000)) ||
                !integralIn(t, 1, MAX_STORED_TS) ||
                !integralIn(l, 0, 100) ||
                (mah is Number && !integralIn(mah, 0, 30000)) ||
                !isValidHistorySample(
                    t.toLong(), l.toInt(), temp.toDouble(),
                    (mah as? Number)?.toInt(), MAX_STORED_TS,
                    (w as? Number)?.toDouble()
                )
            ) {
                bad++
                continue
            }
            out.add(
                Sample(
                    t.toLong(), l.toInt(), c, temp.toFloat(),
                    s as? Boolean ?: false,
                    (mah as? Number)?.toInt(),
                    (w as? Number)?.toFloat() ?: 0f,
                    (mv as? Number)?.toInt() ?: 0,
                    vc as? Boolean ?: false,
                    (pl as? Number)?.toInt() ?: -1,
                    (el as? Number)?.toLong() ?: -1L,
                    (up as? Number)?.toLong() ?: -1L
                )
            )
        }
        return RowParse(out, bad)
    }

    /** Session rows: start/end/sl/el required, rest optional. Newest first. */
    fun parseSessionRows(rows: List<Map<String, Any?>>): RowParse<Session> {
        val out = mutableListOf<Session>()
        var bad = 0
        for (o in rows) {
            val start = o["start"] as? Number
            val end = o["end"] as? Number
            val sl = o["sl"] as? Number
            val el = o["el"] as? Number
            val pw = o["pw"]; val pt = o["pt"]; val mah = o["mah"]
            val charger = o["charger"]; val plugged = o["plugged"]
            if (start == null || end == null || sl == null || el == null ||
                (pw != null && pw !is Number) ||
                (pt != null && pt !is Number) ||
                (mah != null && mah !is Number) ||
                (charger != null && charger !is String) ||
                (plugged != null && plugged !is Number) ||
                !integralIn(start, 1, MAX_STORED_TS) ||
                !integralIn(end, 1, MAX_STORED_TS) ||
                !integralIn(sl, 0, 100) ||
                !integralIn(el, 0, 100) ||
                (plugged is Number && !integralIn(plugged, 0, 31)) ||
                !isValidSessionRow(
                    start.toLong(), end.toLong(), sl.toInt(), el.toInt(),
                    (pw as? Number)?.toDouble() ?: 0.0,
                    (pt as? Number)?.toDouble() ?: 0.0,
                    (mah as? Number)?.toDouble() ?: 0.0,
                    charger as? String ?: "",
                    (plugged as? Number)?.toInt() ?: 0,
                    MAX_STORED_TS
                )
            ) {
                bad++
                continue
            }
            out.add(
                Session(
                    start.toLong(), end.toLong(), sl.toInt(), el.toInt(),
                    (pw as? Number)?.toFloat() ?: 0f,
                    (pt as? Number)?.toFloat() ?: 0f,
                    (mah as? Number)?.toFloat() ?: 0f,
                    charger as? String ?: "",
                    (plugged as? Number)?.toInt() ?: 0
                )
            )
        }
        return RowParse(out.sortedByDescending { it.end }, bad)
    }

    fun minMaxTemp(samples: List<Sample>): Pair<Float, Float>? {
        if (samples.isEmpty()) return null
        return samples.minOf { it.tempC } to samples.maxOf { it.tempC }
    }

    fun boundedTempAlert(tempC: Float, threshold: Int): Boolean = tempC >= threshold
    fun boundedChargeAlert(level: Int, threshold: Int, charging: Boolean): Boolean =
        charging && level >= threshold
    fun boundedLowAlert(level: Int, threshold: Int, charging: Boolean): Boolean =
        !charging && level <= threshold

    /** App display name: real label when resolved, else package name. */
    fun displayAppName(label: String?, pkg: String): String =
        label?.trim()?.takeIf { it.isNotEmpty() } ?: pkg

    /** Floating header top margin: status-bar inset + base gap (px). */
    fun headerTopMargin(statusInsetPx: Int, basePx: Int): Int =
        statusInsetPx.coerceAtLeast(0) + basePx

    /** Scroll content bottom padding: nav inset + dock clearance (px). */
    fun contentBottomPadding(navInsetPx: Int, dockClearancePx: Int): Int =
        navInsetPx.coerceAtLeast(0) + dockClearancePx

    fun safePercent(part: Float, whole: Float): Int =
        if (whole <= 0f) 0 else min(100, max(0, (part * 100f / whole).roundToInt()))

    /** Share of total screen time in %; zero/negative totals are safe. */
    fun sharePercent(partMs: Long, totalMs: Long): Int =
        if (totalMs <= 0L || partMs <= 0L) 0
        else min(100, max(0, (partMs * 100.0 / totalMs).roundToInt()))

    /**
     * Service master switch: OFF stops everything (boot/plug included);
     * ON resumes, with the separate start-after-boot choice on boot.
     */
    fun serviceShouldRun(
        monitoringOn: Boolean, startAfterBoot: Boolean, isBootEvent: Boolean
    ): Boolean = monitoringOn && (!isBootEvent || startAfterBoot)

    /**
     * Background lanes (watchdog alarm + persisted job, v0.4.35):
     * the persisted job survives reboot, so "Start measuring
     * after boot" OFF is enforced with a persisted boot_blocked
     * flag set at boot and cleared on app open / plug / Service
     * toggle. While blocked, neither lane may sample, post the
     * notification or restart the service.
     */
    fun backgroundLaneAllowed(
        monitoringOn: Boolean, bootBlocked: Boolean
    ): Boolean = monitoringOn && !bootBlocked



    const val EFFICIENCY_CAP = 150f

    /**
     * Efficiency % = actual mAh gained vs mAh the % gain implies at design
     * capacity. Null (not reliable yet) when under 5% was gained — level %
     * is too coarse there and produced absurd values like 887%. Capped at
     * [EFFICIENCY_CAP] so a coarse-% session can never show nonsense.
     */
    fun efficiencyPercent(gainedMah: Float?, gainedPct: Int, designMah: Int): Float? {
        if (gainedMah == null || !gainedMah.isFinite() || gainedMah <= 0f) return null
        if (gainedPct < 5 || designMah <= 0) return null
        val raw = gainedMah * 100f / (gainedPct * designMah / 100f)
        if (!raw.isFinite() || raw <= 0f) return null
        return raw.coerceAtMost(EFFICIENCY_CAP)
    }

    /**
     * Design capacity priority: a valid user-entered value wins over the
     * device PowerProfile value; clearing it (0/invalid) falls back to the
     * device. Returns (mAh, source label); 0 = unknown.
     */
    fun resolveDesignCapacity(userMah: Int, deviceMah: Int): Pair<Int, String> = when {
        userMah in 500..20000 -> userMah to "entered by you"
        deviceMah in 500..20000 -> deviceMah to "read from device"
        else -> 0 to "unknown — set it in Settings"
    }

    /** Parse a design-capacity dialog field: null = invalid, 0 = clear. */
    fun parseDesignCapacityInput(text: String): Int? {
        val t = text.trim()
        if (t.isEmpty()) return 0
        val v = t.toLongOrNull() ?: return null
        return if (v in 500..20000) v.toInt() else null
    }

    // ---- Backup validation (pure rules; Store does the JSON walking) ----
    // A corrupt backup must be rejected whole, before anything is written.

    fun isValidBackupVersion(v: Int): Boolean = v == 1 || v == 2

    /**
     * Strict backup version: only an exact JSON integer 1 or 2.
     * "2", 2.0 and 2.9 are all rejected (no coercion).
     */
    fun parseBackupVersion(value: Any?): Int? =
        if (value is Int && isValidBackupVersion(value)) value else null

    /** True only for a JSON number with no fractional part (not a string). */
    fun isIntegralNumber(value: Any?): Boolean = when (value) {
        is Int, is Long -> true
        is Double -> value.isFinite() && value % 1.0 == 0.0
        is Float -> value.isFinite() && value % 1f == 0f
        else -> false
    }

    /**
     * Normalize an imported setting to the exact type its readers use.
     * SharedPreferences is type-strict: total_*_mah are read with
     * getFloat, so an integer in a backup must be stored via putFloat —
     * putInt would make every later getFloat throw ClassCastException
     * (crash loop). Same for Int-read keys arriving as Long, and the
     * Long-read battery_replaced_on arriving as Int: JSON parses the
     * Clear value 0 as Int, and putInt would crash every getLong.
     * Audit (v0.3.5 fix2): every exportable numeric key is listed here
     * by reader type — Float: total_*_mah; Long: battery_replaced_on;
     * Int: all below. Boolean/String keys pass through (validation
     * already rejects wrong types for them).
     */
    fun normalizeImportedSetting(key: String, value: Any): Any = when (key) {
        "total_charged_mah", "total_discharged_mah" ->
            (value as Number).toFloat()
        "battery_replaced_on", "calibration_last_ms" ->
            (value as Number).toLong()
        "accent", "alert_charge_at", "alert_low_at", "alert_temp_at",
        "design_capacity", "wake_hour", "wake_minute", "streak_target",
        "quiet_start", "quiet_end", "alert_volume", "alert_die_by_hours",
        "new_session_mode", "notif_icon_type", "notif_appearance",
        "notif_refresh_sec", "accent_custom", "animation_intensity" ->
            (value as Number).toInt()
        else -> value
    }

    /**
     * Backup export filter: transient runtime state (alert/session/
     * period/cable/hz-test markers) must never be exported — import
     * only accepts the allowlist in isValidSettingValue, so exporting
     * a transient key would make our own backup unrestorable.
     */
    // Allowlist, not denylist (v0.4.11): exactly the keys
    // isValidSettingValue accepts. A denylist exported any unknown/
    // future key, and import then rejected our own backup.
    // Transient keys (alert_fired*, active_session*, last_*,
    // active_cable*, hz_test_active*, period_*) are absent here.
    private val EXPORTABLE_SETTING_KEYS = setOf(
        "theme", "accent", "accent_custom", "monitoring", "monitor_notif",
        "rich_notif", "unplug_summary", "alert_charge_on", "alert_low_on",
        "alert_temp_on", "alert_die_by_on", "alert_limit80_on",
        "calibration_reminder_on", "streak_notif", "quiet_on",
        "charging_screen", "glass_style", "notif_lockscreen",
        "notif_keep_top", "notif_no_update_screen_off", "notif_show_drain",
        "notif_show_screen", "notif_show_sleep", "dynamic_colours",
        "motion_on", "vibration_on", "v047_defaults_done", "dual_cell",
        "cells_series", "close_inactivity", "exclude_recents",
        "start_after_boot", "new_session_mode", "calibration_last_ms",
        "battery_replaced_on", "notif_icon_type", "notif_appearance",
        "notif_refresh_sec", "quiet_start", "quiet_end", "alert_volume",
        "animation_intensity", "recent_colours", "alert_die_by_hours",
        "alert_charge_at", "alert_low_at", "alert_temp_at",
        "design_capacity", "wake_hour", "wake_minute", "streak_target",
        "total_charged_mah", "total_discharged_mah", "hz_segments",
        "streak_days", "shutdown_log"
    )

    fun isExportableSettingKey(key: String): Boolean =
        key in EXPORTABLE_SETTING_KEYS

    /** Known settings keys with type + range checks. Unknown key = invalid. */
    fun isValidSettingValue(key: String, value: Any?): Boolean {
        fun intIn(range: IntRange): Boolean = when (value) {
            is Int -> value in range
            is Long -> value in range.first.toLong()..range.last.toLong()
            else -> false
        }
        fun bool(): Boolean = value is Boolean
        fun str(maxLen: Int): Boolean = value is String && value.length <= maxLen
        return when (key) {
            "theme" -> value is String &&
                value in setOf("system", "light", "dark", "amoled")
            // Accent is clamped on import/access, but must still be a number.
            "accent" -> value is Int || value is Long
            // v0.4.0 custom wheel colour: opaque ARGB only.
            "accent_custom" -> (value is Int || value is Long) &&
                validCustomAccent(value.toInt()) &&
                value.toLong() == value.toInt().toLong()
            "monitoring", "monitor_notif", "rich_notif", "unplug_summary",
            "alert_charge_on", "alert_low_on", "alert_temp_on", "alert_die_by_on",
            "alert_limit80_on", "calibration_reminder_on",
            "streak_notif", "quiet_on", "charging_screen", "glass_style",
            "notif_lockscreen", "notif_keep_top",
            "notif_no_update_screen_off", "notif_show_drain",
            "notif_show_screen", "notif_show_sleep",
            "dynamic_colours", "motion_on", "vibration_on",
            "v047_defaults_done" -> bool()
            "dual_cell", "cells_series", "close_inactivity",
            "exclude_recents", "start_after_boot" -> bool()
            "new_session_mode" -> intIn(0..2)
            "calibration_last_ms" -> value is Number &&
                value.toDouble() == value.toLong().toDouble() &&
                value.toLong() in 0L..4102444800000L
            "battery_replaced_on" -> value is Number &&
                value.toDouble() == value.toLong().toDouble() &&
                value.toLong() in 0L..4102444800000L
            "notif_icon_type" -> intIn(0..3)
            "notif_appearance" -> intIn(0..2)
            "notif_refresh_sec" -> value is Number &&
                value.toInt() in setOf(5, 15, 30, 60) &&
                value.toDouble() == value.toInt().toDouble()
            "quiet_start", "quiet_end" -> intIn(0..23)
            "alert_volume" -> intIn(0..2)
            "animation_intensity" -> intIn(0..2)
            "recent_colours" -> str(200) && parseRecentColours(value as String).let { it.size <= 8 && (value.isEmpty() || it.isNotEmpty()) }
            "alert_die_by_hours" -> intIn(1..12)
            "alert_charge_at" -> intIn(1..100)
            "alert_low_at" -> intIn(0..99)
            "alert_temp_at" -> intIn(20..80)
            "design_capacity" -> intIn(0..0) || intIn(500..20000)
            "wake_hour" -> intIn(0..23)
            "wake_minute" -> intIn(0..59)
            "streak_target" -> intIn(50..100)
            "total_charged_mah", "total_discharged_mah" ->
                value is Number && value.toDouble().isFinite() &&
                    value.toDouble() in 0.0..10_000_000.0
            "hz_segments", "streak_days" -> str(200_000)
            "shutdown_log" -> str(20_000)
            else -> false
        }
    }

    /**
     * Read at most [maxChars] chars; null when the input is longer
     * (v0.4.11: backup import must not readText() an unbounded file
     * into memory — a huge picked file OOM-crashed the import).
     */
    fun readBoundedText(reader: java.io.Reader, maxChars: Int): String? {
        val sb = StringBuilder()
        val buf = CharArray(8192)
        while (true) {
            val n = reader.read(buf)
            if (n < 0) break
            if (sb.length + n > maxChars) return null
            sb.append(buf, 0, n)
        }
        return sb.toString()
    }

    fun clampAccentIndex(index: Int, accentCount: Int): Int =
        if (accentCount <= 0) 0 else index.coerceIn(0, accentCount - 1)

    fun isValidHistorySample(
        t: Long, level: Int, tempC: Double, chargeMah: Int?, nowMs: Long,
        watts: Double? = null, voltageMv: Int = 0,
        voltageCoarse: Boolean = false
    ): Boolean =
        t > 0 && t <= nowMs + 24 * 3600 * 1000L && level in 0..100 &&
            tempC.isFinite() && tempC in -20.0..80.0 &&
            (chargeMah == null || chargeMah in 0..30000) &&
            (watts == null || (watts.isFinite() && watts in 0.0..300.0)) &&
            voltageMv in 0..30000

    fun isValidSessionRow(
        start: Long, end: Long, startLevel: Int, endLevel: Int,
        peakWatts: Double, peakTempC: Double, chargeMah: Double,
        chargerId: String, plugged: Int, nowMs: Long
    ): Boolean =
        start > 0 && end >= start && end <= nowMs + 24 * 3600 * 1000L &&
            end - start <= 30L * 24 * 3600 * 1000 &&
            startLevel in 0..100 && endLevel in 0..100 &&
            peakWatts.isFinite() && peakWatts in 0.0..300.0 &&
            peakTempC.isFinite() && peakTempC in -20.0..80.0 &&
            chargeMah.isFinite() && chargeMah in 0.0..30000.0 &&
            chargerId.length <= 100 && plugged in 0..31

    fun isValidChargerRow(
        id: String, name: String, plugged: Int, typicalVoltageMv: Int,
        peakWatts: Double, firstSeen: Long, lastSeen: Long,
        verdict: String, note: String
    ): Boolean =
        id.isNotEmpty() && id.length <= 100 && name.length <= 60 &&
            plugged in 0..31 && typicalVoltageMv in 0..30000 &&
            peakWatts.isFinite() && peakWatts in 0.0..300.0 &&
            firstSeen >= 0 && lastSeen >= 0 &&
            verdict.length <= 100 && note.length <= 500

    data class ChargingDetail(
        val durationMs: Long, val gainedPercent: Int, val gainedMah: Float?,
        val screenOnPercent: Int, val screenOffPercent: Int,
        val screenOnMah: Float?, val screenOffMah: Float?,
        val screenOnMs: Long, val screenOffMs: Long,
        val speedPerHour: Float?, val screenOnSpeedPerHour: Float?,
        val screenOffSpeedPerHour: Float?,
        val avgMa: Float?, val screenOnAvgMa: Float?, val screenOffAvgMa: Float?,
        val wearCycles: Float?, val efficiencyPercent: Float?,
        val efficiencyNote: String,
        // v0.4.36 not-observed bucket (sample gap >30m): gain
        // is real, screen state and speed are not invented.
        val unknownPercent: Int = 0,
        val unknownMah: Float? = null,
        val unknownMs: Long = 0L
    )

    /**
     * AccuBattery-style charging detail from session samples (original
     * implementation). mAh splits come from the charge counter when
     * samples carry it; efficiency = actual mAh gained vs the mAh the
     * percentage gain implies at design capacity. Values far from 100%
     * are measurement variance (level % is coarse), labelled as such.
     */
    fun chargingDetail(
        samples: List<Sample>, sessionStartMs: Long, nowMs: Long,
        startLevel: Int, currentLevel: Int, designMah: Int,
        counterGainedMah: Float? = null
    ): ChargingDetail {
        val sorted = samples.filter { it.t >= sessionStartMs }.sortedBy { it.t }
        var onPctF = 0f; var offPctF = 0f; var unknownPctF = 0f
        var onMah = 0f; var offMah = 0f; var unknownMah = 0f
        var mahSeen = false
        var onMs = 0L; var offMs = 0L; var unknownMs = 0L
        // Two passes (v0.4.12): first collect segments and learn
        // whether any sane counter segment exists. A glitch /
        // wrong-direction / missing-counter segment then falls back
        // to level-implied mAh (design known) instead of counting 0,
        // but only when real counter evidence exists somewhere —
        // otherwise gainedMah stays honestly null, never a fake
        // design-implied 100% efficiency.
        data class Seg(val bucket: Int, val pct: Int, val mah: Float?)
        val segs = mutableListOf<Seg>()
        // One robust reference for segment + direct-gain guards
        // when design is unknown (v0.4.17): only charging
        // samples vote — a stale discharging sample poisoned
        // the direct-gain guard (sane 1500 rejected, glitch
        // 4000 accepted).
        val sessionReference = if (designMah in 500..20000) designMah
            else robustReferenceMah(sorted, true)
        for (i in 0 until sorted.size - 1) {
            val a = sorted[i]; val b = sorted[i + 1]
            val dt = b.t - a.t
            if (dt <= 0) continue
            if (!a.charging && !b.charging) continue
            val pct = max(0, b.level - a.level)
            // Shared glitch guard (v0.4.11) + wrong-direction reset
            // and stuck counter (v0.4.12): counter falling while
            // charging, or barely moving while level gained 2%+,
            // is not real charge data for this segment. Design
            // unknown (v0.4.14): guard against the reference
            // derived from counter/level instead of not guarding
            // at all; no derivable reference = fallback segment.
            val mahDelta = if (a.chargeMah != null && b.chargeMah != null) {
                val d = b.chargeMah - a.chargeMah
                val reference = sessionReference
                val implied = if (reference != null)
                    d * 100f / reference else Float.MAX_VALUE
                if (d < 0 || reference == null ||
                    isCounterGlitch(d.toFloat(), b.level - a.level, reference) ||
                    (pct >= 2 && implied < pct * 0.35f)
                ) null else d.toFloat()
            } else null
            // Long sparse gap (v0.4.12): split drain with the same
            // 30m screen-on cap fraction as periodStats instead of
            // dropping the whole segment (screen split read 0/0).
            // v0.4.36: >30m gap is not observed (same rule as
            // periodStats); its gain goes to unknown, never a
            // guessed screen-off speed.
            val bucket = when {
                dt > OBSERVED_SEGMENT_MAX_MS -> 2
                a.screenOn -> 0
                else -> 1
            }
            when (bucket) {
                0 -> onMs += dt
                1 -> offMs += dt
                else -> unknownMs += dt
            }
            segs += Seg(bucket, pct, mahDelta)
        }
        mahSeen = segs.any { it.mah != null }
        for (seg in segs) {
            when (seg.bucket) {
                0 -> onPctF += seg.pct
                1 -> offPctF += seg.pct
                else -> unknownPctF += seg.pct
            }
            val mah = seg.mah ?: if (mahSeen && designMah in 500..20000)
                seg.pct * designMah / 100f else null
            if (mah != null) when (seg.bucket) {
                0 -> onMah += mah
                1 -> offMah += mah
                else -> unknownMah += mah
            }
        }
        val onPct = onPctF.roundToInt(); val offPct = offPctF.roundToInt()
        val duration = max(0L, nowMs - sessionStartMs)
        val gainedPct = max(0, currentLevel - startLevel)
        // A fallback segment (glitch/missing counter) with a
        // real level gain contributes design-implied mAh above
        // only when design is known. Design unknown (v0.4.14)
        // the segment sum is partial, so it cannot be the
        // gained total beside the full gained % — honest null
        // unless a sane direct counter gain covers the session.
        val partialMah = designMah !in 500..20000 &&
            segs.any { it.mah == null && it.pct > 0 }
        // Direct counter gain guard (v0.4.14): design unknown
        // no longer accepts any gain (6000 mAh for +20% read as
        // real). Reference is the robust own-state vote above
        // (v0.4.17; a stale discharging sample poisoned the
        // old earliest-sample reference). With no charging
        // counter sample, the gain must at least imply a
        // plausible 500..20000 mAh battery allowing +-1% level
        // coarseness. But charging counter samples with no
        // honest reference (v0.4.18: two disagreeing samples)
        // make the gain unguardable — it must read honestly
        // null, not fall through to the no-counter plausible
        // branch that accepted a glitch 4000 mAh for +20%.
        // A stuck direct gain (barely moving while level
        // gained 2%+) is not evidence either, and non-finite
        // never is. When the reference is derived from the
        // samples' own counter/level (design unknown,
        // v0.4.20) it already reflects the real capacity,
        // degraded or not, so the gain's implied % must
        // match the level gain within +-2% (v0.4.22;
        // level coarseness is +-1% over the two endpoints,
        // the derived reference carries the rest). The
        // loose 0.35 bound alone accepted a glitch 1000
        // mAh for +20% (implied 13.4%) against a sane
        // ~7459 derived reference, and a +-3% bound still
        // accepted a glitch 1304 mAh for +20% (implied
        // 17.4%) against a ~7483 majority reference once
        // the minority-witness pick was fixed. Design
        // known keeps the loose bound: 1200 mAh for +20%
        // against a 7500 design is a real degraded
        // battery, not a glitch.
        val directReference = sessionReference
        val chargingCounterSeen = sorted.any {
            it.charging && it.chargeMah != null
        }
        val directGain = counterGainedMah?.takeIf { gain ->
            gain.isFinite() && gain > 0 && when {
                directReference != null ->
                    !isCounterGlitch(gain, gainedPct, directReference) &&
                        !(gainedPct >= 2 &&
                            gain * 100f / directReference <
                                gainedPct * 0.35f) &&
                        !(designMah !in 500..20000 &&
                            kotlin.math.abs(
                                gain * 100f / directReference -
                                    gainedPct
                            ) > 2f)
                chargingCounterSeen -> false
                else -> gain * 100f / (gainedPct + 1) <= 20000f &&
                    (gainedPct < 2 ||
                        gain * 100f / (gainedPct - 1) >= 500f)
            }
        }
        // Coverage (v0.4.15 hole 3): history covering only part
        // of the session (segment level gain far from the
        // session gained %, +-1% level coarseness allowed)
        // summed its partial mAh as the gained total beside
        // the full gained %. The segment sum is the total only
        // when it covers the session; otherwise honest null
        // unless a sane direct gain covers it.
        val segPctTotal = segs.sumOf { it.pct }
        val coveragePartial =
            kotlin.math.abs(segPctTotal - gainedPct) > 1
        // Time coverage is separate: flat history (level never
        // moved in samples) still observed the whole session's
        // screen state, so a direct gain can split by time
        // share; history covering half the session time cannot
        // split the unobserved half.
        val coveredMs = onMs + offMs + unknownMs
        val timePartial = duration > 0 &&
            coveredMs < duration - max(5 * 60000L, duration / 10)
        val gainedMah = directGain
            ?: if (mahSeen && !partialMah && !coveragePartial &&
                onMah + offMah + unknownMah > 0
            ) onMah + offMah + unknownMah else null
        // Split must sum to gainedMah (v0.4.14 observation):
        // a partial sane segment plus a design-implied fallback
        // segment summed 1350 beside a measured direct gain of
        // 1200 on a degraded battery. The measured direct gain
        // is the total; segment proportions only split it.
        // Partial coverage (v0.4.15): the missing part's screen
        // state is unknown, so no split is invented for it.
        var splitMahSeen = mahSeen && !partialMah &&
            !coveragePartial && onMah + offMah + unknownMah > 0
        if (directGain != null && mahSeen && !partialMah &&
            !coveragePartial && onMah + offMah + unknownMah > 0
        ) {
            val scale = directGain / (onMah + offMah + unknownMah)
            onMah *= scale; offMah *= scale; unknownMah *= scale
            splitMahSeen = true
        }
        // Missing-mid-counter (v0.4.13): no segment had a sane
        // counter pair, but a sane direct counter gain is real
        // evidence, so the screen split must not read null/null
        // beside a measured gainedMah. Split the measured gain
        // by the segments' level-% share (time share when the
        // level never moved); the split sums to gainedMah, not
        // to a design-implied number. Same when the segment
        // sum is partial (design unknown fallback segment),
        // and when history is flat (v0.4.15 hole 1): 0 mAh
        // segments counted as evidence and the split read 0/0
        // beside a 1500 mAh direct gain.
        // Coverage gate (v0.4.16): segment level gain covering
        // only part of the session must not invent a pct-share
        // split when the counter is missing, while the same
        // data with a sane counter reads null. Flat history
        // (segment gain 0, full time observed) still splits
        // by time share.
        if ((!mahSeen || partialMah || onMah + offMah + unknownMah <= 0f) &&
            !timePartial && gainedMah != null &&
            (!coveragePartial || segPctTotal == 0)
        ) {
            val totalPctF = onPctF + offPctF + unknownPctF
            when {
                totalPctF > 0f -> {
                    onMah = gainedMah * onPctF / totalPctF
                    offMah = gainedMah * offPctF / totalPctF
                    unknownMah = gainedMah - onMah - offMah
                    splitMahSeen = true
                }
                onMs + offMs + unknownMs > 0 -> {
                    val covered = onMs + offMs + unknownMs
                    onMah = gainedMah * onMs / covered
                    offMah = gainedMah * offMs / covered
                    unknownMah = gainedMah - onMah - offMah
                    splitMahSeen = true
                }
            }
        }
        fun speed(pct: Int, ms: Long): Float? =
            if (ms >= 60000) pct * 3600000f / ms else null
        fun avgMa(mah: Float?, ms: Long): Float? =
            if (mah != null && ms >= 60000) mah * 3600000f / ms else null
        val wear = when {
            gainedMah != null && designMah > 0 -> gainedMah / designMah
            gainedPct > 0 -> gainedPct / 100f
            else -> null
        }
        val efficiency = efficiencyPercent(gainedMah, gainedPct, designMah)
        val note = when {
            gainedPct in 1..4 ->
                "Efficiency not reliable yet — under 5% charged, level % is too coarse."
            efficiency == null -> "Efficiency needs charge-counter data (estimate)."
            efficiency >= EFFICIENCY_CAP ->
                "Capped at ${EFFICIENCY_CAP.toInt()}% — raw value was higher; " +
                    "level % is coarse, so this varies a lot. Estimate only."
            efficiency > 110f || efficiency < 50f ->
                "Estimate — level % is coarse, so this varies a lot on short sessions."
            else -> "Estimate from charge counter vs design capacity."
        }
        return ChargingDetail(
            durationMs = duration, gainedPercent = gainedPct, gainedMah = gainedMah,
            screenOnPercent = onPct, screenOffPercent = offPct,
            screenOnMah = if (splitMahSeen) onMah else null,
            screenOffMah = if (splitMahSeen) offMah else null,
            screenOnMs = onMs, screenOffMs = offMs,
            speedPerHour = speed(gainedPct, duration),
            screenOnSpeedPerHour = speed(onPct, onMs),
            screenOffSpeedPerHour = speed(offPct, offMs),
            avgMa = avgMa(gainedMah, duration),
            screenOnAvgMa = avgMa(if (splitMahSeen) onMah else null, onMs),
            screenOffAvgMa = avgMa(if (splitMahSeen) offMah else null, offMs),
            wearCycles = wear, efficiencyPercent = efficiency,
            efficiencyNote = note,
            unknownPercent = unknownPctF.roundToInt(),
            unknownMah = if (splitMahSeen) unknownMah else null,
            unknownMs = unknownMs
        )
    }

    /**
     * "0.045 cycles (28% → 33%)" for the charging-detail Battery wear row.
     * Literal percent signs must be escaped as %% in a format string; the
     * unescaped form crashed with UnknownFormatConversionException ('→').
     */
    fun wearText(cycles: Float, startLevel: Int, currentLevel: Int): String =
        "%.3f cycles (%d%% \u2192 %d%%)".format(cycles, startLevel, currentLevel)


    data class DischargePeriod(
        val start: Long, val end: Long, val startLevel: Int, val endLevel: Int,
        val screenOnMs: Long, val lostMah: Float?
    ) {
        val durationMs: Long get() = max(0L, end - start)
        val dropped: Int get() = startLevel - endLevel
        val screenOnPercent: Float
            get() = if (durationMs > 0) screenOnMs * 100f / durationMs else 0f
    }

    /**
     * Derive discharge periods (unplug to next plug) from history
     * samples. lostMah sums sane counter segments (shared glitch
     * guard, v0.4.11) instead of first-minus-last, so one counter
     * reset cannot fake the whole period's usage. Without a known
     * capacity the first counter reading is the guard reference.
     */
    fun dischargePeriods(
        samples: List<Sample>, capacityMah: Int = 0
    ): List<DischargePeriod> {
        val sorted = samples.sortedBy { it.t }
        val out = mutableListOf<DischargePeriod>()
        var run = mutableListOf<Sample>()
        fun flush() {
            if (run.size >= 2) {
                var screenOn = 0L
                for (i in 0 until run.size - 1) {
                    val dt = run[i + 1].t - run[i].t
                    // Cap each gap at 30 min: a long unobserved gap (app
                    // killed, phone off) must not count fully as screen-on.
                    if (run[i].screenOn && dt > 0)
                        screenOn += min(dt, 30 * 60 * 1000L)
                }
                var lostSum = 0f; var lostSeen = false
                for (i in 0 until run.size - 1) {
                    val a = run[i]; val b = run[i + 1]
                    val am = a.chargeMah ?: continue
                    val bm = b.chargeMah ?: continue
                    val d = am - bm
                    if (d <= 0) continue
                    // Unknown capacity: estimate full capacity from
                    // counter/level (raw counter alone shrinks with
                    // level and would false-flag sane segments).
                    val reference = when {
                        capacityMah in 500..20000 -> capacityMah
                        a.level in 1..100 && am > 0 ->
                            (am * 100 / a.level).coerceIn(500, 20000)
                        else -> continue
                    }
                    if (isCounterGlitch(d.toFloat(), a.level - b.level, reference))
                        continue
                    lostSum += d; lostSeen = true
                }
                val lost = if (lostSeen && lostSum > 0f) lostSum else null
                val period = DischargePeriod(
                    run.first().t, run.last().t, run.first().level, run.last().level,
                    screenOn, lost
                )
                if (period.durationMs >= 10 * 60000L && period.dropped > 0) out.add(period)
            }
            run = mutableListOf()
        }
        for (s in sorted) {
            if (s.charging) flush() else run.add(s)
        }
        flush()
        return out
    }

    /** One capacity witness for health (v0.4.9, no Shizuku needed). */
    data class HealthCandidate(
        val capacityMah: Float,
        val weight: Float, // bigger % span / coverage = more weight
        val source: String, // "Charging" / "Discharge" / "Full-charge counter"
        val spanPercent: Int,
        val endMs: Long
    )

    data class HealthEstimate(
        val estimatedMah: Float?, val validSessions: Int,
        val totalPercentCharged: Int, val totalMahCharged: Float,
        val points: List<Pair<Long, Float>>, // (end, capacity estimate)
        val sourceCount: Int = 0,
        val chargingSources: Int = 0,
        val dischargeSources: Int = 0,
        val fullChargeSources: Int = 0,
        val confidenceLabel: String = "Learning",
        val rangeLowPercent: Float? = null,
        val rangeHighPercent: Float? = null,
        val voltageCheckLabel: String =
            "Voltage check skipped — no precise rest voltage yet",
        val totalSpanPercent: Int = 0
    ) {
        /** "3 sources (2 charging, 1 discharge)" style, honest count. */
        val sourcesText: String get() {
            if (sourceCount <= 0) return "0 sources yet"
            val parts = mutableListOf<String>()
            if (chargingSources > 0) parts += "$chargingSources charging"
            if (dischargeSources > 0) parts += "$dischargeSources discharge"
            if (fullChargeSources > 0)
                parts += "$fullChargeSources full-charge counter"
            return "$sourceCount source${if (sourceCount == 1) "" else "s"}" +
                if (parts.isEmpty()) "" else " (${parts.joinToString(", ")})"
        }
    }

    /**
     * Rest (open-circuit) voltage -> percent estimate, typical Li-ion
     * curve. Null when voltage is coarse whole-volts (OPPO reports
     * 3/4 V: a fake precise check must never run on that), missing, or
     * outside the plausible single-cell range. Estimate only.
     */
    fun restVoltagePercent(voltageMv: Int, coarse: Boolean): Float? {
        if (coarse || voltageMv !in 3000..4500) return null
        if (voltageMv % 1000 == 0) return null // whole-volts reporter
        val curve = listOf(
            3300 to 0f, 3500 to 5f, 3600 to 10f, 3700 to 20f,
            3750 to 30f, 3800 to 40f, 3850 to 50f, 3900 to 60f,
            3950 to 70f, 4000 to 80f, 4100 to 90f, 4200 to 100f,
            4500 to 100f
        )
        if (voltageMv <= curve.first().first) return 0f
        for (i in 0 until curve.size - 1) {
            val (v0, p0) = curve[i]; val (v1, p1) = curve[i + 1]
            if (voltageMv in v0..v1) {
                return p0 + (p1 - p0) * (voltageMv - v0) / (v1 - v0)
            }
        }
        return 100f
    }

    data class VoltageCheck(
        val label: String, val weightFactor: Float,
        val checkedSamples: Int, val medianMismatchPercent: Float?
    )

    /**
     * Voltage cross-check over rest samples (discharging, screen off,
     * precise voltage): rest-voltage percent vs system level. Big
     * mismatch down-weights (or rejects) a candidate; coarse
     * whole-volts devices skip the check, labelled as skipped.
     */
    fun voltageCrossCheck(samples: List<Sample>): VoltageCheck {
        val rest = samples.filter { !it.charging && !it.screenOn }
        val mismatches = rest.mapNotNull { smp ->
            restVoltagePercent(smp.voltageMv, smp.voltageCoarse)
                ?.let { kotlin.math.abs(it - smp.level) }
        }.sorted()
        if (mismatches.isEmpty()) {
            val coarse = samples.any { it.voltageCoarse && it.voltageMv > 0 }
            return VoltageCheck(
                if (coarse)
                    "Voltage check skipped — device reports whole volts"
                else
                    "Voltage check skipped — no precise rest voltage yet",
                1f, 0, null
            )
        }
        val median = mismatches[mismatches.size / 2]
        return when {
            median <= 10f -> VoltageCheck(
                "Voltage check passed (est., ${mismatches.size} rest samples)",
                1f, mismatches.size, median)
            median <= 15f -> VoltageCheck(
                "Voltage check: small mismatch (est.) — weight reduced",
                0.8f, mismatches.size, median)
            median <= 25f -> VoltageCheck(
                "Voltage check: mismatch (est.) — weight reduced",
                0.4f, mismatches.size, median)
            else -> VoltageCheck(
                "Voltage check: large mismatch (est.) — candidate rejected",
                0f, mismatches.size, median)
        }
    }

    /**
     * Discharge-run capacity candidates: clean-segment counter drop /
     * level drop per discharging run (20%+ span, 60%+ coverage).
     * Glitch segments are dropped by the shared counter guard, so a
     * counter reset inside a run cannot fake a capacity.
     */
    fun dischargeHealthCandidates(
        samples: List<Sample>, designMah: Int = 0
    ): List<HealthCandidate> {
        val sorted = samples.sortedBy { it.t }
        val runs = mutableListOf<List<Sample>>()
        var run = mutableListOf<Sample>()
        fun flush() {
            if (run.size >= 2) runs += run
            run = mutableListOf()
        }
        for (smp in sorted) {
            val prev = run.lastOrNull()
            if (smp.charging ||
                (prev != null && smp.level - prev.level > 2)
            ) {
                flush()
                if (!smp.charging) run.add(smp)
            } else run.add(smp)
        }
        flush()
        val out = mutableListOf<HealthCandidate>()
        for (r in runs) {
            var counterDrop = 0f
            var levelDrop = 0
            for (i in 0 until r.size - 1) {
                val a = r[i]; val b = r[i + 1]
                val dt = b.t - a.t
                if (dt <= 0 || dt > 24 * 3600 * 1000L) continue
                val drop = a.level - b.level
                if (drop < 0) continue
                val am = a.chargeMah ?: continue
                val bm = b.chargeMah ?: continue
                val cDrop = am - bm
                if (cDrop < 0) continue // counter rose: reset/charge blip
                // Unknown design: estimate full capacity from
                // counter/level (v0.4.12, same as dischargePeriods).
                // The remaining counter alone shrinks with level and
                // false-flagged every sane low-level segment.
                val reference = when {
                    designMah in 500..20000 -> designMah
                    a.level in 1..100 && am > 0 ->
                        (am * 100 / a.level).coerceIn(500, 20000)
                    else -> continue
                }
                if (isCounterGlitch(cDrop.toFloat(), drop, reference))
                    continue
                // Counter stuck while level fell a lot: undercount.
                val implied = cDrop * 100f / reference
                if (drop >= 5 && implied < drop * 0.35f) continue
                counterDrop += cDrop
                levelDrop += drop
            }
            if (levelDrop < 20 || counterDrop <= 0f) continue
            val totalDrop = r.first().level - r.last().level
            val coverage = if (totalDrop > 0)
                (levelDrop.toFloat() / totalDrop).coerceIn(0f, 1f) else 0f
            if (coverage < 0.6f) continue
            val rawCap = counterDrop * 100f / levelDrop
            val cap = tempCorrectedCapacity(
                rawCap, r.maxOf { it.tempC })
            if (!isSaneCapacity(cap, designMah)) continue
            val vCheck = voltageCrossCheck(r)
            if (vCheck.weightFactor <= 0f) continue
            out += HealthCandidate(
                capacityMah = cap,
                weight = levelDrop * coverage * vCheck.weightFactor,
                source = "Discharge",
                spanPercent = levelDrop,
                endMs = r.last().t
            )
        }
        return out
    }

    /**
     * Full-charge counter candidates: at 100% the remaining-charge
     * counter IS the full capacity (when the device reports it).
     * Clustered per full-charge event (6h gap), median counter,
     * highest weight. Bounds/suspect filter still applies later.
     */
    fun fullChargeCandidates(
        samples: List<Sample>, designMah: Int = 0
    ): List<HealthCandidate> {
        val full = samples.filter {
            it.level >= 100 && it.chargeMah != null &&
                isSaneCapacity(it.chargeMah.toFloat(), designMah)
        }.sortedBy { it.t }
        val out = mutableListOf<HealthCandidate>()
        var cluster = mutableListOf<Sample>()
        fun flush() {
            if (cluster.isEmpty()) return
            val counters = cluster.map { it.chargeMah!!.toFloat() }.sorted()
            // True median for every cluster size: a 2-sample cluster
            // averages the pair, so one high glitch sample cannot set
            // the capacity by itself (max did exactly that).
            val mid = counters.size / 2
            val cap = if (counters.size % 2 == 1) counters[mid]
                else (counters[mid - 1] + counters[mid]) / 2f
            out += HealthCandidate(
                capacityMah = cap, weight = 150f,
                source = "Full-charge counter", spanPercent = 100,
                endMs = cluster.last().t
            )
            cluster = mutableListOf()
        }
        for (smp in full) {
            val prev = cluster.lastOrNull()
            if (prev != null && smp.t - prev.t > 6 * 3600 * 1000L) flush()
            cluster.add(smp)
        }
        flush()
        return out
    }

    /**
     * Suspect filter, both sides: capacity under 60% or over 110% of
     * design is suspect and counts only when at least 3 such sources
     * agree (within 10% of design of their median). Bounds (30-130%)
     * were already applied when candidates were built.
     */
    fun filterSuspectCandidates(
        candidates: List<HealthCandidate>, designMah: Int
    ): List<HealthCandidate> {
        if (designMah <= 0) return candidates
        val normal = candidates.filter {
            it.capacityMah in designMah * 0.6f..designMah * 1.1f
        }
        fun agreeingSuspects(
            pool: List<HealthCandidate>
        ): List<HealthCandidate> {
            if (pool.size < 3) return emptyList()
            val caps = pool.map { it.capacityMah }.sorted()
            val median = caps[caps.size / 2]
            val agreeing = pool.filter {
                kotlin.math.abs(it.capacityMah - median) <= designMah * 0.1f
            }
            return if (agreeing.size >= 3) agreeing else emptyList()
        }
        val low = candidates.filter { it.capacityMah < designMah * 0.6f }
        val high = candidates.filter { it.capacityMah > designMah * 1.1f }
        return (normal + agreeingSuspects(low) + agreeingSuspects(high))
            .sortedBy { it.endMs }
    }

    /** Weighted quantile (0..1) of candidate capacities. */
    fun weightedCapacityQuantile(
        candidates: List<HealthCandidate>, q: Float
    ): Float? {
        if (candidates.isEmpty()) return null
        val sorted = candidates.sortedBy { it.capacityMah }
        val total = sorted.sumOf { it.weight.toDouble() }
        if (total <= 0.0) return null
        val target = q.coerceIn(0f, 1f) * total
        var cum = 0.0
        for (i in sorted.indices) {
            cum += sorted[i].weight
            if (cum > target) return sorted[i].capacityMah
            if (cum == target) {
                return if (i + 1 < sorted.size)
                    (sorted[i].capacityMah + sorted[i + 1].capacityMah) / 2f
                else sorted[i].capacityMah
            }
        }
        return sorted.last().capacityMah
    }

    /**
     * Health (v0.4.9, bina Shizuku): weighted median of capacity
     * candidates from charging sessions + discharge runs + the
     * full-charge counter. Bigger spans weigh more. One source alone
     * never sets health (Learning until 2+ sources). Confidence and
     * a tight range travel with the number; every value is an
     * estimate, labelled as such by callers.
     */
    fun healthEstimate(
        sessions: List<Session>, designMah: Int = 0,
        samples: List<Sample> = emptyList()
    ): HealthEstimate {
        val charging = sessions.filter {
            it.gained >= 20 && it.chargeMah > 0f &&
                isSaneCapacity(it.chargeMah * 100f / it.gained, designMah)
        }.map {
            HealthCandidate(
                capacityMah = tempCorrectedCapacity(
                    it.chargeMah * 100f / it.gained, it.peakTempC),
                weight = it.gained.toFloat(),
                source = "Charging", spanPercent = it.gained,
                endMs = it.end
            )
        }
        val all = filterSuspectCandidates(
            charging + dischargeHealthCandidates(samples, designMah) +
                fullChargeCandidates(samples, designMah),
            designMah
        )
        // Recent evidence decides; older points still feed the trend.
        val used = all.sortedByDescending { it.endMs }.take(12)
        val points = all.map { it.endMs to it.capacityMah }
            .sortedBy { it.first }
        val chargingUsed = used.filter { it.source == "Charging" }
        val estimated = if (used.size >= 2)
            weightedCapacityQuantile(used, 0.5f) else null
        val totalSpan = used.sumOf { it.spanPercent }
        var rangeLow: Float? = null
        var rangeHigh: Float? = null
        var spreadPercent = Float.MAX_VALUE
        if (estimated != null && designMah > 0) {
            val q25 = weightedCapacityQuantile(used, 0.25f) ?: estimated
            val q75 = weightedCapacityQuantile(used, 0.75f) ?: estimated
            spreadPercent = (q75 - q25) * 100f / designMah
            val centre = healthPercent(estimated, designMah)
            val pad = when {
                used.size >= 5 -> 1f
                used.size >= 3 -> 1.5f
                else -> 2.5f
            }
            // Same 130 bound as healthPercent (v0.4.13): the old
            // 110 clamp made an agreeing 120% centre show a
            // 110-110% range that did not contain it.
            rangeLow = minOf(
                healthPercent(q25, designMah), centre - pad
            ).coerceIn(0f, 130f)
            rangeHigh = maxOf(
                healthPercent(q75, designMah), centre + pad
            ).coerceIn(0f, 130f)
        }
        val confidence = when {
            estimated == null -> "Learning"
            used.size >= 5 && totalSpan >= 300 &&
                spreadPercent <= 6f -> "Verified"
            else -> "Estimated"
        }
        return HealthEstimate(
            estimatedMah = estimated,
            validSessions = chargingUsed.size,
            totalPercentCharged = chargingUsed.sumOf { it.spanPercent },
            totalMahCharged = sessions.filter { sess ->
                chargingUsed.any { it.endMs == sess.end }
            }.sumOf { it.chargeMah.toDouble() }.toFloat(),
            points = points,
            sourceCount = used.size,
            chargingSources = chargingUsed.size,
            dischargeSources = used.count { it.source == "Discharge" },
            fullChargeSources =
                used.count { it.source == "Full-charge counter" },
            confidenceLabel = confidence,
            rangeLowPercent = rangeLow,
            rangeHighPercent = rangeHigh,
            voltageCheckLabel = voltageCrossCheck(samples).label,
            totalSpanPercent = totalSpan
        )
    }

    /** Linear regression slope/intercept for (x,y) points; null if degenerate. */
    fun trendLine(points: List<Pair<Long, Float>>): Pair<Double, Double>? {
        if (points.size < 2) return null
        val x0 = points.first().first.toDouble()
        val xs = points.map { (it.first - x0) / 86400000.0 } // days
        val ys = points.map { it.second.toDouble() }
        val mx = xs.average(); val my = ys.average()
        var num = 0.0; var den = 0.0
        for (i in xs.indices) { num += (xs[i] - mx) * (ys[i] - my); den += (xs[i] - mx) * (xs[i] - mx) }
        if (den == 0.0) return null
        val slope = num / den
        return slope to (my - slope * mx)
    }

    /** Last time battery was full: session ending >=99% or a 100% sample. */
    fun lastFullChargeMs(sessions: List<Session>, samples: List<Sample>): Long? {
        val fromSessions = sessions.filter { it.endLevel >= 99 }.maxOfOrNull { it.end }
        val fromSamples = samples.filter { it.level >= 100 }.maxOfOrNull { it.t }
        return listOfNotNull(fromSessions, fromSamples).maxOrNull()
    }

    // ---- Live current / voltage normalization (v0.2.1 phone-test fix) ----
    // ColorOS and some OEMs report CURRENT_NOW in mA instead of the
    // documented uA, or return 0 / Integer.MIN_VALUE. Dividing an mA
    // value by 1000 gave 0 mA on Dravion's OPPO, so magnitude decides units.

    /**
     * Normalize a raw current reading to signed mA (+ charging, - discharging).
     * Units by magnitude: |raw| > 10000 is uA (documented; 15000 uA = 15 mA),
     * |raw| <= 10000 is mA (ColorOS-style reporters; a phone battery never
     * legitimately exceeds ~10 A, so the ranges only overlap in theory).
     *
     * Exact +/-1000 is ambiguous: OPPO PLG110 returns -1000 uA as an
     * unavailable sentinel while charging, but a genuine 1000 mA reading
     * must not be rejected. When a charge-counter delta estimate exists and
     * contradicts 1000 mA by >250 mA, treat it as the sentinel (null, so
     * the fallback chain uses the delta). Otherwise accept 1000 mA.
     */
    fun normalizeCurrentMa(
        raw: Int?, charging: Boolean, counterDeltaMa: Int? = null
    ): Int? {
        if (raw == null || raw == Int.MIN_VALUE || raw == 0) return null
        if (raw == 1000 || raw == -1000) {
            if (counterDeltaMa != null &&
                kotlin.math.abs(kotlin.math.abs(counterDeltaMa) - 1000) > 250
            ) return null
            return if (charging) 1000 else -1000
        }
        val mag = kotlin.math.abs(raw.toLong())
        val ma = if (mag > 10000) (mag / 1000).toInt() else mag.toInt() // uA vs mA units
        if (ma <= 0 || ma > 20000) return null
        return if (charging) ma else -ma
    }

    /** Normalize a raw voltage reading to mV (handles V and uV reporters). */
    fun normalizeVoltageMv(raw: Int?): Int {
        if (raw == null || raw == Int.MIN_VALUE || raw <= 0) return 0
        return when {
            raw < 100 -> raw * 1000           // whole volts (OPPO returns 3 or 4)
            raw > 20000 -> raw / 1000        // microvolts
            else -> raw                      // millivolts (documented)
        }
    }

    /** Estimate current from charge-counter (uAh) change over time. */
    fun estimateCurrentMaFromChargeDelta(
        prevUah: Int?, nowUah: Int?, dtMs: Long, charging: Boolean
    ): Int? {
        if (prevUah == null || nowUah == null || dtMs < 3000 || dtMs > 600000) return null
        val deltaUah = nowUah.toLong() - prevUah.toLong()
        if (deltaUah == 0L) return null
        val ma = (kotlin.math.abs(deltaUah) * 3600000L / dtMs / 1000L).toInt()
        if (ma <= 0 || ma > 20000) return null
        return if (charging) ma else -ma
    }

    /** Estimate current from energy-counter (nWh) change over time. */
    fun estimateCurrentMaFromEnergyDelta(
        prevNwh: Long?, nowNwh: Long?, dtMs: Long, voltageMv: Int, charging: Boolean
    ): Int? {
        if (prevNwh == null || nowNwh == null || dtMs < 3000 || dtMs > 600000) return null
        if (voltageMv <= 0) return null
        val deltaNwh = kotlin.math.abs(nowNwh - prevNwh)
        if (deltaNwh == 0L) return null
        val watts = deltaNwh.toDouble() * 3600000.0 / dtMs / 1_000_000_000.0
        val ma = (watts * 1000.0 / (voltageMv / 1000.0)).toInt()
        if (ma <= 0 || ma > 20000) return null
        return if (charging) ma else -ma
    }

    data class CurrentPick(val ma: Int?, val source: String)

    /** Fallback chain: CURRENT_NOW, CURRENT_AVERAGE, charge delta, energy delta, Shizuku. */
    fun pickCurrent(
        nowRaw: Int?, averageRaw: Int?, chargeDeltaMa: Int?,
        energyDeltaMa: Int?, shizukuMa: Int?, charging: Boolean
    ): CurrentPick {
        normalizeCurrentMa(nowRaw, charging, chargeDeltaMa)
            ?.let { return CurrentPick(it, "device sensor") }
        normalizeCurrentMa(averageRaw, charging, chargeDeltaMa)
            ?.let { return CurrentPick(it, "device average") }
        chargeDeltaMa?.let { return CurrentPick(it, "estimated from charge counter") }
        energyDeltaMa?.let { return CurrentPick(it, "estimated from energy counter") }
        shizukuMa?.let { return CurrentPick(it, "Shizuku") }
        return CurrentPick(null, "not reported by device")
    }

    /** Parse current/voltage from `dumpsys batteryproperties` text. Returns (mA, mV). */
    fun parseBatteryProperties(text: String, charging: Boolean): Pair<Int?, Int> {
        fun find(vararg keys: String): Int? {
            for (key in keys) {
                val m = Regex(
                    Regex.escape(key) + "\\s*[:=]\\s*(-?[0-9]+)",
                    RegexOption.IGNORE_CASE
                ).find(text)
                if (m != null) return m.groupValues[1].toIntOrNull()
            }
            return null
        }
        val current = normalizeCurrentMa(
            find("batteryCurrentNow", "current now", "currentNow", "batteryCurrentAverage"),
            charging
        )
        val voltage = normalizeVoltageMv(find("batteryVoltage", "voltage"))
        return current to voltage
    }

    fun formatWakeTime(hour24: Int, minute: Int): String {
        val h = hour24.coerceIn(0, 23); val m = minute.coerceIn(0, 59)
        val ampm = if (h < 12) "AM" else "PM"
        val h12 = if (h % 12 == 0) 12 else h % 12
        return "%d:%02d %s".format(h12, m, ampm)
    }

    // ---- Shizuku dumpsys parsing (read-only extras) ----

    /** Parse `dumpsys battery` (+ batteryproperties) "key: value" lines. */
    fun parseDumpsysBattery(text: String): Map<String, String> {
        val wanted = listOf(
            "AC powered", "USB powered", "Wireless powered",
            "Max charging current", "Max charging voltage",
            "Charge counter", "status", "health", "present",
            "level", "scale", "voltage", "temperature", "technology",
            "cycle count", "Cycle count", "Battery cycle count"
        )
        val out = linkedMapOf<String, String>()
        for (line in text.lineSequence()) {
            val trimmed = line.trim()
            val idx = trimmed.indexOf(':')
            if (idx <= 0) continue
            val key = trimmed.substring(0, idx).trim()
            val value = trimmed.substring(idx + 1).trim()
            if (key in wanted && value.isNotEmpty() && key !in out) {
                out[key] = value
            }
        }
        return out
    }

    /**
     * Parse the "Estimated power use (mAh)" section of `dumpsys batterystats`.
     * Returns (label, mAh) sorted descending, capacity/computed lines excluded.
     */
    fun parsePowerUse(text: String): List<Pair<String, Float>> {
        val out = mutableListOf<Pair<String, Float>>()
        var inSection = false
        for (line in text.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.startsWith("Estimated power use")) {
                inSection = true
                continue
            }
            if (!inSection) continue
            if (trimmed.isEmpty()) {
                if (out.isNotEmpty()) break else continue
            }
            if (trimmed.startsWith("Capacity:") || trimmed.startsWith("Computed drain")) {
                continue
            }
            // Lines look like: "Screen: 456" or "com.example.app: 123 ( ... )"
            // or "Uid u0a123: 45.6 ( fg: ... )"
            val match = Regex("""^(.+?):\s*([0-9]+(?:\.[0-9]+)?)\b""").find(trimmed)
                ?: continue
            val label = match.groupValues[1].trim()
            val mah = match.groupValues[2].toFloatOrNull() ?: continue
            if (label.length in 1..60 && mah > 0f) out.add(label to mah)
            if (out.size >= 40) break
        }
        return out.sortedByDescending { it.second }
    }

    /** Parse time summary lines from `dumpsys batterystats`. */
    fun parseBatterystatsTimes(text: String): Map<String, String> {
        val wanted = listOf(
            "Time on battery", "Screen on", "Screen off",
            "Total run time", "Battery time remaining", "Charge time remaining"
        )
        val out = linkedMapOf<String, String>()
        for (line in text.lineSequence()) {
            val trimmed = line.trim()
            for (key in wanted) {
                if (trimmed.startsWith("$key:") && key !in out) {
                    out[key] = trimmed.substring(key.length + 1).trim()
                }
            }
        }
        return out
    }

    // ---- v0.3.0 ----

    data class PowerStats(
        val peakChargingW: Float?, val avgChargingW: Float?,
        val peakDischargingW: Float?, val avgDischargingW: Float?,
        val readings: Int
    )

    /** Peak/average power from samples that actually reported watts (> 0). */
    fun powerStats(samples: List<Sample>): PowerStats {
        val charging = samples.filter { it.charging && it.watts > 0f }.map { it.watts }
        val discharging = samples.filter { !it.charging && it.watts > 0f }.map { it.watts }
        fun avg(v: List<Float>) = if (v.isEmpty()) null else v.average().toFloat()
        return PowerStats(
            charging.maxOrNull(), avg(charging),
            discharging.maxOrNull(), avg(discharging),
            charging.size + discharging.size
        )
    }

    data class HeatStatus(val level: Int, val label: String, val advice: String)

    /** level 0 normal, 1 warm, 2 hot, 3 overheating. Thresholds 35/40/45 C. */
    fun heatStatus(tempC: Float): HeatStatus = when {
        tempC >= 45f -> HeatStatus(
            3, "Overheating",
            "Battery is very hot. Stop charging, move to a cool place, close heavy apps."
        )
        tempC >= 40f -> HeatStatus(
            2, "Hot",
            "Battery is hot. Charging will slow down; avoid gaming while charging."
        )
        tempC >= 35f -> HeatStatus(
            1, "Warm", "Slightly warm — normal during fast charging or gaming."
        )
        else -> HeatStatus(0, "Normal", "Temperature is in the healthy range.")
    }

    data class DeepSleep(
        val observedMs: Long, val screenOffMs: Long,
        val screenOffPercent: Int, val longestStretchMs: Long,
        val verdict: String
    )

    /**
     * Deep sleep = screen-off share of observed discharging time in the last
     * 24h. Gaps over 30 min are not counted (app may have been killed), the
     * same honesty rule as drainStats.
     */
    fun deepSleep(samples: List<Sample>, nowMs: Long): DeepSleep {
        val windowStart = nowMs - 24 * 3600 * 1000L
        val sorted = samples.filter { it.t >= windowStart && it.t <= nowMs }
            .sortedBy { it.t }
        var observed = 0L; var off = 0L
        var stretch = 0L; var longest = 0L
        for (i in 0 until sorted.size - 1) {
            val a = sorted[i]; val b = sorted[i + 1]
            val dt = b.t - a.t
            if (a.charging || b.charging || dt <= 0 || dt > 30 * 60 * 1000L) {
                stretch = 0L
                continue
            }
            observed += dt
            if (!a.screenOn) {
                off += dt
                stretch += dt
                if (stretch > longest) longest = stretch
            } else {
                stretch = 0L
            }
        }
        val pct = if (observed > 0) (off * 100 / observed).toInt() else 0
        val verdict = when {
            observed < 3600000L -> "Not enough data yet — needs a few hours off charger."
            pct >= 70 -> "Sleeping well. Background drain should stay low."
            pct >= 45 -> "Fair sleep. Some wake-ups are eating standby time."
            else -> "Poor sleep. Check Vampire apps in Smart for background drain."
        }
        return DeepSleep(observed, off, pct, longest, verdict)
    }

    /** Plain-text battery report for the Android share sheet. */
    fun reportText(
        level: Int, stateLabel: String, tempC: Float, watts: Float,
        healthPercent: Float?, designMah: Int, estimatedMah: Float?,
        cycles: Float?, activePerHour: Float?, idlePerHour: Float?,
        deepSleepPercent: Int?, versionName: String
    ): String {
        fun pct(v: Float?) = v?.let { "%.0f%%".format(it) } ?: "not enough data yet"
        fun rate(v: Float?) = v?.let { "%.1f %%/h".format(it) } ?: "not enough data yet"
        val lines = mutableListOf(
            "MiraVolt battery report (v$versionName)",
            "Level: $level% ($stateLabel)",
            "Temperature: ${"%.1f".format(tempC)} C (${heatStatus(tempC).label})"
        )
        if (watts > 0f) lines.add("Power now: ${"%.1f".format(watts)} W")
        lines.add("Battery health: ${pct(healthPercent)}")
        if (designMah > 0) lines.add(
            "Capacity: ${estimatedMah?.let { "%.0f".format(it) } ?: "?"} / $designMah mAh (estimated / design)"
        )
        lines.add("Charge cycles (est.): ${cycles?.let { "%.1f".format(it) } ?: "not enough data yet"}")
        lines.add("Active drain: ${rate(activePerHour)}")
        lines.add("Idle drain: ${rate(idlePerHour)}")
        lines.add(
            "Deep sleep (24h): ${deepSleepPercent?.let { "$it% screen-off" } ?: "not enough data yet"}"
        )
        lines.add("Measured on-device by MiraVolt. Estimates, not lab values.")
        return lines.joinToString("\n")
    }

    // ---- v0.3.2 rich notification + precise level ----

    /**
     * Precise level % from remaining charge counter / capacity.
     * Capacity should be estimated actual capacity when known, else design.
     * Null when counter/capacity missing or result disagrees wildly with the
     * system level (counter semantics vary by OEM) — never fake precision.
     */
    fun precisePercent(
        counterMah: Int?, capacityMah: Int, level: Int, designMah: Int = 0
    ): Float? {
        if (counterMah == null || counterMah <= 0) return null
        fun attempt(capacity: Int): Float? {
            if (capacity !in 500..20000) return null
            val pct = counterMah * 100f / capacity
            if (!pct.isFinite() || pct < 0f || pct > 105f) return null
            if (kotlin.math.abs(pct - level) > 15f) return null
            return pct.coerceIn(0f, 100f)
        }
        // An estimated capacity far below design is unreliable (bad health
        // session): go straight to design capacity. Otherwise fall back
        // to design when the estimate hides a perfectly good counter
        // reading (5611 mAh at 80% showed "Not available", v0.3.3 bug).
        if (designMah in 500..20000 && capacityMah < designMah * 0.6f) {
            return attempt(designMah)
        }
        return attempt(capacityMah)
            ?: if (designMah != capacityMah) attempt(designMah) else null
    }

    data class PeriodStats(
        val durationMs: Long,
        val screenOnMs: Long, val screenOffMs: Long,
        val screenOnMah: Float?, val screenOffMah: Float?,
        val screenOnPercent: Float?, val screenOffPercent: Float?,
        val totalMah: Float?, val totalPercent: Float?,
        // v0.4.36 not-observed bucket: sample gaps >30m. Its
        // drain is real (counts in total) but its screen state
        // is unknown, so it never feeds a screen on/off %/h.
        val unknownMs: Long = 0L,
        val unknownMah: Float? = null,
        val unknownPercent: Float? = null
    )

    /** Where a period start came from (v0.4.37). The label shown
     *  to the user and written to the diagnostics log comes from
     *  this, so "since unplug" is only claimed when it is true. */
    enum class PeriodSource {
        EVENT, HISTORY_TRANSITION, HISTORY_CONTINUOUS, FALLBACK
    }

    data class PeriodResolution(
        val startMs: Long,
        val source: PeriodSource,
        // True only when the start is the real plug/unplug moment
        // (recorded event, or a transition observed between two
        // close samples). Derived/continuous/fallback starts are
        // honest "recorded" windows, not unplug times.
        val exactStartKnown: Boolean
    ) {
        fun windowLabel(charging: Boolean): String = when {
            exactStartKnown && charging -> "since plug-in"
            exactStartKnown -> "since unplug"
            else -> "recorded"
        }

        fun sourceLabel(charging: Boolean): String = when (source) {
            PeriodSource.EVENT ->
                if (charging) "plug-in event" else "unplug event"
            PeriodSource.HISTORY_TRANSITION -> "derived from history"
            PeriodSource.HISTORY_CONTINUOUS ->
                "derived from history (start not recorded)"
            PeriodSource.FALLBACK -> "fallback (no history)"
        }
    }

    /**
     * Resolve the current charge/discharge period start from the
     * stored start AND history (v0.4.37 screenshot bug: fresh
     * notification, Used 0.0% in 0s since unplug after long
     * unplugged use — a missed unplug while the service was dead
     * made the first wake sample rewrite the period start to
     * "now"; one status-flicker sample or a 2% gauge bounce did
     * the same through the old derivation).
     *
     * Rules:
     * - A real opposite run (2+ samples, or level/counter movement
     *   proving a charge/discharge) is a boundary; a single
     *   flicker/blip sample with no gain is ignored, so the
     *   period survives it.
     * - A missed charge seen only as level rising against the
     *   period needs counter confirmation or a slow rise; a quick
     *   2% recalibration bounce with a flat/falling counter does
     *   not reset the period.
     * - Stored start inside the transition gap (recorded at the
     *   flip) is the exact event and wins. Stored start after
     *   current-state samples already exist, with samples
     *   continuous across it, is a reset-in-the-middle and loses
     *   to the derived start — an already-reset period repairs
     *   itself from history. Service restart, process kill and
     *   install-over keep stored start + history, so the period
     *   is identical after them.
     * - No transition in history: the oldest continuous
     *   current-state sample, labelled "recorded" because the
     *   real unplug time is not known. No history at all:
     *   fallback to now, also "recorded" — 0s only when there is
     *   genuinely nothing recorded yet.
     * [storedExactEvent] marks a stored start the user/event
     * explicitly set (Reset battery stats, plug/unplug receiver);
     * it wins over derivation.
     */
    fun resolvePeriod(
        samples: List<Sample>, charging: Boolean, nowMs: Long,
        storedStart: Long, storedExactEvent: Boolean = false
    ): PeriodResolution {
        val now = max(1L, nowMs)
        val sorted = samples.filter { it.t in 1..now }
            .sortedBy { it.t }
        val storedValid = storedStart in 1..now
        if (storedExactEvent && storedValid) return PeriodResolution(
            storedStart, PeriodSource.EVENT, true
        )

        data class Boundary(
            val derivedStart: Long, val gapStart: Long,
            val firstCurrentT: Long?, val exactDerived: Boolean
        )
        val boundaries = mutableListOf<Boundary>()
        val realOppositeIdx = mutableSetOf<Int>()

        // Opposite runs: real only with corroboration.
        var i = 0
        while (i < sorted.size) {
            if (sorted[i].periodSide == charging) { i++; continue }
            var j = i
            while (j + 1 < sorted.size &&
                sorted[j + 1].periodSide != charging) j++
            val run = sorted.subList(i, j + 1)
            val prev = sorted.getOrNull(i - 1)
            val next = sorted.getOrNull(j + 1)
            // Movement in the opposite direction across the run:
            // level gain while charging (discharge period), level
            // drop while discharging (charge period).
            val levelMove = if (!charging) {
                val peak = run.maxOf { it.level }
                peak - (prev?.level ?: run.first().level)
            } else {
                (prev?.level ?: run.first().level) -
                    run.minOf { it.level }
            }
            val prevCounter = prev?.chargeMah
            val runCounters = run.mapNotNull { it.chargeMah }
            val counterKnown = prevCounter != null &&
                runCounters.isNotEmpty()
            val counterMove = if (counterKnown) {
                if (!charging) runCounters.max() - prevCounter!!
                else prevCounter!! - runCounters.min()
            } else 0
            // Counter evidence contradicting a charge (flat or
            // falling counter while level claims +2) means gauge
            // bounce / status flicker, not a charge (Chowkidar
            // v0.4.37 attacks). A long opposite run still counts:
            // hours at full battery have flat level and counter.
            val runSpan = run.last().t - run.first().t
            val sustained = next != null && prev != null &&
                (if (!charging) next.level - prev.level
                 else prev.level - next.level) >= 2
            // Opposite run at the head of history (no sample
            // before it): a level/counter drop or a long gap to
            // the first current sample proves the flip happened
            // in between, even from one charging sample — else a
            // stored reset at wake reads 0s again (Chowkidar
            // round 2). Exact moment unknown: recorded label.
            val headDrop = if (prev == null && next != null) {
                val lvl = if (!charging)
                    run.last().level - next.level
                else next.level - run.last().level
                val ctr = if (run.last().chargeMah != null &&
                    next.chargeMah != null)
                    if (!charging)
                        run.last().chargeMah!! - next.chargeMah!!
                    else next.chargeMah!! - run.last().chargeMah!!
                else 0
                lvl >= 2 || ctr >= 75 ||
                    next.t - run.last().t > OBSERVED_SEGMENT_MAX_MS
            } else false
            val real = counterMove >= 75 || headDrop ||
                (run.size >= 2 && runSpan >= 15 * 60 * 1000L) ||
                (levelMove >= 2 && (!counterKnown ||
                    counterMove > 0) &&
                    (run.size >= 2 || sustained)) ||
                (run.size >= 2 && runSpan >= 5 * 60 * 1000L &&
                    levelMove >= 1 &&
                    (!counterKnown || counterMove > 0))
            if (real) {
                for (k in i..j) realOppositeIdx.add(k)
                val gap = if (next != null) next.t - run.last().t
                    else Long.MAX_VALUE
                boundaries.add(
                    if (next != null && gap <= OBSERVED_SEGMENT_MAX_MS &&
                        (prev != null || run.size >= 2))
                        Boundary(next.t, run.last().t, next.t, true)
                    else if (next != null &&
                        gap <= OBSERVED_SEGMENT_MAX_MS)
                        Boundary(next.t, run.last().t, next.t, false)
                    else
                        // Flip inside a long unobserved gap (or not
                        // sampled yet): start at the last opposite
                        // sample so the gap reads "Not observed",
                        // never a fake 0s since unplug.
                        Boundary(run.last().t, run.last().t, next?.t, false)
                )
            }
            i = j + 1
        }

        // Missed opposite movement inside current-state samples
        // (charge never sampled as charging: plugged-not-charging
        // status lag). Cumulative against-direction level move.
        var extreme: Sample? = null
        var prevCurrent: Sample? = null
        for (idx in sorted.indices) {
            val smp = sorted[idx]
            if (idx in realOppositeIdx) { extreme = null; continue }
            if (smp.periodSide != charging) continue // flicker
            val ex = extreme
            if (ex == null) {
                extreme = smp
            } else {
                val against = if (charging) ex.level - smp.level
                    else smp.level - ex.level
                if (against >= 2) {
                    val counterMove = if (ex.chargeMah != null &&
                        smp.chargeMah != null)
                        if (charging) ex.chargeMah - smp.chargeMah
                        else smp.chargeMah - ex.chargeMah
                    else null
                    // Counter present: only its own movement
                    // confirms; a flat/falling counter makes even
                    // a 4% jump a gauge bounce. Counter absent:
                    // slow rise, or a jump too big for a bounce.
                    val confirmed =
                        (counterMove != null && counterMove >= 75) ||
                        (counterMove == null &&
                            (smp.t - ex.t >= 10 * 60 * 1000L ||
                                against >= 10))
                    if (confirmed) {
                        boundaries.add(Boundary(
                            smp.t, prevCurrent?.t ?: ex.t, smp.t, false
                        ))
                        extreme = smp
                    }
                    // Unconfirmed quick bounce: keep the old
                    // extreme; a later real charge still confirms
                    // against it via the counter.
                } else {
                    extreme = if (charging) {
                        if (smp.level > ex.level) smp else ex
                    } else {
                        if (smp.level < ex.level) smp else ex
                    }
                }
            }
            prevCurrent = smp
        }

        val currentSamples = sorted.filter { it.periodSide == charging }

        // Stored start with current-state samples continuous
        // across it cannot be a genuine flip (the phone was in
        // this state right through it): it is a reset. A gap or
        // a level/counter rise across it can be a real event.
        fun storedLooksLikeEvent(): Boolean {
            if (!storedValid) return false
            val before = currentSamples.lastOrNull { it.t < storedStart }
                ?: return true
            if (storedStart - before.t > OBSERVED_SEGMENT_MAX_MS) {
                // Long gap before the stored start: a genuine
                // event recorded by the plug receiver and a
                // wake-up reset look alike, unless the level
                // proves a charge happened in the gap.
                val after = currentSamples.firstOrNull {
                    it.t >= storedStart }
                if (after == null) return false
                val levelRise = if (charging)
                    before.level - after.level
                else after.level - before.level
                val counterRise = if (before.chargeMah != null &&
                    after.chargeMah != null)
                    if (charging) before.chargeMah - after.chargeMah
                    else after.chargeMah - before.chargeMah
                else 0
                return levelRise >= 2 || counterRise >= 75
            }
            val after = currentSamples.firstOrNull { it.t >= storedStart }
                ?: return false
            val levelRise = if (charging) before.level - after.level
            else after.level - before.level
            val counterRise = if (before.chargeMah != null &&
                after.chargeMah != null)
                if (charging) before.chargeMah - after.chargeMah
                else after.chargeMah - before.chargeMah
            else 0
            return levelRise >= 2 || counterRise >= 75
        }

        val boundary = boundaries.maxByOrNull { it.derivedStart }
        if (boundary != null) {
            if (storedValid && storedStart > boundary.gapStart) {
                val firstCurrent = boundary.firstCurrentT
                val inGap = firstCurrent == null ||
                    storedStart < firstCurrent ||
                    (storedStart == firstCurrent &&
                        boundary.exactDerived)
                if (inGap || (firstCurrent != null &&
                        storedStart > firstCurrent &&
                        storedLooksLikeEvent())) {
                    return PeriodResolution(
                        storedStart, PeriodSource.EVENT, true
                    )
                }
            }
            return PeriodResolution(
                boundary.derivedStart.coerceIn(1, now),
                PeriodSource.HISTORY_TRANSITION,
                boundary.exactDerived
            )
        }

        if (currentSamples.isEmpty()) {
            if (storedValid &&
                (sorted.isEmpty() || storedStart > sorted.last().t)
            ) return PeriodResolution(
                storedStart, PeriodSource.EVENT, true
            )
            return PeriodResolution(
                sorted.lastOrNull()?.t ?: now,
                PeriodSource.FALLBACK, false
            )
        }
        val continuousStart = currentSamples.first().t
        if (storedValid && storedStart < continuousStart) {
            // Recorded event before the first kept sample: the
            // period predates history, stored start stands
            // (restart / install-over / pruned history).
            return PeriodResolution(
                storedStart, PeriodSource.EVENT, true
            )
        }
        if (storedValid && storedStart == continuousStart) {
            // Start equals the first sample with no exact-event
            // marker: numbers stand, but the unplug moment itself
            // was not recorded, so the label stays "recorded".
            return PeriodResolution(
                storedStart, PeriodSource.HISTORY_CONTINUOUS, false
            )
        }
        if (storedValid && storedLooksLikeEvent()) {
            return PeriodResolution(
                storedStart, PeriodSource.EVENT, true
            )
        }
        return PeriodResolution(
            continuousStart, PeriodSource.HISTORY_CONTINUOUS, false
        )
    }

    /**
     * Start of the current charge/discharge period. Kept for
     * existing callers; [resolvePeriod] also reports the source.
     */
    fun currentPeriodStart(
        samples: List<Sample>, charging: Boolean, nowMs: Long,
        storedStart: Long
    ): Long = resolvePeriod(samples, charging, nowMs, storedStart).startMs

    /**
     * Screen on/off split for the current charge/discharge period.
     * mAh from charge-counter deltas per segment (attributed to the screen
     * state at segment start); % from mAh/capacity, else level deltas.
     * Screen-on gaps capped at 30 min (unobserved time is not claimed);
     * screen-off is the remainder of the period.
     */
    fun periodStats(
        samples: List<Sample>, startMs: Long, nowMs: Long,
        charging: Boolean, capacityMah: Int
    ): PeriodStats {
        val rawSorted = samples.filter { it.t in startMs..nowMs }
            .sortedBy { it.t }
        // Splice out a short no-gain opposite-side run flanked
        // by current-side samples (status flicker, one or more
        // samples): counting segments into/out of it credits
        // the bounce on the way down but never on the way up,
        // inflating Used by the bounce size (Chowkidar rounds
        // 2-3). The spliced segment reconciles level and
        // counter across the flicker. A run with real counter
        // gain or a long span is a real charge and stays.
        val splicedIdx = mutableSetOf<Int>()
        var ri = 0
        while (ri < rawSorted.size) {
            if (rawSorted[ri].periodSide == charging) { ri++; continue }
            var rj = ri
            while (rj + 1 < rawSorted.size &&
                rawSorted[rj + 1].periodSide != charging) rj++
            val prevS = rawSorted.getOrNull(ri - 1)
            val nextS = rawSorted.getOrNull(rj + 1)
            if (prevS?.periodSide == charging &&
                nextS?.periodSide == charging) {
                val runSpan = rawSorted[rj].t - rawSorted[ri].t
                val counters = (ri..rj).mapNotNull {
                    rawSorted[it].chargeMah }
                val counterGain = if (prevS.chargeMah != null &&
                    counters.isNotEmpty())
                    if (!charging) counters.max() - prevS.chargeMah!!
                    else prevS.chargeMah!! - counters.min()
                else 0
                if (runSpan < 15 * 60 * 1000L && counterGain < 75) {
                    for (k in ri..rj) splicedIdx.add(k)
                }
            }
            ri = rj + 1
        }
        val sorted = rawSorted.filterIndexed { idx, _ ->
            idx !in splicedIdx
        }
        var onMs = 0L; var offMs = 0L
        var onMah = 0f; var offMah = 0f; var unknownMah = 0f
        var mahSeen = false
        var onPctLevel = 0f; var offPctLevel = 0f
        var unknownPctLevel = 0f
        var onDroppedPct = 0f; var offDroppedPct = 0f
        var unknownDroppedPct = 0f
        // Counter-implied % of sane segments (v0.4.15 hole 2):
        // capacity unknown, % came from level only while mAh
        // came from the counter, so a flat level with a sane
        // 75 mAh drop read "0.0% (75 mAh)".
        var onCounterPct = 0f; var offCounterPct = 0f
        var unknownCounterPct = 0f
        // One guard/% reference for the whole period (v0.4.15):
        // deriving it per segment let a counter reset distort
        // the next segment's reference (4000 mAh at 79% implied
        // a 5063 mAh battery, so a sane 75 mAh read 1.48%).
        // Earliest derivable counter/level pair wins.
        // Only this period's own samples may set the reference
        // (v0.4.16 stale-sample poison), and the earliest one
        // alone is not trusted (v0.4.17 own-first glitch):
        // robustReferenceMah votes across own-state samples.
        val periodReference = if (capacityMah in 500..20000) capacityMah
            else robustReferenceMah(sorted, charging)
        for (i in 0 until sorted.size - 1) {
            val a = sorted[i]; val b = sorted[i + 1]
            val dt = b.t - a.t
            if (dt <= 0) continue
            // Both-opposite segment: not this period at all.
            // Mixed segment (transition into/out of the period,
            // e.g. last charging sample to the wake sample after
            // a missed unplug): its net drain is this period's
            // unknown-bucket estimate — skipping it read Used
            // 0.0% after a -8% gap (Chowkidar v0.4.37).
            if (a.periodSide != charging &&
                b.periodSide != charging) continue
            val mixed = a.periodSide != charging ||
                b.periodSide != charging
            // v0.4.36: >30m gap = not observed. Its time and
            // drain go to the unknown bucket, not screen-off.
            val observed = dt <= OBSERVED_SEGMENT_MAX_MS && !mixed
            if (observed) {
                if (a.screenOn) onMs += dt else offMs += dt
            }
            val levelDelta = if (charging) b.level - a.level
                else a.level - b.level
            // Shared glitch guard (v0.4.11): one counter reset must
            // not inflate Used/screen-split % and %/h. A dropped
            // segment falls back to level % (mahSeen stays honest).
            var counterPctDelta: Float? = null
            val mahDelta = if (a.chargeMah != null && b.chargeMah != null) {
                val d = if (charging) b.chargeMah - a.chargeMah
                    else a.chargeMah - b.chargeMah
                // Wrong-direction counter (reset) and stuck counter
                // (barely moves while level moved 2%+) are glitches
                // too (v0.4.12): counting them as 0 erased the
                // segment's real drain from Used. Capacity unknown
                // (v0.4.14): guard against the reference derived
                // from counter/level instead of not guarding at
                // all (a 2000 mAh reset read "2.0% (2075 mAh)");
                // no derivable reference = level-% fallback.
                // No per-segment fallback reference (v0.4.18):
                // with no derivable reference it was always
                // null anyway, and with two disagreeing
                // samples it resurrected the segment start's
                // arbitrary side of the disagreement.
                val reference = periodReference
                val implied = if (reference != null)
                    d * 100f / reference else Float.MAX_VALUE
                if (d < 0 || reference == null ||
                    isCounterGlitch(d.toFloat(), levelDelta, reference) ||
                    (levelDelta >= 2 && implied < levelDelta * 0.35f)
                ) null else {
                    counterPctDelta = implied
                    d.toFloat()
                }
            } else null
            val pctDelta = max(0f, levelDelta.toFloat())
            when {
                !observed -> {
                    unknownPctLevel += pctDelta
                    if (mahDelta != null) {
                        unknownMah += mahDelta
                        unknownCounterPct += counterPctDelta ?: 0f
                        mahSeen = true
                    } else unknownDroppedPct += pctDelta
                }
                a.screenOn -> {
                    onPctLevel += pctDelta
                    if (mahDelta != null) {
                        onMah += mahDelta
                        onCounterPct += counterPctDelta ?: 0f
                        mahSeen = true
                    } else onDroppedPct += pctDelta
                }
                else -> {
                    offPctLevel += pctDelta
                    if (mahDelta != null) {
                        offMah += mahDelta
                        offCounterPct += counterPctDelta ?: 0f
                        mahSeen = true
                    } else offDroppedPct += pctDelta
                }
            }
        }
        val duration = max(0L, nowMs - startMs)
        onMs = min(onMs, duration)
        offMs = min(offMs, max(0L, duration - onMs))
        // Everything not observed (long gaps, head/tail with
        // no samples, opposite-state segments) is unknown.
        val unknownMs = max(0L, duration - onMs - offMs)
        fun pct(
            mah: Float, levelPct: Float, droppedPct: Float,
            counterPct: Float
        ): Float? = when {
            // Sane counter % + level % of dropped/missing segments.
            mahSeen && capacityMah in 500..20000 ->
                mah * 100f / capacityMah + droppedPct
            // Capacity unknown but sane counter segments exist
            // (v0.4.15 hole 2): counter-implied % (against the
            // derived counter/level reference) pairs with the
            // counter mAh; fallback segments keep level %.
            mahSeen -> counterPct + droppedPct
            // No counter evidence: level % answers honestly
            // (v0.4.12; before Used sat on "measuring" forever).
            else -> levelPct
        }
        var onPct = pct(onMah, onPctLevel, onDroppedPct, onCounterPct)
        var offPct = pct(offMah, offPctLevel, offDroppedPct, offCounterPct)
        var unknownPct = pct(
            unknownMah, unknownPctLevel, unknownDroppedPct,
            unknownCounterPct)
        // v0.4.40 level reconciliation (see levelReconcileScale):
        // net level movement across the counted segments is
        // the number the user sees (100 -> 94 = Used 6.0%);
        // a counter total far from it scales percent and mAh
        // splits together, keeping their shares and pairing.
        // The span must include a mixed head/tail segment
        // (Chowkidar round 1): a missed-unplug period starts
        // AT the last opposite-side sample so the gap drain
        // counts in the unknown bucket — spanning own-side
        // samples only scaled that whole gap away (Used 2.0%
        // for a 100 -> 90 period). Both-opposite segments are
        // not counted, so only the single sample beside the
        // own-side run joins the span on each side.
        val firstOwnIdx = sorted.indexOfFirst {
            it.periodSide == charging }
        val lastOwnIdx = sorted.indexOfLast {
            it.periodSide == charging }
        // Gate on the SPAN, not the own-run length (Chowkidar
        // round 2): a single own sample beside an opposite
        // one (missed-unplug wake: stored opposite start +
        // live own sample) still has a counted mixed segment
        // and a real level span to reconcile against. A lone
        // own sample alone spans nothing and stays 0.
        val spanFirst = max(0, firstOwnIdx - 1)
        val spanLast = min(sorted.size - 1, lastOwnIdx + 1)
        val netLevelDelta = if (firstOwnIdx >= 0 &&
            spanLast > spanFirst) {
            val first = sorted[spanFirst].level
            val last = sorted[spanLast].level
            if (charging) last - first else first - last
        } else 0
        val rawTotalPct = (onPct ?: 0f) + (offPct ?: 0f) +
            (unknownPct ?: 0f)
        val reconcile = if (mahSeen)
            levelReconcileScale(rawTotalPct, netLevelDelta) else 1f
        if (reconcile != 1f) {
            onPct = onPct?.times(reconcile)
            offPct = offPct?.times(reconcile)
            unknownPct = unknownPct?.times(reconcile)
        }
        // mAh must pair with % (v0.4.13): fallback segments
        // already add their level % above, so their
        // level-implied mAh joins the mAh split too — before,
        // "Used 4.0% (75 mAh)" paired 4% with only the sane
        // segment's 75 mAh (implied total 300). Capacity
        // unknown cannot imply mAh, so a side with fallback
        // segments is honestly null instead of partial. No
        // counter evidence at all stays null, never invented.
        fun splitMah(mah: Float, droppedPct: Float): Float? = when {
            !mahSeen -> null
            capacityMah in 500..20000 ->
                mah + droppedPct * capacityMah / 100f
            droppedPct > 0f -> null
            else -> mah
        }
        // mAh splits scale with the percent splits (v0.4.40)
        // so Used % and (mAh) stay paired on one basis:
        // 8.4% (585 mAh) at 100->94 becomes 6.0% (418 mAh).
        val onMahTotal = splitMah(onMah, onDroppedPct)
            ?.times(reconcile)
        val offMahTotal = splitMah(offMah, offDroppedPct)
            ?.times(reconcile)
        val unknownMahTotal = splitMah(unknownMah, unknownDroppedPct)
            ?.times(reconcile)
        return PeriodStats(
            durationMs = duration,
            screenOnMs = onMs, screenOffMs = offMs,
            screenOnMah = onMahTotal,
            screenOffMah = offMahTotal,
            screenOnPercent = onPct, screenOffPercent = offPct,
            totalMah = if (onMahTotal != null && offMahTotal != null &&
                unknownMahTotal != null)
                onMahTotal + offMahTotal + unknownMahTotal else null,
            totalPercent = if (onPct != null && offPct != null &&
                unknownPct != null)
                onPct + offPct + unknownPct else null,
            unknownMs = unknownMs,
            unknownMah = unknownMahTotal,
            unknownPercent = unknownPct
        )
    }

    /**
     * Current-period stats, single source (v0.4.35): history in
     * the period plus the live sample as the closing point.
     * Home's Current session card and Drain card's screen-on
     * row both read this, so they can never disagree again
     * (screenshot: Screen on 34m beside Screen-on since
     * unplug 4m — the Drain row used drainStats, which skips
     * segments over 2h and never saw the live sample).
     */
    fun currentPeriodStats(
        history: List<Sample>, current: Sample,
        periodStartMs: Long, capacityMah: Int
    ): PeriodStats {
        val nowMs = current.t
        val samples = history.filter { it.t in periodStartMs..nowMs } +
            current
        return periodStats(
            samples, periodStartMs, nowMs, current.periodSide, capacityMah
        )
    }

    data class SleepSplit(
        val deepSleepMs: Long, val awakeMs: Long,
        // >0: part of the period was not observed, awakeMs is
        // -1 (unknown) instead of a guessed share (v0.4.36).
        val unknownMs: Long = 0L
    )

    /**
     * Deep sleep vs screen-off awake from clock deltas:
     * elapsedRealtime includes deep sleep, uptimeMillis excludes it, so
     * deep = elapsedDelta - uptimeDelta, clamped to screen-off time.
     * Null on invalid deltas (e.g. reboot reset the baselines).
     */
    fun sleepSplit(
        periodMs: Long, screenOnMs: Long,
        elapsedDeltaMs: Long, uptimeDeltaMs: Long,
        unknownMs: Long = 0L
    ): SleepSplit? {
        if (periodMs < 0 || elapsedDeltaMs < 0 || uptimeDeltaMs < 0) return null
        if (uptimeDeltaMs > elapsedDeltaMs + 5000) return null
        val screenOff = max(0L, periodMs - screenOnMs)
        // Deep sleep itself is clock-measured (elapsed-uptime)
        // even across a sample gap; awake screen-off is not,
        // because unknown time may have been screen-on.
        val deep = (elapsedDeltaMs - uptimeDeltaMs).coerceIn(0L, screenOff)
        return if (unknownMs > 0L) SleepSplit(deep, -1L, unknownMs)
        else SleepSplit(deep, screenOff - deep)
    }

    /** Short duration for notification lines: 4s, 9m, 1h 5m, 2d 3h. */
    fun formatDurationShort(ms: Long): String {
        if (ms < 60000) return "${max(0L, ms) / 1000}s"
        return formatDuration(ms)
    }

    /**
     * Percent per hour for a screen on/off split (v0.4.8). Null when the
     * time is zero/too short (<1 min would explode the rate) or the
     * percent is missing/invalid — never a fake or infinite rate.
     */
    fun percentPerHour(percent: Float?, ms: Long): Float? {
        if (percent == null || !percent.isFinite() || percent < 0f) return null
        if (ms < 60000L) return null
        val rate = percent * 3600000f / ms
        return if (rate.isFinite()) rate else null
    }

    /**
     * One screen split value, shared by the notification lines and the
     * in-app current-session card so both read the same. Rate first
     * (v0.4.32, user-approved preview):
     * "7.1%/h • 3h 42m • 26.3% (1912 mAh)". When percentPerHour has
     * no honest rate the line simply starts with the time — no empty
     * slot, no double separator.
     */
    fun screenSplitValue(ms: Long, percent: Float?, mah: Float?): String {
        val pctText = percent?.takeIf { it.isFinite() }
            ?.let { "%.1f%%".format(it) } ?: "—%"
        val mahText = mah?.takeIf { it.isFinite() }
            ?.let { " (${"%.0f".format(it)} mAh)" } ?: ""
        val rateText = percentPerHour(percent, ms)
            ?.let { "${"%.1f".format(it)}%/h • " } ?: ""
        return "$rateText${formatDurationShort(ms)} • $pctText$mahText"
    }

    data class NotifContent(val title: String, val collapsed: String, val lines: List<String>)

    /**
     * Rich monitor notification text (original wording). Charging shows the
     * charged split + speed; discharging shows active/idle drain, used
     * split and deep sleep/awake. Missing data says Measuring, never fake.
     */
    fun richNotification(
        charging: Boolean, level: Int, precisePct: Float?,
        currentMa: Int?, watts: Float, voltageApprox: Boolean, tempC: Float,
        period: PeriodStats,
        activePerHour: Float?, idlePerHour: Float?,
        sleep: SleepSplit?,
        idleEstimated: Boolean = false,
        activeEstimated: Boolean = false,
        showDrain: Boolean = true,
        showScreen: Boolean = true,
        showSleep: Boolean = true,
        // v0.4.37 honest window label from PeriodResolution:
        // "since unplug" only for a known unplug, else "recorded".
        periodLabel: String? = null,
        stateLabel: String? = null
    ): NotifContent {
        val approx = if (voltageApprox) "~" else ""
        val nowPart = when {
            currentMa != null && watts > 0f ->
                "Now: ${kotlin.math.abs(currentMa)} mA ($approx${"%.1f".format(watts)} W)"
            currentMa != null -> "Now: ${kotlin.math.abs(currentMa)} mA"
            else -> "Now: measuring current"
        }
        val title = "$nowPart • ${"%.1f".format(tempC)}°C"
        // v0.4.3: no precise-estimate percent in the notification (it
        // confused vs the phone level); collapsed shows plain level,
        // time left, and the Used/Charged period split instead.
        val state = stateLabel ?: if (charging) "Charging" else "Discharging"
        val periodText = if (charging) {
            val gained = period.totalPercent?.let { "+%.1f%%".format(it) }
            if (gained != null) "Charged $gained in ${formatDurationShort(period.durationMs)}"
            else "Charged measuring"
        } else {
            val used = period.totalPercent?.let { "%.1f%%".format(it) }
            val mah = period.totalMah?.let { " (${"%.0f".format(it)} mAh)" } ?: ""
            if (used != null) "Used $used$mah in ${formatDurationShort(period.durationMs)}"
            else "Used measuring"
        }
        val ratePerHour = if (!charging && period.durationMs >= 60000 &&
            period.totalPercent != null && period.totalPercent > 0f)
            period.totalPercent * 3600000f / period.durationMs else null
        val leftText = timeLeftMinutes(level, ratePerHour)
            ?.let { " • ${formatMinutes(it)} left" } ?: ""
        val collapsed = "$level% • $state$leftText • $periodText"
        fun split(label: String, ms: Long, pct: Float?, mah: Float?): String =
            "$label: ${screenSplitValue(ms, pct, mah)}"
        val lines = mutableListOf<String>()
        if (charging) {
            val gained = period.totalPercent?.let { "+%.1f%%".format(it) } ?: "measuring"
            val mah = period.totalMah?.let { " (${"%.0f".format(it)} mAh)" } ?: ""
            // Rate first on charging lines too (v0.4.32); no rate
            // yet = line starts with the gained percent, clean.
            val speed = if (period.durationMs >= 60000 && period.totalPercent != null)
                "${"%.1f".format(period.totalPercent * 3600000f / period.durationMs)}%/h • "
                else ""
            lines.add("Charged: $speed$gained$mah in ${formatDurationShort(period.durationMs)} ${periodLabel ?: "since plug-in"}")
        } else {
            fun drain(v: Float?) = v?.let { "%.1f%%/h".format(it) } ?: "Measuring"
            val activeText = drain(activePerHour) +
                if (activePerHour != null && activeEstimated) " est." else ""
            val idleText = drain(idlePerHour) +
                if (idlePerHour != null && idleEstimated) " est." else ""
            if (showDrain)
                lines.add("Active drain: $activeText • Idle drain: $idleText")
            val used = period.totalPercent?.let { "%.1f%%".format(it) } ?: "measuring"
            val mah = period.totalMah?.let { " (${"%.0f".format(it)} mAh)" } ?: ""
            // Name the window (v0.4.30): system Battery screen
            // totals are today's, this period is since unplug —
            // without the label the two never look matched.
            lines.add("Used: $used$mah in ${formatDurationShort(period.durationMs)} ${periodLabel ?: "since unplug"}")
        }
        if (showScreen) {
            lines.add(split("Screen on", period.screenOnMs, period.screenOnPercent, period.screenOnMah))
            lines.add(split("Screen off", period.screenOffMs, period.screenOffPercent, period.screenOffMah))
            if (period.unknownMs >= 60000L) {
                // No %/h here: the screen state during the gap
                // is unknown, a rate would be invented.
                val pct = period.unknownPercent?.let {
                    "%.1f%%".format(it) } ?: "—%"
                val mah = period.unknownMah?.let {
                    " (${"%.0f".format(it)} mAh)" } ?: ""
                lines.add(
                    "Not observed: ${formatDurationShort(period.unknownMs)}" +
                        " • $pct$mah (est.)")
            }
        }
        if (!charging && showSleep) {
            if (sleep != null) {
                // Percent is the share of screen-off time (v0.3.5; it was
                // share of the whole period, so 10s awake read "0.3%").
                // Under 5m of screen-off the percent misleads: time only.
                val offMs = period.screenOffMs
                fun share(ms: Long) = if (offMs >= 5 * 60000L)
                    " • ${"%.1f%%".format(ms * 100f / offMs)}" else ""
                if (sleep.unknownMs > 0L) {
                    lines.add("Deep sleep: ${formatDurationShort(sleep.deepSleepMs)} (measured)")
                    lines.add("Awake (screen off): unknown (not observed)")
                } else {
                    lines.add("Deep sleep: ${formatDurationShort(sleep.deepSleepMs)}${share(sleep.deepSleepMs)}")
                    lines.add("Awake (screen off): ${formatDurationShort(sleep.awakeMs)}${share(sleep.awakeMs)}")
                }
            } else {
                lines.add("Deep sleep: Measuring")
            }
        }
        return NotifContent(title, collapsed, lines)
    }

    // ---- v0.3.3 dashboard details ----

    data class DaySummary(
        val usedPercent: Int, val chargedPercent: Int,
        val windowStartMs: Long, val firstSampleMs: Long?,
        val hasData: Boolean
    )

    /**
     * Used vs charged % over the last 24h from stored samples. Each
     * segment's level change is attributed by its sign (gain = charged,
     * loss = used), so plug/unplug flips inside a segment still count
     * honestly as an estimate. Segments longer than 12h are unobserved
     * (app not running) and are not attributed.
     */
    fun last24hSummary(samples: List<Sample>, now: Long): DaySummary {
        val windowStart = now - 24 * 3600 * 1000L
        val sorted = samples.filter { it.t in windowStart..now }.sortedBy { it.t }
        var used = 0; var charged = 0
        for (i in 0 until sorted.size - 1) {
            val a = sorted[i]; val b = sorted[i + 1]
            val dt = b.t - a.t
            if (dt <= 0 || dt > 12 * 3600 * 1000L) continue
            val delta = b.level - a.level
            if (delta > 0) charged += delta else used += -delta
        }
        return DaySummary(
            used, charged, windowStart,
            sorted.firstOrNull()?.t, sorted.size >= 2
        )
    }

    /** Plain quality word for a health %; null when health is unknown. */
    fun healthQuality(healthPct: Float?): String? = when {
        healthPct == null || healthPct <= 0f || !healthPct.isFinite() -> null
        healthPct >= 90f -> "Excellent"
        healthPct >= 80f -> "Good"
        healthPct >= 70f -> "Fair"
        else -> "Poor"
    }

    /** Min/max temperature over the trailing window; null with no samples. */
    fun tempRange(
        samples: List<Sample>, now: Long, windowMs: Long = 24 * 3600 * 1000L
    ): Pair<Float, Float>? {
        val recent = samples.filter { it.t in (now - windowMs)..now }
        if (recent.isEmpty()) return null
        return recent.minOf { it.tempC } to recent.maxOf { it.tempC }
    }

    /**
     * How much to trust the health estimate, in plain words.
     * Verified needs several large sessions; one session is Approximate.
     */
    fun healthConfidence(validSessions: Int, totalPercentCharged: Int): String = when {
        // v0.4.9: a single source never sets health.
        validSessions < 2 -> "Learning"
        validSessions >= 5 && totalPercentCharged >= 300 -> "Verified"
        else -> "Estimated"
    }

    /** Quiet-hours window check; window may wrap past midnight (22 -> 7). */
    fun isQuietHour(hour: Int, startHour: Int, endHour: Int): Boolean {
        val h = ((hour % 24) + 24) % 24
        val s = ((startHour % 24) + 24) % 24
        val e = ((endHour % 24) + 24) % 24
        if (s == e) return false
        return if (s < e) h in s until e else h >= s || h < e
    }

    data class OvernightReport(
        val startMs: Long, val endMs: Long,
        val usedPercent: Int, val chargedPercent: Int,
        val observedMs: Long, val hasData: Boolean
    )

    /**
     * Last completed night (22:00 -> 07:00 local) summary for the
     * morning report. Same sign-attribution as last24hSummary.
     */
    fun overnightReport(samples: List<Sample>, now: Long): OvernightReport {
        val cal = java.util.Calendar.getInstance()
        cal.timeInMillis = now
        cal.set(java.util.Calendar.HOUR_OF_DAY, 7)
        cal.set(java.util.Calendar.MINUTE, 0)
        cal.set(java.util.Calendar.SECOND, 0)
        cal.set(java.util.Calendar.MILLISECOND, 0)
        if (now < cal.timeInMillis) cal.add(java.util.Calendar.DAY_OF_YEAR, -1)
        val end = cal.timeInMillis
        val start = end - 9 * 3600 * 1000L
        val sorted = samples.filter { it.t in start..end }.sortedBy { it.t }
        var used = 0; var charged = 0
        for (i in 0 until sorted.size - 1) {
            val dt = sorted[i + 1].t - sorted[i].t
            if (dt <= 0 || dt > 12 * 3600 * 1000L) continue
            val delta = sorted[i + 1].level - sorted[i].level
            if (delta > 0) charged += delta else used += -delta
        }
        val observed = if (sorted.size >= 2)
            sorted.last().t - sorted.first().t else 0L
        return OvernightReport(start, end, used, charged, observed, sorted.size >= 2)
    }

    /** Recent values for a sparkline; [pick] returns null to skip a sample. */
    fun recentValues(
        samples: List<Sample>, now: Long, windowMs: Long,
        pick: (Sample) -> Float?
    ): List<Float> = samples
        .filter { it.t in (now - windowMs)..now }
        .sortedBy { it.t }
        .mapNotNull(pick)
        .filter { it.isFinite() }

    /**
     * Readable text colour on an accent: white or dark plum, whichever has
     * the higher WCAG contrast ratio against the accent. Fixes white text
     * on the light Amber accent.
     */
    fun luminance(argb: Int): Double {
        fun channel(v: Int): Double {
            val c = v / 255.0
            return if (c <= 0.03928) c / 12.92
            else Math.pow((c + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * channel(argb shr 16 and 0xFF) +
            0.7152 * channel(argb shr 8 and 0xFF) +
            0.0722 * channel(argb and 0xFF)
    }

    /** WCAG contrast ratio between two ARGB colours (1.0 .. 21.0). */
    fun contrastRatio(a: Int, b: Int): Double {
        val la = luminance(a); val lb = luminance(b)
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }

    fun onAccentFor(accentArgb: Int): Int {
        val white = 0xFFFFFFFF.toInt()
        val dark = 0xFF1B1B1B.toInt()
        return if (contrastRatio(white, accentArgb) >= contrastRatio(dark, accentArgb)) white else dark
    }

    /**
     * Accent as TEXT on [bg] (dialog buttons): the accent itself only when
     * it reaches 4.5:1 against the background, otherwise the accent blended
     * toward white (dark bg) or black (light bg) in 5% steps until it does,
     * keeping the hue. Falls back to [fallbackText] if even that fails.
     * Fixes Dark+Olive (~2.3:1) and Light+Amber (~2.0:1) dialog buttons.
     */
    fun accentTextOn(accentArgb: Int, bg: Int, fallbackText: Int): Int {
        if (contrastRatio(accentArgb, bg) >= 4.5) return accentArgb
        val target = if (luminance(bg) < 0.18) 255 else 0
        fun blend(v: Int, t: Double): Int =
            (v + (target - v) * t).toInt().coerceIn(0, 255)
        for (step in 1..20) {
            val t = step * 0.05
            val c = (0xFF shl 24) or
                (blend(accentArgb shr 16 and 0xFF, t) shl 16) or
                (blend(accentArgb shr 8 and 0xFF, t) shl 8) or
                blend(accentArgb and 0xFF, t)
            if (contrastRatio(c, bg) >= 4.5) return c
        }
        return fallbackText
    }

    /** Blend two ARGB colours (t=0 -> a, t=1 -> b), alpha forced opaque. */
    fun blendArgb(a: Int, b: Int, t: Double): Int {
        fun ch(shift: Int): Int {
            val av = a shr shift and 0xFF; val bv = b shr shift and 0xFF
            return (av + (bv - av) * t).toInt().coerceIn(0, 255)
        }
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    /** Chip background: the chip colour tinted into the card, so chips
     *  follow the accent/theme instead of a fixed purple cardAlt. */
    fun chipTint(color: Int, card: Int, dark: Boolean): Int =
        blendArgb(card, color, if (dark) 0.28 else 0.16)

    /** Jelly switch thumb when ON: white in every theme (MiraHz). */
    fun switchThumbOn(): Int = 0xFFFFFFFF.toInt()

    fun withAlpha(argb: Int, alpha: Int): Int =
        (alpha.coerceIn(0, 255) shl 24) or (argb and 0x00FFFFFF)

    // Glass style (opt-in trial, default OFF): premium animated
    // background + liquid glass (v0.4.39). Large soft accent
    // blobs drift slowly (14-18s) behind translucent glass
    // cards/dock with edge shine + inset highlight. Native
    // radial-gradient softness (no copied code); the alphas
    // below keep text/muted >= 4.5:1 over the worst blob in
    // Light/Dark/AMOLED for every accent (unit-tested).
    fun glassGradientTop(bg: Int, accent: Int, dark: Boolean): Int =
        blendArgb(bg, accent, if (dark) 0.15 else 0.10)

    // v0.4.40: alpha lowered from 202/206 — at ~80% opaque the
    // real backdrop blur behind the tint was invisible and the
    // user read it as plain transparency with no blur. ~62%
    // lets the blurred backdrop show (lockscreen-card look)
    // while text/muted stay >= 4.5:1 over the worst blob and
    // text stays >= 4.5:1 even over a pure white/black blurred
    // backdrop (unit-tested both ways).
    fun glassCardAlpha(dark: Boolean): Int = if (dark) 178 else 162

    /** Sheet fill alpha when real window blur is behind it. */
    fun glassSheetAlpha(dark: Boolean): Int = if (dark) 188 else 200

    /** Sheet fill alpha when no blur is available (API <31 or
     *  cross-window blur disabled): near-opaque, readable. */
    fun glassSheetFallbackAlpha(): Int = 242

    /** Backdrop blur strength (Gaussian sigma, dp): lockscreen
     *  notification-card strength — shapes show, text behind
     *  is unreadable. */
    fun glassBlurSigmaDp(): Float = 20f

    /** Sheet window blur radius (dp, system cross-window). */
    fun glassSheetBlurRadiusDp(): Int = 28

    /** Backdrop capture downscale: capture+blur at 1/4 size,
     *  bilinear upscale adds softness; keeps scroll capture
     *  cheap enough for every frame on a flagship and
     *  throttled adaptively on slower phones. */
    fun glassBlurDownscale(): Int = 4

    /** Saturation lift applied to the blurred backdrop slice
     *  (liquid-glass saturate feel). */
    fun glassBlurSaturation(): Float = 1.3f

    /** Blob count and slow premium drift periods (14-18s). */
    const val GLASS_BLOB_COUNT = 4
    fun glassBlobPeriodMs(index: Int): Long = when (index.mod(4)) {
        0 -> 14_000L; 1 -> 16_000L; 2 -> 18_000L; else -> 15_000L
    }

    /** Blob centre as width/height fractions at [elapsedMs]:
     *  smooth sine paths, never jumping, always on screen. */
    fun glassBlobCenter(
        index: Int, elapsedMs: Long
    ): Pair<Float, Float> {
        val bases = arrayOf(
            0.16f to 0.14f, 0.86f to 0.30f,
            0.22f to 0.80f, 0.84f to 0.90f
        )
        val amps = arrayOf(
            0.085f to 0.06f, 0.075f to 0.08f,
            0.09f to 0.055f, 0.07f to 0.06f
        )
        val i = index.mod(4)
        val t = elapsedMs.toDouble() / glassBlobPeriodMs(i) *
            2.0 * Math.PI
        val phase = i * 1.7
        val x = bases[i].first +
            (kotlin.math.sin(t + phase) * amps[i].first).toFloat()
        val y = bases[i].second +
            (kotlin.math.cos(t * 0.83 + phase) * amps[i].second)
                .toFloat()
        return x.coerceIn(-0.05f, 1.05f) to y.coerceIn(-0.05f, 1.05f)
    }

    /** Blob radius as a fraction of the smaller screen side. */
    fun glassBlobRadiusFraction(index: Int): Float =
        floatArrayOf(0.62f, 0.52f, 0.68f, 0.48f)[index.mod(4)]

    /** Blob colour: accent hue shifted per blob, saturation
     *  lifted (liquid-glass saturate feel), value softened in
     *  light theme so text on the background stays readable. */
    fun glassBlobColor(accent: Int, index: Int, dark: Boolean): Int {
        val hsv = argbToHsv(accent)
        val shift = floatArrayOf(-26f, 0f, 30f, 56f)[index.mod(4)]
        // Pastel in light, deep in dark: premium colour that
        // can never push text/muted under 4.5:1 (tested with
        // extreme custom accents too).
        val sat: Float
        val value: Float
        if (dark) {
            sat = (hsv[1] * 1.1f + 0.08f).coerceIn(0.3f, 0.8f)
            value = (hsv[2] * 0.6f).coerceIn(0.28f, 0.45f)
        } else {
            sat = (hsv[1] * 0.5f).coerceIn(0.14f, 0.38f)
            value = hsv[2].coerceAtLeast(0.94f)
        }
        return hsvToArgb(hsv[0] + shift, sat, value)
    }

    /** Peak blob alpha at its centre (radial falloff to 0). */
    fun glassBlobAlpha(dark: Boolean): Int = if (dark) 64 else 52

    /** Muted text strengthened toward text in glass mode, so
     *  group titles/subtitles on the animated background keep
     *  >= 4.5:1 even over stacked blobs (unit-tested). */
    fun glassMuted(muted: Int, text: Int): Int =
        blendArgb(muted, text, 0.55)

    /** Every background the animated glass can paint under
     *  text: gradient top, each single blob at peak, and all
     *  four stacked (geometric worst case). */
    fun glassBackgrounds(bg: Int, accent: Int, dark: Boolean): List<Int> {
        // The painted gradient runs gradientTop (top) to plain
        // bg (bottom, where the dock sits): cover BOTH bases.
        val out = mutableListOf<Int>()
        for (base in listOf(glassGradientTop(bg, accent, dark), bg)) {
            out.add(base)
            for (i in 0 until GLASS_BLOB_COUNT) out.add(effectiveOver(
                glassBlobColor(accent, i, dark), glassBlobAlpha(dark),
                base))
            var stack = base
            for (i in 0 until GLASS_BLOB_COUNT) stack = effectiveOver(
                glassBlobColor(accent, i, dark), glassBlobAlpha(dark),
                stack)
            out.add(stack)
        }
        return out
    }

    /** Accent text that stays >= 4.5:1 on EVERY glass
     *  background (group titles paint over gradient+blobs,
     *  not plain bg). Blends toward white/black in steps;
     *  falls back to [fallback] (proven readable). */
    fun accentTextOnGlass(
        accent: Int, bg: Int, dark: Boolean, fallback: Int
    ): Int {
        val backgrounds = glassBackgrounds(bg, accent, dark)
        val target = if (dark) 0xFFFFFFFF.toInt() else 0xFF000000.toInt()
        for (step in 0..20) {
            val c = blendArgb(accent, target, step * 0.05)
            if (backgrounds.all { contrastRatio(c, it) >= 4.5 })
                return c
        }
        return fallback
    }

    /** Accent text on a glass surface (card/dock/sheet) over
     *  every animated background, incl. the top-light fill. */
    fun accentTextOnGlassSurface(
        accent: Int, surface: Int, bg: Int, dark: Boolean,
        fallback: Int
    ): Int {
        val fill = glassFillColor(surface, accent, dark)
        val fillTop = blendArgb(fill, 0xFFFFFFFF.toInt(),
            if (dark) 0.04 else 0.35)
        val backgrounds = glassBackgrounds(bg, accent, dark)
            .flatMap { back ->
                listOf(
                    effectiveOver(fill, glassCardAlpha(dark), back),
                    effectiveOver(fillTop, glassCardAlpha(dark), back)
                )
            }
        val target = if (dark) 0xFFFFFFFF.toInt() else 0xFF000000.toInt()
        for (step in 0..20) {
            val c = blendArgb(accent, target, step * 0.05)
            if (backgrounds.all { contrastRatio(c, it) >= 4.5 })
                return c
        }
        return fallback
    }

    /** Accent guaranteed >= 4.5:1 on BOTH the animated glass
     *  backgrounds and a glass surface over them (dock dash
     *  sits above the dock, over the page background). */
    fun accentTextOnGlassAll(
        accent: Int, bg: Int, surface: Int, dark: Boolean,
        fallback: Int
    ): Int {
        val fill = glassFillColor(surface, accent, dark)
        val fillTop = blendArgb(fill, 0xFFFFFFFF.toInt(),
            if (dark) 0.04 else 0.35)
        val backgrounds = glassBackgrounds(bg, accent, dark)
            .flatMap { back ->
                listOf(back,
                    effectiveOver(fill, glassCardAlpha(dark), back),
                    effectiveOver(fillTop, glassCardAlpha(dark), back))
            }
        val target = if (dark) 0xFFFFFFFF.toInt() else 0xFF000000.toInt()
        for (step in 0..20) {
            val c = blendArgb(accent, target, step * 0.05)
            if (backgrounds.all { contrastRatio(c, it) >= 4.5 })
                return c
        }
        return fallback
    }

    /** Pill-toast icon glyph + disc pair: disc is tinted from
     *  the BASE colour and the glyph guaranteed against that
     *  exact disc (tinting from the adjusted glyph breaks it). */
    fun pillIconColors(
        base: Int, card: Int, dark: Boolean, fallback: Int
    ): Pair<Int, Int> {
        val disc = chipTint(base, card, dark)
        return accentTextOn(base, disc, fallback) to disc
    }

    /** Glass fill: base colour tinted toward the accent.
     *  Dark fill is kept near-neutral and deepened (v0.4.40):
     *  a bright accent (lime/white) saturated into the fill
     *  at the new lower alpha pushed white text under 4.5:1
     *  over a bright blurred backdrop; the accent colour
     *  now comes from the saturated blurred slice itself. */
    fun glassFillColor(base: Int, accent: Int, dark: Boolean): Int =
        if (dark) blendArgb(
            blendArgb(base, accent, 0.05), 0xFF000000.toInt(), 0.25)
        else blendArgb(base, accent, 0.06)

    /** Edge shine / inset highlight alphas (white). */
    fun glassEdgeAlpha(dark: Boolean): Int = if (dark) 110 else 180
    fun glassHighlightAlpha(dark: Boolean): Int =
        if (dark) 52 else 110

    /** Effective colour of a translucent card colour over a background. */
    fun effectiveOver(cardArgb: Int, alpha: Int, bg: Int): Int =
        blendArgb(bg, cardArgb, alpha / 255.0)

    // ---- MiraHz-style components (v0.4.0), pure math for unit tests ----

    fun clamp01(v: Float): Float =
        if (v.isNaN()) 0f else v.coerceIn(0f, 1f)

    /** HSV (hue 0..360, sat/val 0..1) to opaque ARGB. */
    fun hsvToArgb(hue: Float, saturation: Float, value: Float): Int {
        val h = ((hue % 360f) + 360f) % 360f
        val s = clamp01(saturation)
        val v = clamp01(value)
        val c = v * s
        val x = c * (1f - kotlin.math.abs((h / 60f) % 2f - 1f))
        val m = v - c
        val (r, g, b) = when {
            h < 60f -> Triple(c, x, 0f)
            h < 120f -> Triple(x, c, 0f)
            h < 180f -> Triple(0f, c, x)
            h < 240f -> Triple(0f, x, c)
            h < 300f -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        fun ch(f: Float) = ((f + m) * 255f).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (ch(r) shl 16) or (ch(g) shl 8) or ch(b)
    }

    /** Custom accent must be a fully opaque colour, never transparent. */
    fun validCustomAccent(argb: Int): Boolean =
        (argb ushr 24) == 0xFF

    // ---- v0.4.1 MiraHz-exact components, pure math for unit tests ----

    /**
     * Dock glow, NEW MiraHz reference values (MainScreen.kt MiraDock,
     * re-read 2026-12-27): NO selected pill inside the dock. A 26x5dp
     * solid accent dash sits centred over the selected tab just above
     * the dock top edge (88dp container, dash y=6dp, dock 72dp at the
     * bottom), and a soft tilted elliptical accent glow centred on
     * the selected icon (centre y=46dp in the 88dp container) spills
     * OUTSIDE the dock and fades out — never hard-clipped.
     * Glow alpha by shadow intensity: Off 0, 10 -> 0.44, 16 -> 0.54,
     * otherwise 0.34, plus 0.08 in dark. MiraVolt has no shadow
     * intensity setting, so it uses the reference default branch:
     * 0.34 light / 0.42 dark. Radial stops 0 / 0.55 (alpha x0.45) / 1
     * transparent, radiusX 74dp, tilt -8 degrees, scaleY 0.58.
     * Dash + glow slide together between tabs.
     */
    fun dockGlowAlpha(glowDp: Int = 6, dark: Boolean = false): Float {
        val base = when (glowDp) {
            0 -> 0f
            10 -> 0.44f
            16 -> 0.54f
            else -> 0.34f
        }
        return base + if (dark && glowDp > 0) 0.08f else 0f
    }

    fun dockGlowAlphas(dark: Boolean): IntArray {
        val centre = (dockGlowAlpha(dark = dark) * 255f).roundToInt()
        val mid = (dockGlowAlpha(dark = dark) * 0.45f * 255f).roundToInt()
        return intArrayOf(centre, mid, 0)
    }

    /** Reference glow radiusX: fixed 74dp (not tab-relative). */
    fun dockGlowRadiusDp(tabWidthDp: Float = 0f): Float = 74f

    /**
     * Tilted (-8 deg) glow ellipse half-extents in dp: a=74,
     * b=74*0.58. Vertical half-extent (~43.7dp) is larger than half
     * the 72dp dock, so the glow spills above/below the dock exactly
     * like the reference; parents must keep clipChildren=false.
     */
    fun dockGlowHalfExtents(
        tabWidthDp: Float = 67f, dockHeightDp: Float = 72f
    ): Pair<Float, Float> {
        val a = dockGlowRadiusDp(tabWidthDp)
        val b = a * 0.58f
        val rad = Math.toRadians(8.0)
        val c = kotlin.math.cos(rad); val sn = kotlin.math.sin(rad)
        val hx = kotlin.math.sqrt((a * c) * (a * c) + (b * sn) * (b * sn))
        val hy = kotlin.math.sqrt((a * sn) * (a * sn) + (b * c) * (b * c))
        return hx.toFloat() to hy.toFloat()
    }

    /**
     * Reference selected colour: lerp(accentReadable, accent,
     * dark ? 0.25 : 0.45). Used for the top dash and the selected
     * tab icon/label so all three read as one.
     */
    fun dockSelectedColor(
        accent: Int, accentReadable: Int, dark: Boolean
    ): Int = blendArgb(accentReadable, accent, if (dark) 0.25 else 0.45)

    /** Jelly switch mid-travel stretch: +55% width at centre (sin curve). */
    fun jellyStretch(fraction: Float): Float =
        1f + 0.55f * kotlin.math.sin(clamp01(fraction) * Math.PI).toFloat()

    /** Jelly switch mid-travel height squeeze: -22% at centre. */
    fun jellySqueeze(fraction: Float): Float =
        1f - 0.22f * kotlin.math.sin(clamp01(fraction) * Math.PI).toFloat()

    /** Switch animation duration by state distance (MiraHz 320/450/550). */
    fun jellyDurationMs(from: Float, to: Float): Long {
        val d = kotlin.math.abs(to - from)
        return when {
            d <= 0.35f -> 320L
            d <= 0.75f -> 450L
            else -> 550L
        }
    }

    /**
     * Minutes of battery left at [ratePerHour] %/h. Null (Measuring) for
     * null/zero/negative/NaN/absurd rates: below 0.05%/h the implied
     * time is not believable, above 200%/h neither.
     */
    fun timeLeftMinutes(level: Int, ratePerHour: Float?): Long? {
        val r = ratePerHour ?: return null
        if (r.isNaN() || r.isInfinite() || r <= 0.05f || r > 200f) return null
        var mins = kotlin.math.round(level.coerceIn(0, 100) / r * 60f).toLong()
        // Day-scale estimates round up to whole hours, not minutes.
        if (mins >= 1440) mins = ((mins + 59) / 60) * 60
        // Cap at 30 days: beyond that it is not a useful estimate.
        return if (mins in 0..(30L * 24 * 60)) mins else null
    }

    /**
     * Screen-off time left: today's measured idle rate wins (est.),
     * else the last-24h idle estimate (est. from last 24h), else
     * Measuring. Never an absurd time from a 0/negative estimate.
     */
    fun timeLeftText(level: Int, idlePerHour: Float?, idleEstimate24h: Float?): String {
        timeLeftMinutes(level, idlePerHour)?.let {
            return formatMinutes(it) + " (est.)"
        }
        timeLeftMinutes(level, idleEstimate24h)?.let {
            return formatMinutes(it) + " (est. from last 24h)"
        }
        return "Measuring"
    }

    /**
     * Settings categories (v0.4.1 subpages): every option id lives in
     * exactly one category. Ids are the stored preference keys where
     * one exists, else a stable action id. Audit-tested.
     */
    val settingsCategories: List<Pair<String, List<String>>> = listOf(
        "Appearance" to listOf(
            "theme", "accent", "accent_custom", "glass_style", "charging_screen"
        ),
        "Notifications" to listOf(
            "monitor_notif", "rich_notif", "notif_icon_type",
            "notif_refresh_sec", "notif_appearance", "notif_lockscreen",
            "notif_keep_top", "notif_no_update_screen_off",
            "notif_show_drain", "notif_show_screen", "notif_show_sleep",
            "notification_settings", "unplug_summary"
        ),
        "Alerts" to listOf(
            "alert_charge_on", "alert_charge_at", "alert_low_on",
            "alert_low_at", "alert_temp_on", "alert_temp_at",
            "quiet_on", "quiet_start", "quiet_end", "alert_volume",
            "alert_die_by_on", "alert_die_by_hours", "alert_limit80_on",
            "calibration_reminder_on"
        ),
        "Battery" to listOf(
            "reset_battery_stats", "design_capacity",
            "battery_replaced_on", "calibration_last_ms", "new_session_mode",
            "dual_cell",
            "cells_series"
        ),
        "General" to listOf(
            "select_language", "reconfigure_app", "close_inactivity",
            "exclude_recents", "start_after_boot"
        ),
        "Permissions" to listOf("permission_manager"),
        "Data" to listOf("data_management"),
        "Diagnostics" to listOf("diagnostics"),
        "About" to listOf("about_miravolt", "shizuku_status")
    )

    // ---- v0.4.1 new features, pure logic ----

    data class DayHeat(
        val dayOfMonth: Int, val usedPercent: Int,
        val chargedPercent: Int, val screenOnMs: Long,
        val hasData: Boolean
    )

    /**
     * Calendar heatmap aggregation: per-day used/charged % and
     * screen-on time for one month. [monthStartMs] is local midnight
     * of the 1st; [tzOffsetMs] shifts sample times to local days.
     * Segments over 12h are unobserved and not attributed; screen-on
     * only counts discharging segments up to 30 min (like drainStats).
     */
    fun heatmapDays(
        samples: List<Sample>, monthStartMs: Long, daysInMonth: Int,
        tzOffsetMs: Long
    ): List<DayHeat> {
        val used = IntArray(daysInMonth)
        val charged = IntArray(daysInMonth)
        val screen = LongArray(daysInMonth)
        val seen = BooleanArray(daysInMonth)
        val dayMs = 24L * 3600 * 1000
        val sorted = samples.sortedBy { it.t }
        for (s in sorted) {
            val idx = ((s.t - monthStartMs) / dayMs).toInt()
            if (idx in 0 until daysInMonth) seen[idx] = true
        }
        for (i in 0 until sorted.size - 1) {
            val a = sorted[i]; val b = sorted[i + 1]
            val dt = b.t - a.t
            if (dt <= 0 || dt > 12 * 3600 * 1000L) continue
            val idx = ((a.t - monthStartMs) / dayMs).toInt()
            if (idx !in 0 until daysInMonth) continue
            val delta = b.level - a.level
            if (delta > 0) charged[idx] += delta else used[idx] += -delta
            if (a.screenOn && !a.charging && !b.charging && dt <= 30 * 60 * 1000L)
                screen[idx] += dt
        }
        return (0 until daysInMonth).map {
            DayHeat(it + 1, used[it], charged[it], screen[it], seen[it])
        }
    }

    /** Heat intensity 0 (no data) .. 4 (heavy day), by total movement. */
    fun heatLevel(day: DayHeat): Int {
        if (!day.hasData) return 0
        val total = day.usedPercent + day.chargedPercent
        return when {
            total <= 0 -> 1
            total < 40 -> 2
            total < 90 -> 3
            else -> 4
        }
    }

    /**
     * Per-app estimated mAh: split [totalMah] by foreground time
     * share. Shares sum to the total (rounding fixed on the largest
     * app). Estimate only — Android gives no exact per-app split.
     */
    fun perAppMahShares(timesMs: List<Long>, totalMah: Float): List<Float> {
        if (timesMs.isEmpty()) return emptyList()
        val total = timesMs.sum()
        if (total <= 0 || totalMah <= 0f || !totalMah.isFinite())
            return timesMs.map { 0f }
        val shares = timesMs.map { totalMah * it / total }.toMutableList()
        val drift = totalMah - shares.sum()
        val biggest = timesMs.indices.maxByOrNull { timesMs[it] } ?: 0
        shares[biggest] = (shares[biggest] + drift).coerceAtLeast(0f)
        return shares
    }

    /** Total screen-on mAh estimate from active drain rate + capacity. */
    fun screenMahEstimate(
        activePerHour: Float?, capacityMah: Int, screenMs: Long
    ): Float? {
        val rate = activePerHour ?: return null
        if (rate.isNaN() || rate <= 0.05f || rate > 200f) return null
        if (capacityMah !in 500..20000 || screenMs <= 0) return null
        val mah = rate / 100f * capacityMah * (screenMs / 3600000f)
        return mah.takeIf { it.isFinite() && it > 0f }
    }

    data class ChargerCurve(
        val points: List<Pair<Float, Float>>, // minutes -> avg % gained
        val avgSpeedPerHour: Float?, val peakWatts: Float,
        val sessions: Int
    )

    /**
     * Average charging curve for one charger from its sessions:
     * each session is a straight line start->end level over its
     * duration; at each 10-min mark the average % gained across
     * sessions that ran at least that long (shorter sessions cap at
     * their final gain, never extrapolated beyond it).
     */
    fun chargerCurve(sessions: List<Session>): ChargerCurve {
        val mine = sessions.filter { it.gained > 0 && it.durationMs >= 60000 }
        if (mine.isEmpty()) return ChargerCurve(emptyList(), null, 0f, 0)
        val points = mutableListOf<Pair<Float, Float>>()
        for (min in 0..120 step 10) {
            val gains = mine.map { s ->
                val frac = (min * 60000f / s.durationMs).coerceIn(0f, 1f)
                s.gained * frac
            }
            points.add(min.toFloat() to gains.average().toFloat())
        }
        val speeds = mine.map { it.speedPerHour }.filter { it > 0f }
        return ChargerCurve(
            points,
            if (speeds.isEmpty()) null else speeds.average().toFloat(),
            mine.maxOf { it.peakWatts }, mine.size
        )
    }

    /**
     * Predicted empty ("die-by") time. Null when charging, level
     * unknown, or drain rate is 0/negative/absurd — never a fake
     * time. [ratePerHour] is positive drain %/h.
     */
    fun dieByMs(
        nowMs: Long, level: Int, ratePerHour: Float?, charging: Boolean
    ): Long? {
        if (charging) return null
        val mins = timeLeftMinutes(level, ratePerHour) ?: return null
        return nowMs + mins * 60000L
    }


    // ---- v0.4.5 article improvements (pure logic, estimates labelled) ----

    /** Extreme-temperature session capacity adjustment (approx.).
     * Normal 15..40C charging peaks are left alone; cold sessions read
     * low and very hot sessions read high, so nudge toward 25C, capped. */
    fun tempCorrectedCapacity(capMah: Float, peakTempC: Float): Float {
        if (!capMah.isFinite() || !peakTempC.isFinite()) return capMah
        val factor = when {
            peakTempC < 15f -> 1f + (15f - peakTempC) * 0.002f
            peakTempC > 40f -> 1f - (peakTempC - 40f) * 0.0015f
            else -> 1f
        }.coerceIn(0.97f, 1.03f)
        return capMah * factor
    }

    /** Health confidence range text from last-5 session spread. */
    fun healthRangeText(points: List<Pair<Long, Float>>, designMah: Int): String? {
        if (points.isEmpty() || designMah <= 0) return null
        val pcts = points.takeLast(5).map { healthPercent(it.second, designMah) }
        val centre = pcts.average().toFloat()
        // Few sessions = wider honest range; never narrower than +-1.
        val pad = when {
            pcts.size >= 5 -> 1f
            pcts.size >= 3 -> 2f
            pcts.size == 2 -> 3f
            else -> 4f
        }
        // 130 bound, same as healthPercent (v0.4.13), so the
        // range always contains its centre.
        val lo = minOf(pcts.min(), centre - pad).coerceIn(0f, 130f)
        val hi = maxOf(pcts.max(), centre + pad).coerceIn(0f, 130f)
        return "%.0f–%.0f%% (est. range, %d session%s)".format(
            lo, hi, pcts.size, if (pcts.size == 1) "" else "s")
    }

    /** Tight weighted range text from a v0.4.9 health estimate. */
    fun healthRangeText(est: HealthEstimate, designMah: Int): String? {
        val lo = est.rangeLowPercent ?: return null
        val hi = est.rangeHighPercent ?: return null
        if (designMah <= 0 || est.estimatedMah == null) return null
        return "%.0f–%.0f%% (est. range, %s)".format(
            lo, hi, est.sourcesText)
    }

    /** Health trend summary: %/month slope, null if <2 points/<7 days span. */
    fun healthTrendText(points: List<Pair<Long, Float>>, designMah: Int): String? {
        if (designMah <= 0 || points.size < 2) return null
        val sorted = points.sortedBy { it.first }
        if (sorted.last().first - sorted.first().first < 7L * 86400000L) return null
        val trend = trendLine(sorted) ?: return null
        val perMonth = (trend.first * 100.0 / designMah * 30.0).toFloat()
        if (!perMonth.isFinite()) return null
        return when {
            perMonth <= -0.2f -> "Falling about %.1f%%/month (est.)".format(-perMonth)
            perMonth >= 0.2f -> "Rising about %.1f%%/month (est., measurement drift)".format(perMonth)
            else -> "Stable (est. trend)"
        }
    }

    /** Calibration due after ~3 months, or never recorded. */
    fun calibrationDue(lastMs: Long, nowMs: Long): Boolean =
        lastMs <= 0L || nowMs - lastMs >= 90L * 86400000L

    fun calibrationGuide(level: Int, charging: Boolean, lastMs: Long, nowMs: Long): String {
        val last = if (lastMs > 0L)
            "Last calibration: ${(nowMs - lastMs) / 86400000L} day(s) ago."
        else "No calibration recorded yet."
        val step = when {
            charging && level >= 99 -> "Almost there: keep plugged in 30–60 min, then mark done."
            charging -> "Charging now: keep it uninterrupted to 100%."
            level <= 5 -> "Low enough: plug in and charge uninterrupted to 100%."
            else -> "Use normally down to about 3–5% (do not let it shut down), " +
                "rest briefly, then charge uninterrupted to 100% and leave " +
                "plugged in 30–60 min."
        }
        return "$step $last Calibration only re-anchors the percentage " +
            "estimate; it does not restore lost capacity."
    }

    data class SagResult(val sagMv: Int, val resistanceMohm: Float?, val label: String)

    /** Voltage sag / internal-resistance proxy. Null on bad inputs. */
    fun voltageSag(restMv: Int, loadMv: Int, loadMa: Int): SagResult? {
        if (restMv !in 2500..5000 || loadMv !in 2500..5000) return null
        val sag = restMv - loadMv
        if (sag < 0 || sag > 1000) return null
        val amps = kotlin.math.abs(loadMa) / 1000f
        val mohm = if (amps >= 0.2f) sag / amps else null
        val label = when {
            mohm == null -> "Recorded (load current too low for resistance est.)"
            mohm < 80f -> "Low resistance (est.)"
            mohm < 150f -> "Normal resistance (est.)"
            mohm < 250f -> "High resistance (est.) — ageing sign"
            else -> "Very high resistance (est.) — ageing sign"
        }
        return SagResult(sag, mohm, label)
    }

    /** Partial-cycle equivalent from saved sessions (40->70% = 0.30). */
    fun partialCycles(sessions: List<Session>): Float =
        sessions.filter { it.gained > 0 }.sumOf { it.gained } / 100f

    /** Battery age estimate from cycles/health (rough, labelled by caller).
     * ~80% health typically after 500–800 full cycles; assume ~1 cycle/day
     * only as a wear-age equivalent, never a manufacture date. */
    fun batteryAgeEstimateText(cycles: Float?, healthPct: Float?): String? {
        if (cycles == null || cycles <= 0f || !cycles.isFinite()) return null
        val years = cycles / 365f
        val wear = when {
            healthPct == null -> ""
            healthPct >= 90f -> ", light wear"
            healthPct >= 80f -> ", normal wear"
            else -> ", heavy wear"
        }
        return "About %.1f years of typical use (est. from %.0f cycles%s)"
            .format(years, cycles, wear)
    }

    /** When health may reach 80%: trend slope first, else cycle wear model.
     * Returns months from now, null if already <=80 or no basis. */
    fun monthsTo80Health(
        healthPct: Float?, points: List<Pair<Long, Float>>, designMah: Int,
        cycles: Float?
    ): Float? {
        if (healthPct == null || healthPct <= 80f || !healthPct.isFinite()) return null
        if (designMah > 0 && points.size >= 2) {
            val sorted = points.sortedBy { it.first }
            if (sorted.last().first - sorted.first().first >= 7L * 86400000L) {
                val slope = trendLine(sorted)?.first
                if (slope != null) {
                    val perMonth = (slope * 100.0 / designMah * 30.0).toFloat()
                    if (perMonth < -0.05f)
                        return ((healthPct - 80f) / -perMonth).takeIf { it in 0.1f..600f }
                }
            }
        }
        // Wear model: 100->80% over ~650 cycles => 0.031%/cycle,
        // assume ~25 cycles/month typical use (labelled estimate).
        if (cycles != null && cycles > 0f) {
            val perMonth = 25f * 20f / 650f
            return ((healthPct - 80f) / perMonth).takeIf { it in 0.1f..600f }
        }
        return null
    }

    /** Passport line for the 80% prediction. Literal % must be %% here:
     * "80% health ... %.0f".format() crashed v0.4.5 (Conversion = h). */
    fun months80Text(months: Float): String =
        "80%% health in about %.0f months (est.)".format(months)

    /** Overnight self-discharge %/night from screen-off discharging
     * segments in the last 7 days (idle drain x 8h). Null if thin data. */
    fun selfDischargePerNight(samples: List<Sample>, nowMs: Long, capacityMah: Int): Float? {
        val recent = samples.filter { it.t >= nowMs - 7L * 86400000L }
        val idle = idleDrainEstimate24h(recent, nowMs, capacityMah)
            ?: drainStats(recent, capacityMah).idlePerHour ?: return null
        if (!idle.isFinite() || idle < 0f || idle > 5f) return null
        return idle * 8f
    }

    fun chargerHeatLabel(avgPeakTempC: Float?): String = when {
        avgPeakTempC == null || !avgPeakTempC.isFinite() -> "Heat: learning"
        avgPeakTempC < 38f -> "Heat: cool (avg peak %.1f°C)".format(avgPeakTempC)
        avgPeakTempC < 42f -> "Heat: warm (avg peak %.1f°C)".format(avgPeakTempC)
        avgPeakTempC < 45f -> "Heat: hot (avg peak %.1f°C)".format(avgPeakTempC)
        else -> "Heat: very hot (avg peak %.1f°C) — check cable/charger".format(avgPeakTempC)
    }

    /** Warning signs from behaviour, stronger than any single %. */
    fun warningSigns(
        healthPct: Float?, maxTempC: Float?, idlePerHour: Float?,
        shutdownCount: Int, cycles: Float?
    ): List<String> {
        val out = mutableListOf<String>()
        if (healthPct != null && healthPct < 80f)
            out += "Health estimate under 80% — replacement planning time."
        if (maxTempC != null && maxTempC >= 45f)
            out += "Battery reached %.1f°C recently — heat speeds ageing.".format(maxTempC)
        if (idlePerHour != null && idlePerHour > 1.5f)
            out += "Standby drain is high (est. %.1f%%/h screen-off).".format(idlePerHour)
        if (shutdownCount > 0)
            out += "$shutdownCount possible sudden shutdown/restart event(s) logged."
        if (cycles != null && cycles >= 800f)
            out += "%.0f cycles — beyond the typical 500–800 cycle 80%%-health range.".format(cycles)
        return out
    }

    /** Possible sudden shutdown: restart after a gap with a big level drop
     * from a level that should not have died. Honest "possible" label. */
    fun possibleSuddenShutdown(
        lastLevel: Int, lastSeenMs: Long, bootMs: Long, bootLevel: Int
    ): Boolean =
        lastLevel >= 15 && lastSeenMs > 0L && bootMs - lastSeenMs >= 10L * 60000L &&
            bootLevel in 0..100 && lastLevel - bootLevel >= 10

    /** Battery passport grade from health % (null health = Learning). */
    fun passportGrade(healthPct: Float?): String = when {
        healthPct == null || healthPct <= 0f || !healthPct.isFinite() ->
            "Learning"
        healthPct >= 95f -> "A+"
        healthPct >= 90f -> "A"
        healthPct >= 85f -> "B"
        healthPct >= 80f -> "C"
        healthPct >= 70f -> "D"
        else -> "E"
    }

    /** Plain-text battery passport for share/export. Estimates labelled. */
    fun passportText(
        healthPct: Float?, estimatedMah: Float?, designMah: Int,
        cycles: Float?, replacedLabel: String, ageDays: Long?,
        dateLabel: String, extraLines: List<String> = emptyList()
    ): String = buildString {
        appendLine("MiraVolt Battery Passport")
        appendLine("Issued: $dateLabel")
        appendLine("Grade: ${passportGrade(healthPct)}")
        appendLine(
            "Health: " + (healthPct?.let { "%.0f%% (estimated)".format(it) }
                ?: "Learning — not enough charging sessions yet")
        )
        appendLine(
            "Capacity: " + (estimatedMah?.let { "%.0f mAh (estimated)".format(it) }
                ?: "unknown") +
                if (designMah > 0) " of $designMah mAh design" else ""
        )
        appendLine(
            "Cycles: " + (cycles?.let { "%.1f (tracked estimate)".format(it) }
                ?: "unknown")
        )
        if (replacedLabel.isNotEmpty()) appendLine("Battery replaced: $replacedLabel")
        if (ageDays != null && ageDays >= 0)
            appendLine("Battery age: $ageDays days (from replaced date)")
        extraLines.filter { it.isNotBlank() }.forEach { appendLine(it) }
        appendLine("Estimates from MiraVolt on-device history; " +
            "not a lab measurement.")
    }

    // ---- v0.4.7 MiraHz parity (pure, unit-tested) ----

    /** Ripple: accent at 18% alpha (46/255), MiraHz DravionMotion. */
    fun rippleColour(accentArgb: Int): Int = withAlpha(accentArgb, 46)

    /** Jelly switch duration by Animation Intensity; Motion off = 0. */
    fun switchDurationMs(intensity: Int, motionOn: Boolean): Long =
        if (!motionOn) 0L else when (intensity.coerceIn(0, 2)) {
            0 -> 320L; 2 -> 550L; else -> 450L
        }

    /** Dock slide duration by Animation Intensity; Motion off = 0. */
    fun dockDurationMs(intensity: Int, motionOn: Boolean): Long =
        if (!motionOn) 0L else when (intensity.coerceIn(0, 2)) {
            0 -> 160L; 2 -> 380L; else -> 270L
        }

    // ---- v0.4.39 save animation (pure, unit-tested) ----

    /** Morph save button phases. SUCCESS is reachable only from
     *  WORKING with a real success result; destructive work ends
     *  in DESTRUCTIVE_DONE, never the green SUCCESS tick. */
    enum class SaveAnimPhase { IDLE, WORKING, SUCCESS, ERROR, DESTRUCTIVE_DONE }

    /** Next phase for a finished job. [realSuccess] must be the
     *  actual result of the work (file written, value stored,
     *  chooser launched) — a tap alone never yields SUCCESS. */
    fun saveAnimResultPhase(
        realSuccess: Boolean, destructive: Boolean
    ): SaveAnimPhase = when {
        !realSuccess -> SaveAnimPhase.ERROR
        destructive -> SaveAnimPhase.DESTRUCTIVE_DONE
        else -> SaveAnimPhase.SUCCESS
    }

    /** Green tick only for a real, non-destructive success. */
    fun saveAnimShowsGreenTick(phase: SaveAnimPhase): Boolean =
        phase == SaveAnimPhase.SUCCESS

    /** Taps are accepted only while idle (double-tap guard). */
    fun saveAnimAcceptsTap(phase: SaveAnimPhase): Boolean =
        phase == SaveAnimPhase.IDLE

    /** Shrink-to-circle duration. Motion off or a zero system
     *  animator scale = instant (0), never a stuck half-state. */
    fun saveAnimMorphMs(
        intensity: Int, motionOn: Boolean, animatorScale: Float
    ): Long = if (!motionOn || animatorScale == 0f) 0L
        else when (intensity.coerceIn(0, 2)) {
            0 -> 260L; 2 -> 460L; else -> 360L
        }

    /** How long the tick/X circle holds before the sheet closes
     *  or the button returns to idle. Instant mode holds 0. */
    fun saveAnimHoldMs(
        intensity: Int, motionOn: Boolean, animatorScale: Float
    ): Long = if (!motionOn || animatorScale == 0f) 0L
        else when (intensity.coerceIn(0, 2)) {
            0 -> 420L; 2 -> 700L; else -> 560L
        }

    /** Pill toast slide/fade duration; instant mode = 0. */
    fun pillToastAnimMs(
        intensity: Int, motionOn: Boolean, animatorScale: Float
    ): Long = if (!motionOn || animatorScale == 0f) 0L
        else when (intensity.coerceIn(0, 2)) {
            0 -> 180L; 2 -> 320L; else -> 250L
        }

    /**
     * Header collapse decision from accumulated scroll travel
     * (v0.4.32): 1 = hide (scrolled down past [thresholdPx]),
     * -1 = show (scrolled up past it, or back near the top),
     * 0 = keep current state. Pure so the direction logic is
     * unit-tested without a phone.
     */
    fun headerScrollDecision(
        accumulatedDyPx: Int, scrollYPx: Int, thresholdPx: Int
    ): Int {
        val t = thresholdPx.coerceAtLeast(1)
        if (scrollYPx <= t) return -1
        if (accumulatedDyPx >= t) return 1
        if (accumulatedDyPx <= -t) return -1
        return 0
    }

    /**
     * Header show/hide duration scaled by the fraction of the
     * travel still left, so reversing mid-animation continues
     * smoothly from the current position at the same speed
     * instead of restarting or snapping. Motion off (base 0)
     * stays instant.
     */
    fun headerAnimDurationMs(baseMs: Long, distanceFraction: Float): Long {
        if (baseMs <= 0L) return 0L
        val f = distanceFraction.coerceIn(0f, 1f)
        if (f <= 0f) return 0L
        return (baseMs * f).toLong().coerceAtLeast(60L)
    }

    /**
     * Fresh install = never updated (first == last install time) or
     * no stored settings at all. Existing installs keep their old
     * effective defaults; only fresh installs get Light + #ABFF19.
     */
    fun isFreshInstall(
        firstInstallMs: Long, lastUpdateMs: Long, prefsEmpty: Boolean
    ): Boolean = prefsEmpty ||
        (firstInstallMs > 0 && firstInstallMs == lastUpdateMs)

    fun formatHexColour(argb: Int): String =
        "#%06X".format(argb and 0xFFFFFF)

    /** HEX input: #RRGGBB / RRGGBB / #RGB. Null on any bad input. */
    fun parseHexColour(text: String): Int? {
        val t = text.trim().removePrefix("#").trim()
        if (t.length != 6 && t.length != 3) return null
        if (!t.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' })
            return null
        val full = if (t.length == 3)
            t.map { "$it$it" }.joinToString("") else t
        return try {
            (0xFF shl 24) or full.toInt(16)
        } catch (_: Exception) { null }
    }

    private fun parseTriplet(text: String): List<Double>? {
        val parts = text.trim().trim('(', ')')
            .split(',', ' ', ';').filter { it.isNotBlank() }
        if (parts.size != 3) return null
        val nums = parts.map {
            it.trim().removeSuffix("%").toDoubleOrNull() ?: return null
        }
        if (nums.any { !it.isFinite() }) return null
        return nums
    }

    /** RGB input: "255, 0, 128" (0-255 each). Null on bad input. */
    fun parseRgbColour(text: String): Int? {
        val n = parseTriplet(text) ?: return null
        if (n.any { it < 0 || it > 255 || it % 1.0 != 0.0 }) return null
        return (0xFF shl 24) or (n[0].toInt() shl 16) or
            (n[1].toInt() shl 8) or n[2].toInt()
    }

    fun formatRgbColour(argb: Int): String =
        "${argb shr 16 and 0xFF}, ${argb shr 8 and 0xFF}, ${argb and 0xFF}"

    /** HSB/HSV of an opaque colour: hue 0-360, sat/bright 0-1. */
    fun argbToHsv(argb: Int): FloatArray {
        val r = (argb shr 16 and 0xFF) / 255f
        val g = (argb shr 8 and 0xFF) / 255f
        val b = (argb and 0xFF) / 255f
        val mx = maxOf(r, g, b); val mn = minOf(r, g, b)
        val d = mx - mn
        var h = when {
            d == 0f -> 0f
            mx == r -> 60f * (((g - b) / d) % 6f)
            mx == g -> 60f * ((b - r) / d + 2f)
            else -> 60f * ((r - g) / d + 4f)
        }
        if (h < 0f) h += 360f
        val s = if (mx == 0f) 0f else d / mx
        return floatArrayOf(h, s, mx)
    }

    fun formatHsbColour(argb: Int): String {
        val hsv = argbToHsv(argb)
        return "${hsv[0].roundToInt()}, ${(hsv[1] * 100).roundToInt()}, " +
            "${(hsv[2] * 100).roundToInt()}"
    }

    /** HSB input: "265, 85, 90" (hue 0-360, sat/bright 0-100). */
    fun parseHsbColour(text: String): Int? {
        val n = parseTriplet(text) ?: return null
        if (n[0] < 0 || n[0] > 360 || n[1] < 0 || n[1] > 100 ||
            n[2] < 0 || n[2] > 100) return null
        return hsvToArgb(
            n[0].toFloat(), (n[1] / 100).toFloat(), (n[2] / 100).toFloat()
        )
    }

    /** Recent custom colours: newest first, deduped, max 8. */
    fun recentColoursUpdate(existing: List<Int>, colour: Int): List<Int> =
        (listOf(colour) + existing.filter { it != colour })
            .filter { validCustomAccent(it) }.take(8)

    fun encodeRecentColours(colours: List<Int>): String =
        colours.filter { validCustomAccent(it) }.take(8)
            .joinToString(",") { "%08X".format(it) }

    /** Corrupt entries are dropped, never crash the picker. */
    fun parseRecentColours(text: String): List<Int> =
        text.split(',').mapNotNull { part ->
            val t = part.trim()
            if (t.length != 8) null
            else try {
                t.toLong(16).toInt().takeIf { validCustomAccent(it) }
            } catch (_: Exception) { null }
        }.distinct().take(8)

    // ---- v0.4.36 app usage from events (no double count) ----

    data class UsageEvent(
        val pkg: String, val t: Long, val type: Int,
        val className: String = ""
    )

    data class UsageTotals(
        val perAppMs: Map<String, Long>,
        val launches: Map<String, Int>,
        /** Union of all foreground intervals: overlaps counted once. */
        val totalMs: Long
    )

    /**
     * Screen time from UsageEvents (v0.4.36). The old code summed
     * totalTimeInForeground over every INTERVAL_DAILY bucket
     * queryUsageStats returned; buckets are not clipped to the
     * query window and several buckets per package overlap, so
     * "Screen time today" read 14h15m beside the system's
     * 3h26m screen-on (2026-12-30 screenshot). Here foreground
     * intervals are built from ACTIVITY_RESUMED(1) /
     * ACTIVITY_PAUSED(2) / ACTIVITY_STOPPED(23), clipped to
     * [beginMs, endMs], merged per package (multi-activity
     * overlap counted once per app) and unioned across packages
     * for the total (split-screen/PiP overlap counted once).
     * SCREEN_NON_INTERACTIVE(16) closes every open interval;
     * SCREEN_INTERACTIVE(15) alone opens none. An interval left
     * open at endMs closes there. Launches count a resume that
     * starts a new foreground interval for that package.
     */
    fun usageTotalsFromEvents(
        events: List<UsageEvent>, beginMs: Long, endMs: Long,
        excludePkg: String = ""
    ): UsageTotals {
        if (endMs <= beginMs) return UsageTotals(emptyMap(), emptyMap(), 0L)
        val sorted = events.filter { it.t in (beginMs - 12 * 3600_000L)..endMs }
            .sortedBy { it.t }
        val open = mutableMapOf<String, Pair<String, Long>>()
        val intervals = mutableListOf<Triple<String, Long, Long>>()
        val launches = mutableMapOf<String, Int>()
        fun close(key: String, at: Long) {
            val (pkg, start) = open.remove(key) ?: return
            val a = max(start, beginMs)
            val b = min(at, endMs)
            if (b > a) intervals.add(Triple(pkg, a, b))
        }
        for (e in sorted) {
            when (e.type) {
                1 -> {
                    val key = e.pkg + "|" + e.className
                    if (e.pkg.isNotEmpty() && e.pkg != excludePkg &&
                        key !in open
                    ) {
                        val firstForPkg = open.values.none { it.first == e.pkg }
                        open[key] = e.pkg to e.t
                        if (firstForPkg && e.t >= beginMs)
                            launches[e.pkg] = (launches[e.pkg] ?: 0) + 1
                    }
                }
                2, 23 -> close(e.pkg + "|" + e.className, e.t)
                16 -> open.keys.toList().forEach { close(it, e.t) }
            }
        }
        open.keys.toList().forEach { close(it, endMs) }
        // Merge per package, then union across packages.
        val perApp = mutableMapOf<String, Long>()
        val all = mutableListOf<Pair<Long, Long>>()
        for ((pkg, list) in intervals.groupBy { it.first }) {
            val merged = mergeIntervals(list.map { it.second to it.third })
            perApp[pkg] = merged.sumOf { it.second - it.first }
            all.addAll(merged)
        }
        val total = mergeIntervals(all).sumOf { it.second - it.first }
        return UsageTotals(
            perApp.filterValues { it > 0 }, launches,
            min(total, endMs - beginMs)
        )
    }

    /** Merge overlapping/touching [start,end] intervals. */
    fun mergeIntervals(
        intervals: List<Pair<Long, Long>>
    ): List<Pair<Long, Long>> {
        val sorted = intervals.filter { it.second > it.first }
            .sortedBy { it.first }
        val out = mutableListOf<Pair<Long, Long>>()
        for (iv in sorted) {
            val last = out.lastOrNull()
            if (last != null && iv.first <= last.second) {
                if (iv.second > last.second)
                    out[out.size - 1] = last.first to iv.second
            } else out.add(iv)
        }
        return out
    }

    // ---- v0.4.36 accent-derived surfaces ----

    data class SurfaceSet(
        val bg: Int, val card: Int, val cardAlt: Int,
        val text: Int, val muted: Int,
        val sheet: Int, val dock: Int
    )

    /**
     * Every surface derived from the chosen accent + theme
     * (v0.4.36). Before, Light/Dark neutrals were fixed violet
     * tints, so with a lime accent the App Usage tiles stayed
     * lavender while header/dock went green (2026-12-30
     * screenshot). Now bg/cardAlt/sheet/dock are the accent
     * blended into neutral bases at low strength, text/muted
     * stay near-neutral for contrast, AMOLED stays true black
     * surfaces with only a whisper of accent in cardAlt.
     * Contrast is unit-tested for every preset accent.
     */
    fun surfacesFor(accent: Int, mode: String): SurfaceSet =
        when (mode) {
            "amoled" -> SurfaceSet(
                bg = 0xFF000000.toInt(),
                card = 0xFF0C0C0C.toInt(),
                cardAlt = blendArgb(0xFF171717.toInt(), accent, 0.10),
                text = 0xFFEDEDED.toInt(),
                muted = 0xFFA6A6A6.toInt(),
                sheet = 0xFF050505.toInt(),
                dock = 0xFF101010.toInt()
            )
            "dark" -> SurfaceSet(
                bg = blendArgb(0xFF121212.toInt(), accent, 0.10),
                card = blendArgb(0xFF1E1E1E.toInt(), accent, 0.08),
                cardAlt = blendArgb(0xFF2A2A2A.toInt(), accent, 0.16),
                text = 0xFFF2F2F2.toInt(),
                muted = blendArgb(0xFFBDBDBD.toInt(), accent, 0.10),
                sheet = blendArgb(0xFF1A1A1A.toInt(), accent, 0.08),
                dock = blendArgb(0xFF1E1E1E.toInt(), accent, 0.08)
            )
            else -> SurfaceSet(
                bg = blendArgb(0xFFF7F7F7.toInt(), accent, 0.07),
                card = 0xFFFFFFFF.toInt(),
                cardAlt = blendArgb(0xFFEEEEEE.toInt(), accent, 0.14),
                text = 0xFF1B1B1B.toInt(),
                muted = blendArgb(0xFF5A5A5A.toInt(), accent, 0.12),
                sheet = blendArgb(0xFFFAFAFA.toInt(), accent, 0.06),
                dock = 0xFFFFFFFF.toInt()
            )
        }

    // ---- v0.4.36 diagnostics log (MiraHz shape) ----

    data class LogEntry(
        val idx: Int, val time: String, val level: String,
        val tag: String, val msg: String, val raw: String
    )

    /** Parse "yyyy-MM-dd HH:mm:ss I Tag msg" lines; anything
     *  else stays a plain Info/Log entry, never a crash. */
    fun parseLog(raw: String): List<LogEntry> {
        val out = mutableListOf<LogEntry>()
        var idx = 0
        for (line in raw.lineSequence()) {
            if (line.isBlank()) continue
            val p = line.split(" ", limit = 5)
            if (p.size == 5 && p[0].length == 10 && p[0][4] == '-' &&
                p[2] in setOf("I", "W", "E")
            ) out.add(LogEntry(idx, p[0] + " " + p[1], p[2], p[3], p[4], line))
            else out.add(LogEntry(idx, "", "I", "Log", line, line))
            idx++
        }
        return out
    }

    /** Filter by level set + search text (trim only when matching). */
    fun filterLog(
        entries: List<LogEntry>, levels: Set<String>, query: String
    ): List<LogEntry> {
        val q = query.trim()
        return entries.filter { e ->
            e.level in levels &&
                (q.isEmpty() || e.raw.contains(q, ignoreCase = true))
        }
    }

    data class LogGroup(val first: LogEntry, val times: List<String>)

    /** Group consecutive repeats, newest group first (MiraHz). */
    fun groupLogNewestFirst(entries: List<LogEntry>): List<LogGroup> {
        val groups = mutableListOf<Pair<LogEntry, MutableList<String>>>()
        for (e in entries) {
            val last = groups.lastOrNull()
            if (last != null && last.first.level == e.level &&
                last.first.tag == e.tag && last.first.msg == e.msg
            ) last.second.add(e.time)
            else groups.add(e to mutableListOf(e.time))
        }
        return groups.map { LogGroup(it.first, it.second) }.reversed()
    }

    /** Trim log bytes to newest [keepBytes], cut at a line
     *  boundary; a corrupt giant first line keeps the raw tail
     *  so the newest entry always survives (MiraHz EventLog). */
    fun trimLogBytes(bytes: ByteArray, keepBytes: Int): ByteArray {
        if (bytes.size <= keepBytes) return bytes
        val tail = bytes.copyOfRange(bytes.size - keepBytes, bytes.size)
        var cut = 0
        val search = min(tail.size, 8192)
        while (cut < search && tail[cut] != '\n'.code.toByte()) cut++
        return if (cut < search) tail.copyOfRange(cut + 1, tail.size)
        else tail
    }
}
