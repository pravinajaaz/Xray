package com.xray.wamcp

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class ChatExportParserTest {
    private val tz = TimeZone.getTimeZone("Asia/Kolkata")

    private fun ts(y: Int, mo: Int, d: Int, h: Int, mi: Int, s: Int = 0): Long =
        Calendar.getInstance(tz).apply { clear(); set(y, mo - 1, d, h, mi, s) }.timeInMillis

    @Test fun androidDayFirst12h() {
        val txt = """
            19/12/2026, 8:06 am - Messages and calls are end-to-end encrypted.
            19/12/2026, 8:06 am - Ravi: Good morning
            19/12/2026, 1:15${'\u202F'}pm - Priya Kumar: Line one
            line two
            19/12/2026, 1:16 pm - Ravi added Anil
        """.trimIndent()
        val r = ChatExportParser.parse(txt, tz)
        assertEquals(2, r.messages.size)
        assertEquals("Ravi", r.messages[0].sender)
        assertEquals(ts(2026, 12, 19, 8, 6), r.messages[0].timestamp)
        assertEquals("Line one\nline two", r.messages[1].text)
        assertEquals(ts(2026, 12, 19, 13, 15), r.messages[1].timestamp)
    }

    @Test fun androidMonthFirst24h() {
        val txt = "12/19/26, 20:05 - Bob: hi: there\n1/2/27, 00:01 - Al: yo"
        val r = ChatExportParser.parse(txt, tz)
        assertEquals("hi: there", r.messages[0].text)
        assertEquals(ts(2026, 12, 19, 20, 5), r.messages[0].timestamp)
        assertEquals(ts(2027, 1, 2, 0, 1), r.messages[1].timestamp)
    }

    @Test fun iphoneFormat() {
        val txt = "\u200E[19/12/26, 8:06:12${'\u202F'}AM] Ravi: hello\n[19/12/26, 12:00:00 AM] Ravi: midnight"
        val r = ChatExportParser.parse(txt, tz)
        assertEquals(ts(2026, 12, 19, 8, 6, 12), r.messages[0].timestamp)
        assertEquals(ts(2026, 12, 19, 0, 0, 0), r.messages[1].timestamp)
    }

    @Test fun chatNames() {
        assertEquals("Sangamam #30 - AI Edition", ChatExportParser.chatNameFrom("WhatsApp Chat with Sangamam #30 - AI Edition.txt"))
        assertEquals("Team", ChatExportParser.chatNameFrom("WhatsApp Chat - Team.zip"))
        assertEquals("Alice", ChatExportParser.chatNameFrom("WhatsApp Chat with Alice (1).txt"))
    }
}
