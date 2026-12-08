package com.winlator.cmod.steam

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.winlator.cmod.R
import com.winlator.cmod.steam.ui.SteamFriendsActivity
import com.winlator.cmod.ui.uiStr

/** Conversation notifications always target our own Activity; chat content never becomes an intent. */
internal object SteamSocialNotifications {
    private const val CHANNEL = "steam-chat"
    private const val ID = 311
    private fun tag(id: Long) = "steam-friend-$id"

    fun cancel(context: Context, id: Long) = context.getSystemService(NotificationManager::class.java).cancel(tag(id), ID)

    fun incoming(context: Context, id: Long, name: String, text: String, unread: Int) {
        if (!SteamSocial.enabled(context)) return
        runCatching {
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(CHANNEL, uiStr(R.string.steam_social_chat_channel), NotificationManager.IMPORTANCE_DEFAULT))
            val open = Intent(context, SteamFriendsActivity::class.java)
                .setData(Uri.parse("cmod-steam-chat://conversation/$id"))
                .putExtra(SteamFriendsActivity.EXTRA_FRIEND_ID, id)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            val pending = PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val preview = if (SteamChatContent.imageUrl(text) != null) uiStr(R.string.steam_social_image) else SteamChatContent.plainText(text).take(200)
            manager.notify(tag(id), ID, Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.logo).setContentTitle(name).setContentText(preview)
                .setStyle(Notification.BigTextStyle().bigText(preview)).setNumber(unread)
                .setContentIntent(pending).setAutoCancel(true).setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_MESSAGE).setVisibility(Notification.VISIBILITY_PRIVATE).build())
        }
    }
}
