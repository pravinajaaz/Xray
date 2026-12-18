package com.xray.wamcp

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ToolError(message: String) : Exception(message)

/** The MCP tools: their schemas and what they do. */
class McpTools(private val context: Context) {
    private val store get() = MessageStore.get(context)
    private val prefs get() = Prefs(context)

    fun list(): JSONArray {
        val tools = JSONArray()
        tools.put(tool(
            "whatsapp_status",
            "Status of the WhatsApp bridge on the phone: whether notification access is on, how many messages are stored, whether sending is allowed, and which chats can be replied to right now.",
            props(), readOnly = true,
        ))
        tools.put(tool(
            "list_chats",
            "List WhatsApp chats seen on this phone, most recent first, with the last message of each. Only messages that arrived as notifications since the app was set up are known.",
            props(
                "query" to str("Optional text to filter chat names by."),
                "limit" to int("Maximum chats to return (default 30, max 200)."),
            ), readOnly = true,
        ))
        tools.put(tool(
            "get_messages",
            "Get messages of one WhatsApp chat, oldest first. 'chat' is a chat_id from list_chats or a contact or group name.",
            props(
                "chat" to str("chat_id or contact/group name."),
                "limit" to int("Maximum messages (default 50, max 500)."),
                "before" to str("Optional ISO date-time or epoch milliseconds: only messages before this, to page back."),
            ), required = listOf("chat"), readOnly = true,
        ))
        tools.put(tool(
            "get_recent_messages",
            "Get WhatsApp messages from all chats received in the last N hours, oldest first. Good for 'what did I miss?'.",
            props(
                "hours" to num("How many hours back to look (default 24)."),
                "limit" to int("Maximum messages (default 200, max 1000)."),
            ), readOnly = true,
        ))
        tools.put(tool(
            "search_messages",
            "Search stored WhatsApp messages by text or sender name, newest first.",
            props(
                "query" to str("Text to search for."),
                "chat" to str("Optional chat_id or name to search within."),
                "limit" to int("Maximum results (default 50, max 500)."),
            ), required = listOf("query"), readOnly = true,
        ))
        tools.put(tool(
            "send_message",
            "Send a WhatsApp reply in a chat, using the reply button of that chat's latest notification. Works only for chats listed as repliable in whatsapp_status, and only if the owner turned on sending in the app. Always confirm the exact text with the user before calling.",
            props(
                "chat" to str("chat_id or contact/group name."),
                "text" to str("Message text to send."),
            ), required = listOf("chat", "text"), readOnly = false,
        ))
        tools.put(tool(
            "mark_as_read",
            "Mark a WhatsApp chat as read, using its notification's 'Mark as read' button.",
            props("chat" to str("chat_id or contact/group name.")),
            required = listOf("chat"), readOnly = false,
        ))
        return tools
    }

    fun call(name: String, args: JSONObject): Any = when (name) {
        "whatsapp_status" -> status()
        "list_chats" -> listChats(args)
        "get_messages" -> getMessages(args)
        "get_recent_messages" -> recent(args)
        "search_messages" -> search(args)
        "send_message" -> send(args)
        "mark_as_read" -> markRead(args)
        else -> throw ToolError("Unknown tool: $name")
    }

    private fun status() = JSONObject().apply {
        put("notification_access", WaNotificationListener.connected)
        put("stored_messages", store.count())
        put("sending_allowed", prefs.allowSend)
        put("retention_days", prefs.retentionDays)
        put("repliable_chats", JSONArray().apply {
            ReplyRegistry.all().filter { it.reply != null }.forEach {
                put(JSONObject().put("chat_id", it.chatKey).put("name", it.chatName)
                    .put("notification_showing", it.notificationActive)
                    .put("last_notification", iso(it.postedAt)))
            }
        })
        if (!WaNotificationListener.connected) {
            put("hint", "Notification access is off. Open the WA MCP Bridge app on the phone and grant it.")
        }
    }

    private fun listChats(a: JSONObject): JSONObject {
        val chats = store.listChats(a.optStringOrNull("query"), a.optLimit(30, 200))
        return JSONObject().put("chats", JSONArray().apply {
            chats.forEach { c ->
                put(JSONObject()
                    .put("chat_id", c.chatKey).put("name", c.chatName).put("is_group", c.isGroup)
                    .put("app", c.app).put("last_message_at", iso(c.lastTimestamp))
                    .put("last_sender", c.lastSender).put("last_text", c.lastText.take(200))
                    .put("stored_messages", c.messageCount)
                    .put("can_reply", ReplyRegistry.get(c.chatKey)?.reply != null))
            }
        })
    }

    private fun getMessages(a: JSONObject): JSONObject {
        val (key, name) = resolveChat(a.requireString("chat"))
        val before = a.optStringOrNull("before")?.let { parseTime(it) }
        val msgs = store.messagesForChat(key, a.optLimit(50, 500), before)
        return JSONObject().put("chat_id", key).put("name", name)
            .put("can_reply", ReplyRegistry.get(key)?.reply != null)
            .put("messages", msgs.toJson(includeChat = false))
    }

    private fun recent(a: JSONObject): JSONObject {
        val hours = if (a.has("hours")) a.getDouble("hours") else 24.0
        val since = System.currentTimeMillis() - (hours * 3_600_000).toLong()
        return JSONObject().put("since", iso(since))
            .put("messages", store.recent(since, a.optLimit(200, 1000)).toJson(includeChat = true))
    }

