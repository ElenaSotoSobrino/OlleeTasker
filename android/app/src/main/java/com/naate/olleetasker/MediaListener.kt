package com.naate.olleetasker

import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.service.notification.NotificationListenerService

/**
 * Empty notification listener. Android only lets apps read and control other apps' media sessions
 * (title, artist, play/pause) if they have notification access, and that access is granted to a
 * NotificationListenerService. This class exists only to receive that permission.
 */
class MediaListener : NotificationListenerService() {
    companion object {
        fun component(context: Context) = ComponentName(context, MediaListener::class.java)

        /** True if the user granted notification access to this app. */
        fun granted(context: Context): Boolean {
            val enabled = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners") ?: return false
            return enabled.split(':').any { ComponentName.unflattenFromString(it)?.packageName == context.packageName }
        }
    }
}
