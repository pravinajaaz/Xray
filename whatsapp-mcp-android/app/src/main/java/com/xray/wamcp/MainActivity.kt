package com.xray.wamcp

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.net.Inet4Address
import java.net.NetworkInterface

class MainActivity : Activity() {
    private lateinit var prefs: Prefs
    private lateinit var statusText: TextView
    private lateinit var urlText: TextView
    private lateinit var serverButton: Button
    private lateinit var accessButton: Button
    private lateinit var batteryButton: Button
    private lateinit var keyStatus: TextView
    private val handler = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() { refresh(); handler.postDelayed(this, 2000) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        setContentView(buildUi())
    }

    override fun onResume() { super.onResume(); handler.post(ticker) }
    override fun onPause() { super.onPause(); handler.removeCallbacks(ticker) }

    private fun buildUi(): View {
        val pad = dp(16)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        root.addView(header("WA MCP Bridge"))
        root.addView(body("Lets Claude read your WhatsApp messages from this phone's notifications, through an MCP server running in this app."))

        statusText = body("").also { root.addView(it) }

        root.addView(header("1. Notification access"))
        root.addView(body("Required. If the switch is greyed out on Android 13+, open App info for this app, tap ⋮, then 'Allow restricted settings'."))
        accessButton = button("Grant notification access") {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }.also { root.addView(it) }
        batteryButton = button("Let it run in the background (battery)") { askBatteryExemption() }
            .also { root.addView(it) }

        root.addView(header("2. Server"))
        serverButton = button("Start server") {
            if (McpService.running) McpService.stop(this) else McpService.start(this)
            handler.postDelayed({ refresh() }, 400)
        }.also { root.addView(it) }

        root.addView(switch("Listen on Wi-Fi network too (not only this phone)", prefs.bindAll) {
            prefs.bindAll = it; restartIfRunning()
        })
        root.addView(switch("Allow Claude to send replies", prefs.allowSend) { prefs.allowSend = it })

        root.addView(header("3. Public URL for Claude"))
        root.addView(body("Claude connects from the internet, so run a tunnel to http://127.0.0.1:${prefs.port} (see the README: Termux + cloudflared or ngrok) and paste its https address here:"))
        root.addView(EditText(this).apply {
            hint = "https://your-tunnel.example.com"
            setText(prefs.publicBase)
            setSingleLine()
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) { prefs.publicBase = s.toString(); refresh() }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        })
        urlText = body("").apply { setTextIsSelectable(true); typeface = Typeface.MONOSPACE }
            .also { root.addView(it) }
        root.addView(button("Copy connector URL") {
            copy(connectorUrl())
            Toast.makeText(this, "Copied. Keep it secret: it works like a password.", Toast.LENGTH_LONG).show()
        })
        root.addView(body("In Claude: Settings → Connectors → Add custom connector, paste this URL, leave OAuth empty."))

