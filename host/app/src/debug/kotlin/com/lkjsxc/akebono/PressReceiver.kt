package com.lkjsxc.akebono

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.TextView

/**
 * Debug builds only, and only for adb: presses or finds akebono's own button with the given label, hands out a pairing link,
 * or removes all viewers.
 * uiautomator would suspend the accessibility service and so change the very screen it reads.
 */
class PressReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.hasExtra("link")) {
            resultData = "${BuildConfig.SERVER}/#${Identity.id}.${Pairing.open(System.currentTimeMillis())}"
            return
        }
        if (intent.hasExtra("revoke")) {
            for (viewer in Viewers(context).all()) HostService.send(context, HostService.REVOKE) { putExtra("key", viewer.key) }
            resultData = "removed"
            return
        }
        val label = intent.getStringExtra("label")
        val found = WindowInspector.getGlobalWindowViews().flatMap(::below).filterIsInstance<TextView>()
            .firstOrNull { it.isShown && it.hasOnClickListeners() && it.text.toString() == label }
        if (intent.hasExtra("where")) {
            val at = IntArray(2).also { found?.getLocationOnScreen(it) }
            val screen = context.resources.displayMetrics.let { android.graphics.Point(it.widthPixels, it.heightPixels) }
            @Suppress("DEPRECATION")
            context.getSystemService(android.hardware.display.DisplayManager::class.java).getDisplay(0).getRealSize(screen)
            if (found != null) resultData = "${(at[0] + found.width / 2f) / screen.x} ${(at[1] + found.height / 2f) / screen.y}"
            return
        }
        resultData = if (found?.performClick() == true) "pressed" else "absent"
    }

    private fun below(view: View): List<View> =
        listOf(view) + if (view is ViewGroup) (0 until view.childCount).flatMap { below(view.getChildAt(it)) } else emptyList()
}
