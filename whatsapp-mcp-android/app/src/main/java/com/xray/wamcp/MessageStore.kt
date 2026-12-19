package com.xray.wamcp

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

data class StoredMessage(
    val id: Long,
    val chatKey: String,
    val chatName: String,
    val isGroup: Boolean,
    val sender: String,
    val text: String,
    val timestamp: Long,
    val outgoing: Boolean,
    val app: String,
)

data class ChatSummary(
    val chatKey: String,
    val chatName: String,
    val isGroup: Boolean,
    val app: String,
    val lastTimestamp: Long,
    val lastSender: String,
    val lastText: String,
    val messageCount: Int,
)

/** SQLite store of every WhatsApp message seen in a notification. */
class MessageStore private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "messages.db", null, 2) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE messages (
              id INTEGER PRIMARY KEY AUTOINCREMENT,
              chat_key TEXT NOT NULL,
              chat_name TEXT NOT NULL,
              is_group INTEGER NOT NULL,
              sender TEXT NOT NULL,
              text TEXT NOT NULL,
              ts INTEGER NOT NULL,
              outgoing INTEGER NOT NULL,
              app TEXT NOT NULL,
              dedupe TEXT NOT NULL UNIQUE,
              imported INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_chat_ts ON messages(chat_key, ts)")
        db.execSQL("CREATE INDEX idx_ts ON messages(ts)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) db.execSQL("ALTER TABLE messages ADD COLUMN imported INTEGER NOT NULL DEFAULT 0")
    }

    /** Inserts a message; returns false if it was already stored. */
    fun insert(
        chatKey: String, chatName: String, isGroup: Boolean, sender: String,
        text: String, ts: Long, outgoing: Boolean, app: String,
    ): Boolean {
        val dedupe = "$app|$chatKey|$sender|$ts|$text"
        val cv = ContentValues().apply {
            put("chat_key", chatKey)
            put("chat_name", chatName)
            put("is_group", if (isGroup) 1 else 0)
            put("sender", sender)
            put("text", text)
            put("ts", ts)
            put("outgoing", if (outgoing) 1 else 0)
            put("app", app)
            put("dedupe", dedupe)
        }
        return writableDatabase.insertWithOnConflict(
            "messages", null, cv, SQLiteDatabase.CONFLICT_IGNORE
        ) != -1L
    }

    fun listChats(query: String?, limit: Int): List<ChatSummary> {
        val args = mutableListOf<String>()
        val where = if (!query.isNullOrBlank()) {
            args += "%${query.trim()}%"; "WHERE m.chat_name LIKE ?"
        } else ""
        args += limit.toString()
        val sql = """
            SELECT m.chat_key, m.chat_name, m.is_group, m.app, m.ts, m.sender, m.text, c.cnt
            FROM messages m
            JOIN (SELECT chat_key, MAX(id) AS max_id, COUNT(*) AS cnt FROM messages GROUP BY chat_key) c
              ON m.id = c.max_id
            $where
            ORDER BY m.ts DESC
            LIMIT ?
        """.trimIndent()
        return readableDatabase.rawQuery(sql, args.toTypedArray()).use { c ->
            buildList {
                while (c.moveToNext()) add(
                    ChatSummary(
                        chatKey = c.getString(0), chatName = c.getString(1),
                        isGroup = c.getInt(2) == 1, app = c.getString(3),
                        lastTimestamp = c.getLong(4), lastSender = c.getString(5),
                        lastText = c.getString(6), messageCount = c.getInt(7),
                    )
                )
            }
        }
    }

    /** Distinct (chat_key, chat_name) pairs, used to resolve a chat reference. */
    fun allChats(): List<Pair<String, String>> =
        readableDatabase.rawQuery(
            "SELECT chat_key, chat_name FROM messages GROUP BY chat_key ORDER BY MAX(ts) DESC", null
        ).use { c -> buildList { while (c.moveToNext()) add(c.getString(0) to c.getString(1)) } }

    fun messagesForChat(chatKey: String, limit: Int, beforeTs: Long?): List<StoredMessage> {
        val args = mutableListOf(chatKey)
        var where = "chat_key = ?"
        if (beforeTs != null) { where += " AND ts < ?"; args += beforeTs.toString() }
        args += limit.toString()
        // Newest N, then returned oldest-first so it reads like a conversation.
        return query("SELECT * FROM messages WHERE $where ORDER BY ts DESC, id DESC LIMIT ?", args)
            .reversed()
    }

    fun recent(sinceTs: Long, limit: Int): List<StoredMessage> =
        query(
            "SELECT * FROM messages WHERE ts >= ? ORDER BY ts DESC, id DESC LIMIT ?",
            listOf(sinceTs.toString(), limit.toString())
        ).reversed()

    fun search(text: String, chatKey: String?, limit: Int): List<StoredMessage> {
        val args = mutableListOf("%$text%", "%$text%")
        var where = "(text LIKE ? OR sender LIKE ?)"
        if (chatKey != null) { where += " AND chat_key = ?"; args += chatKey }
        args += limit.toString()
        return query("SELECT * FROM messages WHERE $where ORDER BY ts DESC LIMIT ?", args)
    }

    fun count(): Long =
        readableDatabase.rawQuery("SELECT COUNT(*) FROM messages", null)
            .use { if (it.moveToFirst()) it.getLong(0) else 0 }

    /** Deletes old notification messages. Imported chat history is kept. */
    fun pruneOlderThan(ts: Long): Int =
        writableDatabase.delete("messages", "ts < ? AND imported = 0", arrayOf(ts.toString()))

    /**
     * The chat_key to file an exported chat under: an existing chat with that
     * name (preferring a real WhatsApp id), or "name:<chat name>".
     */
    fun chatKeyForName(name: String): String =
        readableDatabase.rawQuery(
            "SELECT chat_key FROM messages WHERE chat_name = ? COLLATE NOCASE " +
                "ORDER BY (chat_key LIKE 'name:%'), ts DESC LIMIT 1",
            arrayOf(name)
        ).use { if (it.moveToFirst()) it.getString(0) else "name:$name" }

    /** Moves messages filed under "name:<name>" to the chat's real id once it is known. */
    fun mergeNameKey(chatKey: String, chatName: String) {
        if (chatKey.startsWith("name:")) return
        writableDatabase.execSQL(
            "UPDATE OR IGNORE messages SET chat_key = ? WHERE chat_key = ?",
            arrayOf(chatKey, "name:$chatName")
        )
    }

    data class BackupRow(
        val msgId: String, val chatKey: String, val chatName: String, val isGroup: Boolean,
        val sender: String, val text: String, val timestamp: Long, val outgoing: Boolean,
    )

    /** The chat_key of a chat with a real WhatsApp id (from a backup) by its name, if known. */
    fun jidForName(name: String): String? =
        readableDatabase.rawQuery(
            "SELECT chat_key FROM messages WHERE chat_name = ? AND chat_key LIKE '%@%' ORDER BY ts DESC LIMIT 1",
            arrayOf(name)
        ).use { if (it.moveToFirst()) it.getString(0) else null }

    /** Re-files messages stored under a name-based or other non-WhatsApp key onto the chat's WhatsApp id. */
    fun mergeIntoJid(jid: String, name: String) {
        writableDatabase.execSQL(
            "UPDATE OR IGNORE messages SET chat_key = ? WHERE chat_name = ? AND chat_key != ? AND chat_key NOT LIKE '%@%'",
            arrayOf(jid, name, jid)
        )
    }

    /**
     * Adds messages from a decrypted WhatsApp backup (imported = 2). Re-importing
     * is cheap: each WhatsApp message id is stored once. Messages already
     * captured from notifications or chat exports are skipped by matching chat,
     * text and time.
     */
    fun importBackup(rows: Sequence<BackupRow>, onProgress: (Int) -> Unit): ImportResult {
        val db = writableDatabase
        val firstOther = db.rawQuery("SELECT MIN(ts) FROM messages WHERE imported != 2", null)
            .use { if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else Long.MAX_VALUE }
        var added = 0
        var skipped = 0
        var seen = 0
        val merged = HashSet<String>()
        db.beginTransaction()
        try {
            for (r in rows) {
                if (merged.add(r.chatKey)) mergeIntoJid(r.chatKey, r.chatName)
                val dup = r.timestamp >= firstOther - 120_000 && db.rawQuery(
                    "SELECT 1 FROM messages WHERE chat_key = ? AND text = ? AND ts BETWEEN ? AND ? AND imported != 2 LIMIT 1",
                    arrayOf(r.chatKey, r.text, (r.timestamp - 120_000).toString(), (r.timestamp + 120_000).toString())
                ).use { it.moveToFirst() }
                if (dup) {
                    skipped++
                } else {
                    val cv = ContentValues().apply {
                        put("chat_key", r.chatKey)
                        put("chat_name", r.chatName)
                        put("is_group", if (r.isGroup) 1 else 0)
                        put("sender", r.sender)
                        put("text", r.text)
                        put("ts", r.timestamp)
                        put("outgoing", if (r.outgoing) 1 else 0)
                        put("app", "WhatsApp")
                        put("dedupe", "wa|${r.chatKey}|${r.msgId}|${if (r.outgoing) 1 else 0}")
                        put("imported", 2)
                    }
                    if (db.insertWithOnConflict("messages", null, cv, SQLiteDatabase.CONFLICT_IGNORE) != -1L) added++ else skipped++
                }
                if (++seen % 5000 == 0) {
                    db.setTransactionSuccessful(); db.endTransaction(); db.beginTransaction()
                    onProgress(seen)
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        onProgress(seen)
        return ImportResult(added, skipped)
    }

    data class ImportResult(val added: Int, val skipped: Int)

    /**
     * Adds messages from a WhatsApp chat export. Exports have minute precision,
     * so a message already stored from a notification (same chat, sender and
     * text within two minutes) is skipped rather than added twice.
     */
    fun importMessages(chatKey: String, chatName: String, isGroup: Boolean, msgs: List<ChatExportParser.Message>): ImportResult {
        val db = writableDatabase
        var added = 0
        var skipped = 0
        db.beginTransaction()
        try {
            for (m in msgs) {
                val exists = db.rawQuery(
                    "SELECT 1 FROM messages WHERE chat_key = ? AND sender = ? AND text = ? AND ts BETWEEN ? AND ? LIMIT 1",
                    arrayOf(chatKey, m.sender, m.text, (m.timestamp - 120_000).toString(), (m.timestamp + 120_000).toString())
                ).use { it.moveToFirst() }
                if (exists) { skipped++; continue }
                val cv = ContentValues().apply {
                    put("chat_key", chatKey)
                    put("chat_name", chatName)
                    put("is_group", if (isGroup) 1 else 0)
                    put("sender", m.sender)
                    put("text", m.text)
                    put("ts", m.timestamp)
                    put("outgoing", 0)
                    put("app", "WhatsApp")
                    put("dedupe", "import|$chatKey|${m.sender}|${m.timestamp}|${m.text}")
                    put("imported", 1)
                }
                if (db.insertWithOnConflict("messages", null, cv, SQLiteDatabase.CONFLICT_IGNORE) != -1L) added++ else skipped++
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return ImportResult(added, skipped)
    }

    fun clear() { writableDatabase.delete("messages", null, null) }

    private fun query(sql: String, args: List<String>): List<StoredMessage> =
        readableDatabase.rawQuery(sql, args.toTypedArray()).use { c -> buildList { while (c.moveToNext()) add(c.toMessage()) } }

    private fun Cursor.toMessage() = StoredMessage(
        id = getLong(getColumnIndexOrThrow("id")),
        chatKey = getString(getColumnIndexOrThrow("chat_key")),
        chatName = getString(getColumnIndexOrThrow("chat_name")),
        isGroup = getInt(getColumnIndexOrThrow("is_group")) == 1,
        sender = getString(getColumnIndexOrThrow("sender")),
        text = getString(getColumnIndexOrThrow("text")),
        timestamp = getLong(getColumnIndexOrThrow("ts")),
        outgoing = getInt(getColumnIndexOrThrow("outgoing")) == 1,
        app = getString(getColumnIndexOrThrow("app")),
    )

    companion object {
        @Volatile private var instance: MessageStore? = null
        fun get(context: Context): MessageStore =
            instance ?: synchronized(this) { instance ?: MessageStore(context).also { instance = it } }
    }
}
