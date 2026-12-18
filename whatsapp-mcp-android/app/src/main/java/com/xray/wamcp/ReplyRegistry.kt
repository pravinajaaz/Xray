package com.xray.wamcp

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Bundle
import java.util.concurrent.ConcurrentHashMap

/**
 * Keeps the "Reply" and "Mark as read" actions from the latest WhatsApp
 * notification of each chat. Android offers no other way to send a WhatsApp
 * message in the background, so a chat can be replied to only while it has
 * (or recently had) a notification. These actions live in memory only:
 * PendingIntents cannot be saved to disk.
 */
object ReplyRegistry {
    data class Target(
        val chatKey: String,
        val chatName: String,
        val isGroup: Boolean,
        val app: String,
        val reply: Notification.Action?,
        val markRead: Notification.Action?,
        val postedAt: Long,
        @Volatile var notificationActive: Boolean = true,
    )

    private val targets = ConcurrentHashMap<String, Target>()

    fun put(t: Target) { targets[t.chatKey] = t }
    fun get(chatKey: String): Target? = targets[chatKey]
    fun all(): List<Target> = targets.values.sortedByDescending { it.postedAt }
    fun markInactive(chatKey: String) { targets[chatKey]?.notificationActive = false }

    /** Fills the reply action's RemoteInput with [text] and fires it. */
    fun sendReply(context: Context, target: Target, text: String) {
        val action = target.reply ?: throw IllegalStateException("No reply action for this chat")
        val inputs = action.remoteInputs ?: throw IllegalStateException("Reply action has no text input")
        val results = Bundle()
        for (ri in inputs) results.putCharSequence(ri.resultKey, text)
        val fillIn = Intent()
        RemoteInput.addResultsToIntent(inputs, fillIn, results)
        try {
            action.actionIntent.send(context, 0, fillIn)
        } catch (e: PendingIntent.CanceledException) {
            throw IllegalStateException(
                "WhatsApp no longer accepts replies from that notification. " +
                    "A new message in this chat will make it repliable again."
            )
        }
    }

    fun markRead(context: Context, target: Target) {
        val action = target.markRead ?: throw IllegalStateException("No mark-as-read action for this chat")
        try {
            action.actionIntent.send(context, 0, Intent())
        } catch (e: PendingIntent.CanceledException) {
            throw IllegalStateException("The mark-as-read action has expired")
        }
    }
}
