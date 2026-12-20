package dev.lnk.cartrace.service

import android.service.notification.NotificationListenerService

/**
 * Notification listener used only to come back after a firmware force-stop: the system rebinds
 * enabled listeners, which restarts the process. It never reads notifications.
 */
class WakeListener : NotificationListenerService()