    private fun search(a: JSONObject): JSONObject {
        val q = a.requireString("query")
        val chatKey = a.optStringOrNull("chat")?.let { resolveChat(it).first }
        return JSONObject().put("query", q)
            .put("messages", store.search(q, chatKey, a.optLimit(50, 500)).toJson(includeChat = true))
    }

    private fun send(a: JSONObject): JSONObject {
        if (!prefs.allowSend) {
            throw ToolError("Sending is turned off. The owner can turn on 'Allow Claude to send replies' in the WA MCP Bridge app.")
        }
        val text = a.requireString("text")
        val (key, name) = resolveChat(a.requireString("chat"), preferRepliable = true)
        val target = ReplyRegistry.get(key)?.takeIf { it.reply != null }
            ?: throw ToolError("'$name' can't be replied to right now: WhatsApp only allows replies from a chat's notification, and there is none for it since the app last started. Ask the user to send it from WhatsApp, or wait for a new message from that chat.")
        try {
            ReplyRegistry.sendReply(context, target, text)
        } catch (e: IllegalStateException) {
            throw ToolError(e.message ?: "Sending failed")
        }
        store.insert(key, target.chatName, target.isGroup, "me", text, System.currentTimeMillis(), true, target.app)
        return JSONObject().put("sent", true).put("chat_id", key).put("name", target.chatName).put("text", text)
    }

    private fun markRead(a: JSONObject): JSONObject {
        val (key, name) = resolveChat(a.requireString("chat"), preferRepliable = true)
        val target = ReplyRegistry.get(key)?.takeIf { it.markRead != null }
            ?: throw ToolError("'$name' has no notification with a 'Mark as read' button right now.")
        try {
            ReplyRegistry.markRead(context, target)
        } catch (e: IllegalStateException) {
            throw ToolError(e.message ?: "Failed")
        }
        return JSONObject().put("marked_read", true).put("chat_id", key).put("name", name)
    }

    /** Finds a chat by id, exact name, or unique partial name. */
    private fun resolveChat(ref: String, preferRepliable: Boolean = false): Pair<String, String> {
        val known = LinkedHashMap<String, String>()
        if (preferRepliable) ReplyRegistry.all().forEach { known[it.chatKey] = it.chatName }
        store.allChats().forEach { (k, n) -> known.putIfAbsent(k, n) }
        if (!preferRepliable) ReplyRegistry.all().forEach { known.putIfAbsent(it.chatKey, it.chatName) }

        known[ref]?.let { return ref to it }
        val r = ref.trim()
        known.entries.filter { it.value.equals(r, ignoreCase = true) }.let {
            if (it.size == 1) return it[0].key to it[0].value
            if (it.size > 1) throw ambiguous(r, it)
        }
        val partial = known.entries.filter { it.value.contains(r, ignoreCase = true) }
        return when (partial.size) {
            1 -> partial[0].key to partial[0].value
            0 -> throw ToolError("No chat matches '$r'. Use list_chats to see known chats.")
            else -> throw ambiguous(r, partial)
        }
    }

    private fun ambiguous(r: String, m: List<Map.Entry<String, String>>) = ToolError(
        "'$r' matches several chats; pass one chat_id: " +
            m.take(10).joinToString("; ") { "${it.value} (chat_id ${it.key})" }
    )

    private fun List<StoredMessage>.toJson(includeChat: Boolean) = JSONArray().also { arr ->
        forEach { m ->
            arr.put(JSONObject().apply {
                if (includeChat) { put("chat_id", m.chatKey); put("chat", m.chatName); put("is_group", m.isGroup) }
                put("from", m.sender)
                put("outgoing", m.outgoing)
                put("time", iso(m.timestamp))
                put("text", m.text)
            })
        }
    }

    // ---- helpers ----

    private fun iso(ts: Long): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).format(Date(ts))

    private fun parseTime(s: String): Long {
        s.toLongOrNull()?.let { return it }
        val patterns = listOf("yyyy-MM-dd'T'HH:mm:ssXXX", "yyyy-MM-dd'T'HH:mm:ss", "yyyy-MM-dd'T'HH:mm", "yyyy-MM-dd")
        for (p in patterns) {
            try { return SimpleDateFormat(p, Locale.US).parse(s)!!.time } catch (_: Exception) {}
        }
        throw ToolError("Can't read the time '$s'. Use ISO 8601, such as 2026-01-31T18:00:00.")
    }

    private fun JSONObject.optStringOrNull(k: String): String? =
        if (has(k) && !isNull(k)) optString(k).takeIf { it.isNotBlank() } else null

    private fun JSONObject.requireString(k: String): String =
        optStringOrNull(k) ?: throw ToolError("Missing required argument '$k'")

    private fun JSONObject.optLimit(def: Int, max: Int): Int =
        (if (has("limit")) optInt("limit", def) else def).coerceIn(1, max)

    private fun tool(name: String, desc: String, properties: JSONObject, required: List<String> = emptyList(), readOnly: Boolean) =
        JSONObject()
            .put("name", name)
            .put("description", desc)
            .put("inputSchema", JSONObject().put("type", "object").put("properties", properties)
                .put("required", JSONArray(required)))
            .put("annotations", JSONObject()
                .put("readOnlyHint", readOnly)
                .put("destructiveHint", false)
                .put("openWorldHint", !readOnly))

    private fun props(vararg p: Pair<String, JSONObject>) = JSONObject().apply { p.forEach { put(it.first, it.second) } }
    private fun str(d: String) = JSONObject().put("type", "string").put("description", d)
    private fun int(d: String) = JSONObject().put("type", "integer").put("description", d)
    private fun num(d: String) = JSONObject().put("type", "number").put("description", d)
}
