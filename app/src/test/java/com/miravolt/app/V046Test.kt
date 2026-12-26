package com.miravolt.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * v0.4.6: passport crash — "80% health ... %.0f".format() threw
 * FormatFlagsConversionMismatchException (Conversion = h) on device.
 * Guards: exact line, plus a source-wide audit of every .format()
 * string receiver so an unescaped literal % can never ship again.
 */
class V046Test {

    @Test fun months80LineExact() {
        assertEquals("80% health in about 24 months (est.)",
            Logic.months80Text(24f))
        assertEquals("80% health in about 0 months (est.)",
            Logic.months80Text(0.4f))
        val passport = Logic.passportText(92f, 6900f, 7500, 329f, "",
            null, "25 Dec 2026", listOf(Logic.months80Text(24f)))
        assertTrue(passport.contains("80% health in about 24 months"))
    }

    @Test fun validatorCatchesTheCrashString() {
        // The exact v0.4.5 string must be flagged; the fixed one clean.
        assertTrue(validate("80% health in about %.0f months (est.)")
            .isNotEmpty())
        assertTrue(validate("80%% health in about %.0f months (est.)")
            .isEmpty())
        assertTrue(validate("%.1f %%/h").isEmpty())
        assertTrue(validate("%d%%").isEmpty())
        assertTrue(validate("plain % text").isNotEmpty())
    }

    @Test fun allFormatStringsInSourceAreValid() {
        val root = listOf(
            File("app/src/main/java"), File("src/main/java"),
            File("../app/src/main/java")
        ).firstOrNull { it.isDirectory }
            ?: fail("main source tree not found from ${File(".").absolutePath}")
        val problems = mutableListOf<String>()
        var checked = 0
        (root as File).walkTopDown().filter { it.extension == "kt" }
            .forEach { f ->
                val (n, probs) = audit(f.readText())
                checked += n
                probs.forEach { problems += "${f.name}: $it" }
            }
        assertTrue("expected many format receivers, got $checked",
            checked >= 50)
        assertTrue("format problems:\n" + problems.joinToString("\n"),
            problems.isEmpty())
    }

    // ---- audit implementation (mirrors tools/format_audit.py) ----

    private data class Lit(val start: Int, val end: Int, val text: String)

    private fun literals(src: String): List<Lit> {
        val out = mutableListOf<Lit>()
        var i = 0
        while (i < src.length) {
            when {
                src.startsWith("//", i) -> {
                    val j = src.indexOf('\n', i)
                    i = if (j < 0) src.length else j
                }
                src.startsWith("/*", i) -> {
                    val j = src.indexOf("*/", i)
                    i = if (j < 0) src.length else j + 2
                }
                src.startsWith("\"\"\"", i) -> {
                    val j = src.indexOf("\"\"\"", i + 3)
                    val e = if (j < 0) src.length else j + 3
                    out += Lit(i, e, src.substring(i + 3,
                        maxOf(i + 3, e - 3)))
                    i = e
                }
                src[i] == '"' -> {
                    var j = i + 1
                    val buf = StringBuilder()
                    while (j < src.length && src[j] != '"' &&
                        src[j] != '\n') {
                        if (src[j] == '\\' && j + 1 < src.length) {
                            buf.append(src.substring(j, j + 2)); j += 2
                        } else { buf.append(src[j]); j++ }
                    }
                    out += Lit(i, minOf(j + 1, src.length), buf.toString())
                    i = j + 1
                }
                else -> i++
            }
        }
        return out
    }

    private val flagsOk = mapOf(
        'b' to "-<", 'B' to "-<", 'h' to "-<", 'H' to "-<",
        's' to "-<", 'S' to "-<", 'c' to "-<", 'C' to "-<",
        'd' to "-+ 0,(<", 'o' to "-#0<", 'x' to "-#0<", 'X' to "-#0<",
        'e' to "-#+ 0,(<", 'E' to "-#+ 0,(<", 'f' to "-#+ 0,(<",
        'g' to "-+ 0,(<", 'G' to "-+ 0,(<", 'a' to "-#+ 0<",
        'A' to "-#+ 0<", '%' to "-", 'n' to "", 't' to "-<", 'T' to "-<"
    )
    private val precOk = "bBhHsSeEfgGaA".toSet()
    private val spec = Regex("""%(\d+\$)?([-#+ 0,(<]*)(\d+)?(\.\d+)?([a-zA-Z%])""")

