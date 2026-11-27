package com.metaglasses.hub.applets.maps

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.metaglasses.hub.MetaGlassesHubApp

class HubMapsNotificationListenerService : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        val coordinator = (application as? MetaGlassesHubApp)?.coordinator
        coordinator?.mapsApplet?.setNotificationListenerConnected(true)

        runCatching {
            activeNotifications?.forEach { sbn ->
                if (sbn.packageName == MapsDirectionParser.GOOGLE_MAPS_PACKAGE) {
                    handleNotification(sbn)
                }
            }
        }
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        (application as? MetaGlassesHubApp)?.coordinator?.mapsApplet?.setNotificationListenerConnected(false)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        sbn ?: return
        if (sbn.packageName != MapsDirectionParser.GOOGLE_MAPS_PACKAGE) return
        handleNotification(sbn)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        sbn ?: return
        if (sbn.packageName != MapsDirectionParser.GOOGLE_MAPS_PACKAGE) return
        if (sbn.isOngoing || sbn.notification.category == Notification.CATEGORY_NAVIGATION) {
            (application as? MetaGlassesHubApp)?.coordinator?.mapsApplet?.onNavigationEnded()
        }
    }

    private fun handleNotification(sbn: StatusBarNotification) {
        val extras = sbn.notification.extras ?: return
        val payload = MapsDirectionParser.RawNotificationPayload(
            packageName = sbn.packageName,
            title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
            text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
            subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString(),
            bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString(),
            infoText = extras.getCharSequence(Notification.EXTRA_INFO_TEXT)?.toString(),
            isOngoing = sbn.isOngoing || (sbn.notification.flags and Notification.FLAG_ONGOING_EVENT) != 0,
            category = sbn.notification.category
        )
        val cue = MapsDirectionParser.parse(payload) ?: return
        (application as? MetaGlassesHubApp)?.coordinator?.mapsApplet?.onDirectionCueReceived(cue)
    }

    companion object {
        fun isPermissionGranted(context: Context): Boolean {
            val enabled = Settings.Secure.getString(
                context.contentResolver,
                "enabled_notification_listeners"
            ) ?: return false
            val component = ComponentName(context, HubMapsNotificationListenerService::class.java)
            return enabled.contains(component.flattenToString()) ||
                enabled.contains(component.flattenToShortString())
        }
    }
}
