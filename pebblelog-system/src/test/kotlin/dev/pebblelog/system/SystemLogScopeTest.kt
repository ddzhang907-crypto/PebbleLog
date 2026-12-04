package dev.pebblelog.system

import java.io.StringReader
import org.junit.Assert.*
import org.junit.Test

class SystemLogScopeTest {
    private val scope = SystemLogScope("dev.acme.source", 120, SystemLogBuffer.MAIN, "Provision", setOf("READY"))
    private val line = " 1700000000.123456   120   124 I Provision : PB_EVENT READY"
    private val start = 1700000000123
    private fun parse(text: String) = scope.parse(text, start, start + 1000, "new-challenge")

    @Test fun restrictedArgumentsAndImmutableRules() {
        val rules = mutableSetOf("READY")
        val copy = SystemLogScope(scope.packageName, 120, SystemLogBuffer.SYSTEM, "Provision", rules)
        rules.add("NEW")
        assertEquals(setOf("READY"), copy.codes)
        assertEquals(listOf("/system/bin/logcat", "--pid=120", "--uid=10123", "-b", "system",
            "-v", "threadtime", "-v", "epoch", "-v", "usec", "-T", "1700000000.123", "Provision:I", "*:S"),
            copy.command(10123, start))
        for (tag in listOf("*", "a:S", "x\ny", "--pid", "a".repeat(24))) {
            assertThrows(IllegalArgumentException::class.java) { SystemLogScope(scope.packageName, 1, scope.buffer, tag, rules) }
        }
        for (code in listOf("access token", "READY\n", "A".repeat(33))) {
            assertThrows(IllegalArgumentException::class.java) { SystemLogScope(scope.packageName, 1, scope.buffer, "a", setOf(code)) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            SystemLogScope(scope.packageName, 1, scope.buffer, "a", setOf("A"), 60001)
        }
    }

    @Test fun acceptsOnlyExactScopeAndKnownEvent() {
        assertEquals(ScopedEntry(start, 124, 'I', "READY"), parse(line))
        for ((from, to) in listOf("120 " to "121 ", "124 I" to "0 I", "Provision" to "Other",
            ".123" to ".122", "0000.123" to "0009.123", "READY" to "READY token=synthetic",
            "READY" to "UNKNOWN", " I " to " D ", "PB_EVENT" to "PB_NOTE", "READY" to "READY\nsecret")) {
            assertNull(parse(line.replace(from, to)))
        }
        assertTrue(parse(line.replace("PB_EVENT READY", "PB_CHALLENGE new-challenge"))!!.isChallenge)
        assertNull(parse(line.replace("PB_EVENT READY", "PB_CHALLENGE stale")))
    }

    @Test fun dropsWholeOversizedLines() {
        val text = "A".repeat(20000) + line + "\n\n" + line + "\n" + "B".repeat(321)
        val input = SystemLogInput(StringReader(text))
        assertEquals(line, input.next())
        assertNull(input.next())
    }
}
