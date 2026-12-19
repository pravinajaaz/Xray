package com.xray.wamcp

import android.app.Notification
import android.os.Build
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.core.app.NotificationCompat

/**
 * Receives every notification the system posts, keeps the ones from WhatsApp,
 * stores their messages and remembers each chat's reply action.
 */
class WaNotificationListener : NotificationListenerService() {

    override fun onListenerConnected() {
        connected = true
        // Pick up whatever WhatsApp notifications are already showing.
        try {
            activeNotifications?.forEach { handle(it) }
        } catch (e: Exception) {
            Log.w(TAG, "Backfill failed", e)
        }
    }

    override fun onListenerDisconnected() {
        connected = false
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        try {
            handle(sbn)
        } catch (e: Exception) {
            Log.w(TAG, "Could not parse notification", e)
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        if (sbn.packageName !in PACKAGES) return
        val raw = chatKeyFor(sbn, null) ?: return
        val title = sbn.notification?.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()
        val key = if (raw.contains('@') || title == null) raw else jidCache[cleanTitle(title)]?.ifEmpty { null } ?: raw
        ReplyRegistry.markInactive(key)
    }

    private fun handle(sbn: StatusBarNotification) {
        if (sbn.packageName !in PACKAGES) return
        val n = sbn.notification ?: return
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        if (n.flags and Notification.FLAG_ONGOING_EVENT != 0) return
        if (n.category == Notification.CATEGORY_CALL) return

        val app = if (sbn.packageName == "com.whatsapp.w4b") "WhatsApp Business" else "WhatsApp"
        val store = MessageStore.get(this)
        val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n)

        val chatName: String
        val isGroup: Boolean

        if (style != null && style.messages.isNotEmpty()) {
            isGroup = style.isGroupConversation
            val title = n.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
            val firstIncoming = style.messages.firstOrNull { it.person != null && !isSelf(style, it) }
            chatName = cleanTitle(
                style.conversationTitle?.toString()
                    ?: title
                    ?: firstIncoming?.person?.name?.toString()
                    ?: return
            )
            if (chatName in APP_TITLES) return
            val key = canonicalKey(store, chatKeyFor(sbn, chatName) ?: return, chatName)
            mergeOnce(store, key, chatName)

            for (m in style.messages) {
                val outgoing = isSelf(style, m)
                val sender = if (outgoing) "me" else (m.person?.name?.toString() ?: chatName)
                val text = m.text?.toString()?.takeIf { it.isNotBlank() }
                    ?: m.dataMimeType?.let { "[media: $it]" }
                    ?: continue
                val ts = if (m.timestamp > 0) m.timestamp else sbn.postTime
                store.insert(key, chatName, isGroup, sender, text, ts, outgoing, app)
            }
            registerActions(n, key, chatName, isGroup, app, sbn.postTime)
        } else {
            // Older notification layout: title is the chat ("Group: Sender" for groups).
            val title = n.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: return
            val text = (n.extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
                ?: n.extras.getCharSequence(Notification.EXTRA_TEXT))?.toString() ?: return
            if (title in APP_TITLES || text.isBlank()) return
            var sender = title
            var name = title
            val colon = title.indexOf(": ")
            isGroup = colon > 0
            if (isGroup) { name = title.substring(0, colon); sender = title.substring(colon + 2) }
            chatName = cleanTitle(name)
            val key = canonicalKey(store, chatKeyFor(sbn, chatName) ?: return, chatName)
            mergeOnce(store, key, chatName)
            store.insert(key, chatName, isGroup, sender, text, sbn.postTime, false, app)
            registerActions(n, key, chatName, isGroup, app, sbn.postTime)
        }
    }

    /** If WhatsApp's notification id isn't a WhatsApp id, use the id a backup import knows for this chat. */
    private fun canonicalKey(store: MessageStore, key: String, name: String): String {
        if (key.contains('@')) return key
        return jidCache.getOrPut(name) { store.jidForName(name) ?: "" }.ifEmpty { key }
    }

    /** Joins imported history (filed by name) to the chat's real id, once per chat. */
    private fun mergeOnce(store: MessageStore, key: String, name: String) {
        if (merged.add("$key|$name")) store.mergeNameKey(key, name)
    }

    private fun isSelf(style: NotificationCompat.MessagingStyle, m: NotificationCompat.MessagingStyle.Message): Boolean {
        val p = m.person ?: return true
        val user = style.user
        if (user.key != null && p.key != null) return user.key == p.key
        return user.name != null && p.name?.toString() == user.name.toString()
    }

    private fun registerActions(n: Notification, key: String, name: String, group: Boolean, app: String, postedAt: Long) {
        val actions = buildList {
            n.actions?.let { addAll(it) }
            addAll(Notification.WearableExtender(n).actions)
        }
        val reply = actions.firstOrNull { a -> a.remoteInputs?.any { it.allowFreeFormInput } == true }
        val markRead = actions.firstOrNull { a ->
            (Build.VERSION.SDK_INT >= 28 && a.semanticAction == Notification.Action.SEMANTIC_ACTION_MARK_AS_READ) ||
                a.title?.toString()?.contains("read", ignoreCase = true) == true
        }
        if (reply != null || markRead != null) {
            ReplyRegistry.put(ReplyRegistry.Target(key, name, group, app, reply, markRead, postedAt))
        }
    }

    companion object {
        private const val TAG = "WaListener"
        val PACKAGES = setOf("com.whatsapp", "com.whatsapp.w4b")
        private val APP_TITLES = setOf("WhatsApp", "WhatsApp Business")
        private val COUNT_SUFFIX = Regex("""\s*\(\d+ (messages|new messages|mensajes|Nachrichten)\)$""")

        @Volatile var connected = false
        private val merged = java.util.Collections.synchronizedSet(HashSet<String>())
        private val jidCache = java.util.concurrent.ConcurrentHashMap<String, String>()
        fun forgetJidCache() = jidCache.clear()

        fun cleanTitle(t: String) = t.replace(COUNT_SUFFIX, "").trim()

        /**
         * A stable id for the chat. WhatsApp sets the notification's shortcut id
         * (and usually its tag) to the chat's JID, such as 15551234567@s.whatsapp.net.
         */
        fun chatKeyFor(sbn: StatusBarNotification, chatName: String?): String? {
            sbn.notification?.shortcutId?.takeIf { it.isNotBlank() }?.let { return it }
            sbn.tag?.takeIf { it.contains('@') }?.let { return it }
            return chatName?.let { "name:$it" }
        }
    }
}
