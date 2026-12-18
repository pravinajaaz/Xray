package com.xray.wamcp

import android.content.Context
import android.content.SharedPreferences
import java.security.SecureRandom

/** Small wrapper around SharedPreferences for the app's settings. */
class Prefs(context: Context) {
    private val sp: SharedPreferences =
        context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** Secret path segment: the server answers only on /mcp/<token>. */
    val token: String
        get() = sp.getString(KEY_TOKEN, null) ?: regenerateToken()

    fun regenerateToken(): String {
        val bytes = ByteArray(24)
        SecureRandom().nextBytes(bytes)
        val t = bytes.joinToString("") { "%02x".format(it) }
        sp.edit().putString(KEY_TOKEN, t).apply()
        return t
    }

    var port: Int
        get() = sp.getInt(KEY_PORT, 8765)
        set(v) = sp.edit().putInt(KEY_PORT, v).apply()

    /** false = listen on 127.0.0.1 only (use with a tunnel app); true = all interfaces (LAN). */
    var bindAll: Boolean
        get() = sp.getBoolean(KEY_BIND_ALL, false)
        set(v) = sp.edit().putBoolean(KEY_BIND_ALL, v).apply()

    /** Whether Claude may send replies. Off by default. */
    var allowSend: Boolean
        get() = sp.getBoolean(KEY_ALLOW_SEND, false)
        set(v) = sp.edit().putBoolean(KEY_ALLOW_SEND, v).apply()

    /** Whether the server should be running (restored after reboot). */
    var serverEnabled: Boolean
        get() = sp.getBoolean(KEY_SERVER_ENABLED, false)
        set(v) = sp.edit().putBoolean(KEY_SERVER_ENABLED, v).apply()

    /** Days of messages to keep; older ones are pruned. */
    var retentionDays: Int
        get() = sp.getInt(KEY_RETENTION, 30)
        set(v) = sp.edit().putInt(KEY_RETENTION, v).apply()

    /** Public HTTPS base URL of the tunnel, e.g. https://name.trycloudflare.com (display only). */
    var publicBase: String
        get() = sp.getString(KEY_PUBLIC_BASE, "") ?: ""
        set(v) = sp.edit().putString(KEY_PUBLIC_BASE, v.trim().trimEnd('/')).apply()

    companion object {
        private const val KEY_PUBLIC_BASE = "public_base"
        private const val KEY_TOKEN = "token"
        private const val KEY_PORT = "port"
        private const val KEY_BIND_ALL = "bind_all"
        private const val KEY_ALLOW_SEND = "allow_send"
        private const val KEY_SERVER_ENABLED = "server_enabled"
        private const val KEY_RETENTION = "retention_days"
    }
}
