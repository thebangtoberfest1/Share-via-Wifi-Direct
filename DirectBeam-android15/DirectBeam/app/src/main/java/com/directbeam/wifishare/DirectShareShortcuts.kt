package com.directbeam.wifishare

import android.content.Context
import android.content.Intent
import androidx.core.app.Person
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat

/**
 * Publishes recently connected Wi-Fi Direct devices as dynamic Direct Share
 * shortcuts so they appear directly at the top of the Android 15 Share Sheet.
 */
object DirectShareShortcuts {

    private const val SHARE_CATEGORY = "com.directbeam.wifishare.category.WIFI_DIRECT_SHARE_TARGET"

    fun publishPeerShortcut(context: Context, deviceName: String, deviceAddress: String) {
        val peerPerson = Person.Builder()
            .setName(deviceName)
            .setKey(deviceAddress)
            .build()

        val shortcut = ShortcutInfoCompat.Builder(context, deviceAddress)
            .setShortLabel(deviceName)
            .setLongLabel("Send via Wi-Fi Direct to $deviceName")
            .setIcon(IconCompat.createWithResource(context, R.drawable.ic_wifi_direct))
            .setPerson(peerPerson)
            .setLongLived(true)
            .setCategories(setOf(SHARE_CATEGORY))
            .setIntent(
                Intent(context, ShareDirectActivity::class.java).apply {
                    action = Intent.ACTION_SEND
                    putExtra(Intent.EXTRA_SHORTCUT_ID, deviceAddress)
                }
            )
            .build()

        ShortcutManagerCompat.pushDynamicShortcut(context, shortcut)
    }
}
