package com.xray.wamcp

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.zip.ZipInputStream

/**
 * Receives a chat exported from WhatsApp (Chat → ⋮ → More → Export chat →
 * share to WA MCP Bridge) and adds its messages to the store.
 */
class ImportActivity : Activity() {
    private lateinit var out: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (16 * resources.displayMetrics.density).toInt()
        out = TextView(this).apply { textSize = 16f; text = "Importing…" }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            addView(out)
            addView(Button(context).apply { text = "Done"; setOnClickListener { finish() } })
        }
        setContentView(ScrollView(this).apply { addView(root) })

        val uris = urisFrom(intent)
        val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT)
            ?: intent.getStringExtra(Intent.EXTRA_TITLE)
        if (uris.isEmpty()) {
            out.text = "Nothing to import. In WhatsApp open a chat → ⋮ → More → Export chat, then pick WA MCP Bridge."
            return
        }
        Thread {
            val report = StringBuilder()
            for (uri in uris) {
                report.append(try { importOne(uri, subject) } catch (e: Exception) { "❌ Could not import: ${e.message}" })
                    .append("\n\n")
            }
            runOnUiThread { out.text = report.toString().trim() }
        }.start()
    }

    private fun importOne(uri: Uri, subject: String?): String {
        val displayName = displayName(uri)
        val isZip = displayName?.endsWith(".zip", true) == true ||
            contentResolver.getType(uri)?.contains("zip") == true
        var entryName: String? = null
        val text = if (isZip) {
            ZipInputStream(open(uri)).use { zip ->
                generateSequence { zip.nextEntry }.firstOrNull { it.name.endsWith(".txt", true) }
                    ?.let { entryName = it.name; zip.readBytes().toString(Charsets.UTF_8) }
                    ?: throw IllegalArgumentException("the zip file has no chat .txt inside")
            }
        } else {
            open(uri).use { it.readBytes().toString(Charsets.UTF_8) }
        }

        val parsed = ChatExportParser.parse(text)
        if (parsed.messages.isEmpty()) {
            return "❌ ${displayName ?: "File"}: no messages found. Is it a WhatsApp chat export (.txt)?"
        }
        val chatName = ChatExportParser.chatNameFrom(subject)
            ?: ChatExportParser.chatNameFrom(displayName?.takeIf { it.contains("WhatsApp", true) })
            ?: ChatExportParser.chatNameFrom(entryName)
            ?: ChatExportParser.chatNameFrom(displayName)
            ?: "Imported chat"
        val isGroup = parsed.senders.size > 2
        val store = MessageStore.get(this)
        val key = store.chatKeyForName(chatName)
        val r = store.importMessages(key, chatName, isGroup, parsed.messages)
        return "✅ $chatName\n${r.added} messages added, ${r.skipped} already stored.\n" +
            "Claude can now read this chat's history."
    }

    /**
     * Opens the shared file. WhatsApp puts the chat name in the address
     * unencoded, so a '#' in a group name cuts the address short and WhatsApp
     * can't find its own file. Retry with the '#' encoded.
     */
    private fun open(uri: Uri): java.io.InputStream {
        try {
            return contentResolver.openInputStream(uri) ?: throw java.io.FileNotFoundException(uri.toString())
        } catch (e: Exception) {
            val raw = uri.toString()
            if (!raw.contains('#')) throw e
            val fixed = Uri.parse(raw.replace("#", "%23"))
            try {
                return contentResolver.openInputStream(fixed) ?: throw e
            } catch (_: Exception) {
                throw IllegalStateException(
                    "WhatsApp can't share this chat because its name contains '#'. " +
                        "This is a WhatsApp bug: the '#' cuts off the file's address. Workarounds: rename the group " +
                        "without '#' (if group settings allow it), or rely on new messages, which still arrive from notifications."
                )
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun urisFrom(i: Intent): List<Uri> = when (i.action) {
        Intent.ACTION_SEND -> listOfNotNull(
            if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            else i.getParcelableExtra(Intent.EXTRA_STREAM)
        )
        Intent.ACTION_SEND_MULTIPLE -> {
            val all: List<Uri> = (if (Build.VERSION.SDK_INT >= 33) i.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                else i.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)) ?: emptyList()
            // An export "with media" sends the .txt plus every photo; keep only the chat text.
            all.filter { u ->
                val n = displayName(u) ?: ""
                n.endsWith(".txt", true) || n.endsWith(".zip", true) || contentResolver.getType(u) == "text/plain"
            }
        }
        else -> listOfNotNull(i.data)
    }

    private fun displayName(uri: Uri): String? = try {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    } catch (_: Exception) { null } ?: uri.lastPathSegment
}
