package com.lkjsxc.akebono

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.TextView

/**
 * Debug builds only, and only for adb: presses akebono's own button with the given label, or hands out a pairing link.
 * uiautomator would suspend the accessibility service and so change the very screen it reads.
 */
class PressReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.hasExtra("link")) {
            resultData = "${BuildConfig.SERVER}/#${Identity.id}.${Pairing.open(System.currentTimeMillis())}"
            return
        }
        val label = intent.getStringExtra("label")
        val found = WindowInspector.getGlobalWindowViews().flatMap(::below).filterIsInstance<TextView>()
            .firstOrNull { it.isShown && it.hasOnClickListeners() && it.text.toString() == label }
        resultData = if (found?.performClick() == true) "pressed" else "absent"
    }

    private fun below(view: View): List<View> =
        listOf(view) + if (view is ViewGroup) (0 until view.childCount).flatMap { below(view.getChildAt(it)) } else emptyList()
}
