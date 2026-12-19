package com.xray.wamcp

import java.util.Calendar
import java.util.TimeZone

/**
 * Parses the .txt file WhatsApp's "Export chat" produces. Handles the Android
 * layout ("19/12/2026, 8:06 am - Name: text") and the iPhone one
 * ("[19/12/26, 8:06:12 AM] Name: text"), day-first or month-first dates,
 * 12- or 24-hour times, and messages that span several lines. System lines
 * ("Messages are end-to-end encrypted", "X added Y") are left out.
 */
object ChatExportParser {
    data class Message(val sender: String, val text: String, val timestamp: Long)
    data class Result(val messages: List<Message>, val senders: Set<String>)

    private const val DATE = """(\d{1,4})[/.\-](\d{1,2})[/.\-](\d{1,4}),?\s+(\d{1,2})[:.](\d{2})(?:[:.](\d{2}))?\s*([aApP]\.?\s?[mM]\.?)?"""
    private val ANDROID = Regex("""^$DATE\s+-\s+(.*)$""")
    private val IOS = Regex("""^\[$DATE\]\s+(.*)$""")

    private class Raw(val a: Int, val b: Int, val c: Int, val h: Int, val min: Int, val sec: Int, val ampm: String?, var rest: String)

    fun parse(content: String, tz: TimeZone = TimeZone.getDefault()): Result {
        val raws = mutableListOf<Raw>()
        for (rawLine in content.lineSequence()) {
            val line = rawLine
                .replace('\u202F', ' ').replace('\u00A0', ' ')
                .replace("\u200E", "").replace("\u200F", "").replace("\uFEFF", "")
                .trimEnd('\r')
            val m = ANDROID.matchEntire(line) ?: IOS.matchEntire(line)
            if (m != null) {
                val g = m.groupValues
                raws += Raw(
                    g[1].toInt(), g[2].toInt(), g[3].toInt(), g[4].toInt(), g[5].toInt(),
                    g[6].toIntOrNull() ?: 0, g[7].ifBlank { null }, g[8]
                )
            } else if (raws.isNotEmpty()) {
                raws.last().rest += "\n" + line // continuation of a multi-line message
            }
        }

        // Work out the date order from the whole file: year-first, day-first or month-first.
        val yearFirst = raws.any { it.a > 31 }
        val monthFirst = !yearFirst && raws.none { it.a > 12 } && raws.any { it.b > 12 }

        val cal = Calendar.getInstance(tz)
        val messages = mutableListOf<Message>()
        val senders = linkedSetOf<String>()
        for (r in raws) {
            val (y, mo, d) = when {
                yearFirst -> Triple(r.a, r.b, r.c)
                monthFirst -> Triple(r.c, r.a, r.b)
                else -> Triple(r.c, r.b, r.a)
            }
            val year = if (y < 100) 2000 + y else y
            var hour = r.h
            r.ampm?.lowercase()?.let { p ->
                val pm = p.startsWith("p")
                if (pm && hour < 12) hour += 12
                if (!pm && hour == 12) hour = 0
            }
            cal.clear()
            cal.set(year, mo - 1, d, hour, r.min, r.sec)

            val colon = r.rest.indexOf(": ")
            if (colon <= 0) continue // system message
            val sender = r.rest.substring(0, colon).trim()
            val text = r.rest.substring(colon + 2).trimEnd()
            if (sender.isEmpty() || text.isEmpty()) continue
            senders += sender
            messages += Message(sender, text, cal.timeInMillis)
        }
        return Result(messages, senders)
    }

    /** "WhatsApp Chat with Alice.txt" / "WhatsApp Chat - Team.zip" → "Alice" / "Team". */
    fun chatNameFrom(label: String?): String? {
        if (label.isNullOrBlank()) return null
        var s = label.trim().substringAfterLast('/')
        s = s.replace(Regex("""\.(txt|zip)$""", RegexOption.IGNORE_CASE), "")
        s = s.replace(Regex("""^WhatsApp\s+Chat\s*(with|-|–|:)\s*""", RegexOption.IGNORE_CASE), "")
        s = s.replace(Regex("""\s*\(\d+\)$"""), "") // "name (1)" from repeated downloads
        return s.trim().ifBlank { null }
    }
}