        root.addView(header("Past messages"))
        root.addView(body("WhatsApp only shows new messages in notifications. To give Claude older history: in WhatsApp open a chat → ⋮ → More → Export chat → Without media → pick 'Import into WA MCP Bridge'. Or pick a saved export file:"))
        root.addView(button("Import exported chat file") {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
                putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("text/plain", "application/zip"))
            }, REQ_IMPORT)
        })

        root.addView(header("Full history from your WhatsApp backup"))
        root.addView(body(
            "Imports every chat at once from WhatsApp's own backup file, decrypted on this phone.\n" +
                "1. WhatsApp → Settings → Chats → Chat backup → End-to-end encrypted backup → Turn on → " +
                "'Use 64-digit encryption key instead'. Write the key down.\n" +
                "2. Tap 'Back up' in WhatsApp and wait for it to finish.\n" +
                "3. Paste the key below and save it, then tap 'Import WhatsApp backup' and pick " +
                "Android/media/com.whatsapp/WhatsApp/Databases/msgstore.db.crypt15.\n" +
                "Repeat steps 2 and 3 whenever you want to refresh."
        ))
        keyStatus = body("").also { root.addView(it) }
        val keyInput = EditText(this).apply {
            hint = "64-digit key"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        root.addView(keyInput)
        root.addView(button("Save key") {
            try {
                BackupDecryptor.parseKey(keyInput.text.toString())
                KeyVault.save(this, keyInput.text.toString())
                keyInput.setText("")
                Toast.makeText(this, "Key saved, encrypted, on this phone only.", Toast.LENGTH_SHORT).show()
            } catch (e: BackupDecryptor.BackupException) {
                Toast.makeText(this, e.message, Toast.LENGTH_LONG).show()
            }
            refresh()
        })
        root.addView(button("Import WhatsApp backup") {
            if (!KeyVault.has(this)) {
                Toast.makeText(this, "Save your 64-digit key first.", Toast.LENGTH_LONG).show()
                return@button
            }
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
                putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI, android.provider.DocumentsContract.buildDocumentUri(
                    "com.android.externalstorage.documents", "primary:Android/media/com.whatsapp/WhatsApp/Databases"))
            }, REQ_BACKUP)
        })
        root.addView(button("Forget saved key") {
            confirm("Remove the saved 64-digit key from this phone?") { KeyVault.clear(this); refresh() }
        })

        root.addView(header("Maintenance"))
        root.addView(button("New secret URL (disconnects Claude)") {
            confirm("Make a new secret URL? You'll have to update the connector in Claude.") {
                prefs.regenerateToken(); restartIfRunning(); refresh()
            }
        })
        root.addView(button("Delete stored messages") {
            confirm("Delete every stored message from this app?") {
                MessageStore.get(this).clear(); refresh()
            }
        })
        return ScrollView(this).apply { addView(root) }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (requestCode == REQ_BACKUP && resultCode == RESULT_OK && uri != null) {
            startActivity(Intent(this, BackupImportActivity::class.java).setAction(Intent.ACTION_VIEW).setData(uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        }
        if (requestCode == REQ_IMPORT && resultCode == RESULT_OK && uri != null) {
            startActivity(Intent(this, ImportActivity::class.java).setAction(Intent.ACTION_VIEW).setData(uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        }
    }

    private companion object { const val REQ_IMPORT = 7; const val REQ_BACKUP = 8 }

    private fun connectorUrl(): String {
        val base = prefs.publicBase.ifBlank { "http://127.0.0.1:${prefs.port}" }
        return "$base/mcp/${prefs.token}"
    }

    private fun refresh() {
        val access = isListenerEnabled()
        val pm = getSystemService(PowerManager::class.java)
        val battery = pm.isIgnoringBatteryOptimizations(packageName)
        val sb = StringBuilder()
        sb.append(if (access) "✅ Notification access on" else "❌ Notification access off").append('\n')
        sb.append(if (WaNotificationListener.connected) "✅ Listening to WhatsApp" else "⏳ Listener not connected").append('\n')
        sb.append(if (McpService.running) "✅ Server running on port ${prefs.port}" else "⏹ Server stopped").append('\n')
        McpService.lastError?.let { sb.append("⚠️ ").append(it).append('\n') }
        sb.append(if (battery) "✅ Background running allowed" else "⚠️ Battery optimisation may stop the server").append('\n')
        sb.append("Stored messages: ${MessageStore.get(this).count()}\n")
        sb.append("Repliable chats now: ${ReplyRegistry.all().count { it.reply != null }}")
        statusText.text = sb.toString()
        accessButton.visibility = if (access) View.GONE else View.VISIBLE
        batteryButton.visibility = if (battery) View.GONE else View.VISIBLE
        keyStatus.text = if (KeyVault.has(this)) "🔑 Backup key saved" else "No backup key saved yet"
        serverButton.text = if (McpService.running) "Stop server" else "Start server"

        val lan = if (prefs.bindAll) lanIp()?.let { "\nOn Wi-Fi: http://$it:${prefs.port}/mcp/${prefs.token}" } ?: "" else ""
        urlText.text = connectorUrl() + lan +
            if (prefs.publicBase.isBlank()) "\n(paste your tunnel address above to get the public URL)" else ""
    }

    private fun isListenerEnabled(): Boolean {
        val flat = Settings.Secure.getString(contentResolver, "enabled_notification_listeners") ?: return false
        val me = ComponentName(this, WaNotificationListener::class.java)
        return flat.split(':').any { ComponentName.unflattenFromString(it) == me }
    }

    private fun askBatteryExemption() {
        try {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    private fun restartIfRunning() {
        if (McpService.running) {
            McpService.stop(this)
            handler.postDelayed({ McpService.start(this) }, 500)
        }
    }

    private fun lanIp(): String? = try {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .firstOrNull { it is Inet4Address && it.isSiteLocalAddress }?.hostAddress
    } catch (_: Exception) { null }

    private fun copy(s: String) {
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("MCP URL", s))
    }

    private fun confirm(msg: String, ok: () -> Unit) {
        AlertDialog.Builder(this).setMessage(msg)
            .setPositiveButton("Yes") { _, _ -> ok() }
            .setNegativeButton("Cancel", null).show()
    }

    private fun header(t: String) = TextView(this).apply {
        text = t; textSize = 18f; setTypeface(typeface, Typeface.BOLD); setPadding(0, dp(18), 0, dp(6))
    }
    private fun body(t: String) = TextView(this).apply { text = t; textSize = 14f; setPadding(0, dp(4), 0, dp(4)) }
    private fun button(t: String, onClick: () -> Unit) = Button(this).apply { text = t; setOnClickListener { onClick() } }
    private fun switch(t: String, checked: Boolean, onChange: (Boolean) -> Unit) = Switch(this).apply {
        text = t; isChecked = checked; setPadding(0, dp(8), 0, dp(8))
        setOnCheckedChangeListener { _, v -> onChange(v) }
    }
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
