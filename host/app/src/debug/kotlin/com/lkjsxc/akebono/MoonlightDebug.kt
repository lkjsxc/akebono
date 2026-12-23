package com.lkjsxc.akebono

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Debug builds only, shell only: sets its first port (--ei port 48989), switches Moonlight (--ez on true) and types its PIN (--es pin 1234). */
class MoonlightDebug : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.hasExtra("port")) context.getSharedPreferences("host", Context.MODE_PRIVATE).edit().putInt("moonlightPort", intent.getIntExtra("port", 47989)).commit()
        if (intent.hasExtra("on")) HostService.send(context, HostService.MOONLIGHT) { putExtra("on", intent.getBooleanExtra("on", false)) }
        intent.getStringExtra("pin")?.let { HostService.send(context, HostService.PIN) { putExtra("pin", it) } }
    }
}
