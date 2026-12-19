package com.xray.wamcp

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.provider.ContactsContract

/** Reads chats and messages out of a decrypted WhatsApp msgstore.db. */
class BackupReader(private val context: Context, private val db: SQLiteDatabase) {
    private val names = HashMap<String, String?>()
    private val canReadContacts =
        context.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    fun count(): Int = try {
        db.rawQuery("SELECT COUNT(*) FROM ${if (hasTable("message")) "message" else "messages"}", null)
            .use { if (it.moveToFirst()) it.getInt(0) else 0 }
    } catch (_: Exception) { 0 }

    fun rows(): Sequence<MessageStore.BackupRow> = when {
        hasTable("message") && hasTable("chat") && hasTable("jid") -> modern()
        hasTable("messages") -> legacy()
        else -> throw BackupDecryptor.BackupException("The backup has no message table that this app knows.")
    }

    private fun modern(): Sequence<MessageStore.BackupRow> = sequence {
        val map = hasTable("jid_map")
        val sql = """
            SELECT m.key_id, m.from_me, m.timestamp, m.message_type, m.text_data,
              ${if (map) "COALESCE(cpj.raw_string, cj.raw_string)" else "cj.raw_string"},
              ${if (map) "COALESCE(cpj.server, cj.server)" else "cj.server"},
              ${if (map) "COALESCE(cpj.user, cj.user)" else "cj.user"},
              c.subject,
              ${if (map) "COALESCE(spj.user, sj.user)" else "sj.user"},
              ${if (map) "COALESCE(spj.server, sj.server)" else "sj.server"}
            FROM message m
            JOIN chat c ON c._id = m.chat_row_id
            JOIN jid cj ON cj._id = c.jid_row_id
            ${if (map) "LEFT JOIN jid_map cm ON cm.lid_row_id = c.jid_row_id LEFT JOIN jid cpj ON cpj._id = cm.jid_row_id" else ""}
            LEFT JOIN jid sj ON sj._id = m.sender_jid_row_id
            ${if (map) "LEFT JOIN jid_map sm ON sm.lid_row_id = m.sender_jid_row_id LEFT JOIN jid spj ON spj._id = sm.jid_row_id" else ""}
            WHERE m.timestamp > 0 AND cj.server IN ('s.whatsapp.net', 'g.us', 'lid')
            ORDER BY m.chat_row_id, m.timestamp
        """.trimIndent()
        db.rawQuery(sql, null).use { c ->
            while (c.moveToNext()) {
                val text = describe(c.getInt(3), c.getStringOrNull(4)) ?: continue
                val chatJid = c.getString(5) ?: continue
                val chatServer = c.getString(6)
                val chatUser = c.getString(7) ?: ""
                val isGroup = chatServer == "g.us"
                val chatName = if (isGroup) c.getStringOrNull(8) ?: "Group $chatUser" else personName(chatUser, chatServer)
                val outgoing = c.getInt(1) == 1
                val sender = when {
                    outgoing -> "me"
                    isGroup -> c.getStringOrNull(9)?.let { personName(it, c.getStringOrNull(10)) } ?: "unknown member"
                    else -> chatName
                }
                yield(MessageStore.BackupRow(
                    msgId = c.getStringOrNull(0) ?: "${chatJid}_${c.getLong(2)}",
                    chatKey = chatJid, chatName = chatName, isGroup = isGroup,
                    sender = sender, text = text, timestamp = c.getLong(2), outgoing = outgoing,
                ))
            }
        }
    }

    /** Pre-2022 layout: one "messages" table keyed by key_remote_jid. */
    private fun legacy(): Sequence<MessageStore.BackupRow> = sequence {
        val subjects = HashMap<String, String>()
        if (hasTable("chat_list")) db.rawQuery("SELECT key_remote_jid, subject FROM chat_list", null).use { c ->
            while (c.moveToNext()) c.getStringOrNull(1)?.let { subjects[c.getString(0)] = it }
        }
        db.rawQuery(
            "SELECT key_id, key_from_me, timestamp, media_wa_type, COALESCE(data, media_caption), key_remote_jid, remote_resource, status " +
                "FROM messages WHERE timestamp > 0 AND (key_remote_jid LIKE '%@s.whatsapp.net' OR key_remote_jid LIKE '%@g.us') " +
                "ORDER BY key_remote_jid, timestamp", null
        ).use { c ->
            while (c.moveToNext()) {
                if (c.getInt(7) == 6) continue // system message
                val text = describe(c.getInt(3), c.getStringOrNull(4)) ?: continue
                val jid = c.getString(5)
                val isGroup = jid.endsWith("@g.us")
                val user = jid.substringBefore('@')
                val chatName = if (isGroup) subjects[jid] ?: "Group $user" else personName(user, "s.whatsapp.net")
                val outgoing = c.getInt(1) == 1
                val sender = when {
                    outgoing -> "me"
                    isGroup -> c.getStringOrNull(6)?.let { personName(it.substringBefore('@'), it.substringAfter('@')) } ?: "unknown member"
                    else -> chatName
                }
                yield(MessageStore.BackupRow(c.getString(0), jid, chatName, isGroup, sender, text, c.getLong(2), outgoing))
            }
        }
    }

    /** Text for a message, or null to leave it out (system messages, empty rows). */
    private fun describe(type: Int, text: String?): String? {
        val label = when (type) {
            0 -> null
            1 -> "[photo]"
            2 -> "[audio]"
            3 -> "[video]"
            4 -> "[contact card]"
            5, 16 -> "[location]"
            9 -> "[document]"
            13 -> "[GIF]"
            15 -> "[deleted message]"
            20 -> "[sticker]"
            42 -> "[view-once photo]"
            43 -> "[view-once video]"
            7 -> return null // system message
            else -> if (text.isNullOrBlank()) return null else null
        }
        val t = text?.takeIf { it.isNotBlank() }
        return when {
            label == null -> t
            t == null -> label
            else -> "$label $t"
        }
    }

    /** Contact name for a phone number, or +number. */
    private fun personName(user: String, server: String?): String {
        if (server == "lid") return "member ${user.takeLast(4)}"
        return names.getOrPut(user) { lookup(user) } ?: "+$user"
    }

    private fun lookup(number: String): String? {
        if (!canReadContacts) return null
        return try {
            val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode("+$number"))
            context.contentResolver.query(uri, arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
        } catch (_: Exception) { null }
    }

    private fun hasTable(name: String): Boolean =
        db.rawQuery("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?", arrayOf(name)).use { it.moveToFirst() }

    private fun android.database.Cursor.getStringOrNull(i: Int): String? = if (isNull(i)) null else getString(i)
}