    /** Problems in one format string; also returns consuming spec count. */
    private fun validate(fmt: String): List<String> =
        validateCount(fmt).first

    private fun validateCount(fmtRaw: String): Pair<List<String>, Int> {
        val fmt = fmtRaw
            .replace(Regex("""\$\{[^}]*\}"""), "")
            .replace(Regex("""\$[A-Za-z_][A-Za-z0-9_]*"""), "")
        val errs = mutableListOf<String>()
        var consuming = 0
        var i = 0
        while (i < fmt.length) {
            if (fmt[i] != '%') { i++; continue }
            val m = spec.matchAt(fmt, i)
            if (m == null) {
                errs += "bad % in \"$fmt\""; i++; continue
            }
            val (idx, flags, width, prec, convS) = m.destructured
            val conv = convS[0]
            val ok = flagsOk[conv]
            if (ok == null) {
                errs += "unknown conversion %$conv in \"$fmt\""
            } else {
                for (f in flags) if (f !in ok)
                    errs += "flag '$f' mismatch conversion '$conv' in \"$fmt\""
                if (prec.isNotEmpty() && conv !in precOk)
                    errs += "precision not allowed for %$conv in \"$fmt\""
                if (('-' in flags || '0' in flags) && width.isEmpty() &&
                    conv != '%')
                    errs += "flag needs width in \"$fmt\""
            }
            if (conv != '%' && conv != 'n' && '<' !in flags) {
                consuming = if (idx.isEmpty()) consuming + 1
                    else maxOf(consuming, idx.dropLast(1).toInt())
            }
            i = m.range.last + 1
        }
        return errs to consuming
    }

    /** Audit one file: returns (receivers checked, problems). */
    private fun audit(src: String): Pair<Int, List<String>> {
        val lits = literals(src)
        val byEnd = lits.associateBy { it.end }
        val problems = mutableListOf<String>()
        var checked = 0
        for (m in Regex("""\.format\s*\(""").findAll(src)) {
            // Walk back over a string-literal concatenation chain.
            val parts = mutableListOf<Lit>()
            var pos = m.range.first
            while (true) {
                var j = pos
                while (j > 0 && src[j - 1] in " \t\r\n") j--
                val lit = byEnd[j] ?: break
                parts += lit
                var k = lit.start
                while (k > 0 && src[k - 1] in " \t\r\n") k--
                if (k > 0 && src[k - 1] == '+') pos = k - 1 else break
            }
            if (parts.isEmpty()) continue // SimpleDateFormat etc.
            parts.reverse()
            checked++
            val lineNo = src.substring(0, parts[0].start)
                .count { it == '\n' } + 1
            // Kotlin: "a" + "b".format(x) formats ONLY b; a % spec in an
            // earlier part is displayed literally (real bug, v0.4.6 fix).
            for (p in parts.dropLast(1)) {
                if (Regex("""%[-#+ 0,(]*\d*(\.\d+)?[a-zA-Z%]""")
                        .containsMatchIn(p.text))
                    problems += "line $lineNo CONCAT-SPEC literal: " +
                        "\"${p.text}\""
            }
            val fmt = parts.last().text
            // Templates inside the format string can inject a stray %.
            for (t in Regex("""\$\{([^}]*)\}|\$([A-Za-z_]\w*)""")
                    .findAll(fmt)) {
                val expr = t.groupValues[1].ifEmpty { t.groupValues[2] }
                if (expr != "decimals")
                    problems += "line $lineNo TEMPLATE in format string: " +
                        "\${$expr} :: \"$fmt\""
            }
            val (errs, consuming) = validateCount(fmt)
            errs.forEach { problems += "line $lineNo $it" }
            // Count top-level args in .format(...)
            var depth = 0; var commas = 0; var has = false
            var inStr = false; var esc = false; var k = m.range.last + 1
            while (k < src.length) {
                val ch = src[k]
                when {
                    inStr -> when {
                        esc -> esc = false
                        ch == '\\' -> esc = true
                        ch == '"' -> inStr = false
                    }
                    ch == '"' -> inStr = true
                    ch in "([{" -> depth++
                    ch in ")]}" -> { if (depth == 0) break; depth-- }
                    ch == ',' && depth == 0 -> commas++
                }
                if (!ch.isWhitespace()) has = true
                k++
            }
            val nargs = if (has) commas + 1 else 0
            if (consuming != nargs)
                problems += "line $lineNo arg count specs=$consuming " +
                    "args=$nargs :: \"$fmt\""
        }
        return checked to problems
    }
}
