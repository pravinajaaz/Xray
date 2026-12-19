package com.xray.wamcp

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import java.io.File

/** Decrypts a msgstore.db.crypt15 with the saved 64-digit key and imports every chat. */
class BackupImportActivity : Activity() {
    private lateinit var out: TextView
    private lateinit var bar: ProgressBar
    private var uri: Uri? = null
    private var started = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (16 * resources.displayMetrics.density).toInt()
        out = TextView(this).apply { textSize = 16f }
        bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 1000 }
        setContentView(ScrollView(this).apply {
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(pad, pad, pad, pad)
                addView(out); addView(bar)
                addView(Button(context).apply { text = "Done"; setOnClickListener { finish() } })
            })
        })
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        @Suppress("DEPRECATION")
        uri = when (intent.action) {
            Intent.ACTION_SEND -> if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                else intent.getParcelableExtra(Intent.EXTRA_STREAM)
            else -> intent.data
        }
        if (uri == null) { out.text = "No backup file was given."; return }
        if (KeyVault.load(this) == null) {
            out.text = "Save your 64-digit backup key in WA MCP Bridge first (Past messages → Full history)."
            return
        }
        // Contact names make private chats readable; importing works without them.
        if (checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            out.text = "Allow contacts so chats show names instead of phone numbers."
            requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS), 1)
        } else start()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        start()
    }

    private fun start() {
        if (started) return
        started = true
        val src = uri!!
        val key = KeyVault.load(this)!!
        val total = size(src)
        out.text = "Decrypting backup…"
        Thread {
            val tmp = File(cacheDir, "msgstore-decrypted.db")
            try {
                val parsedKey = BackupDecryptor.parseKey(key)
                val result = contentResolver.openInputStream(src)!!.use { input ->
                    tmp.outputStream().use { o ->
                        BackupDecryptor.decrypt(input, parsedKey, o) { read ->
                            if (total > 0) runOnUiThread { bar.progress = (read * 1000 / total).toInt() }
                        }
                    }
                }
                val db = SQLiteDatabase.openDatabase(tmp.path, null, SQLiteDatabase.OPEN_READONLY)
                val r = db.use {
                    val reader = BackupReader(this, it)
                    val count = reader.count().coerceAtLeast(1)
                    runOnUiThread { out.text = "Importing messages…"; bar.progress = 0 }
                    MessageStore.get(this).importBackup(reader.rows()) { seen ->
                        runOnUiThread {
                            out.text = "Importing messages… $seen"
                            bar.progress = (seen.toLong() * 1000 / count).toInt().coerceAtMost(1000)
                        }
                    }
                }
                WaNotificationListener.forgetJidCache()
                val chats = MessageStore.get(this).listChats(null, 100000).size
                runOnUiThread {
                    bar.progress = 1000
                    out.text = "✅ Backup imported.\n${r.added} messages added, ${r.skipped} already stored.\n" +
                        "$chats chats are now available to Claude." +
                        if (!result.tagVerified) "\n\n⚠️ The backup's integrity check failed, so some messages may be damaged." else ""
                }
            } catch (e: BackupDecryptor.BackupException) {
                runOnUiThread { out.text = "❌ ${e.message}" }
            } catch (e: Exception) {
                runOnUiThread { out.text = "❌ Import failed: ${e.javaClass.simpleName}: ${e.message}" }
            } finally {
                // The decrypted copy holds every chat in plain form: never keep it.
                listOf("", "-journal", "-wal", "-shm").forEach { File(tmp.path + it).delete() }
            }
        }.start()
    }

    private fun size(u: Uri): Long = try {
        contentResolver.query(u, arrayOf(OpenableColumns.SIZE), null, null, null)?.use {
            if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else -1
        } ?: -1
    } catch (_: Exception) { -1 }
}
