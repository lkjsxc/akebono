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
 * sets the relay, or removes all viewers.
 * uiautomator would suspend the accessibility service and so change the very screen it reads.
 */
class PressReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.hasExtra("link")) {
            resultData = Pairing.link(System.currentTimeMillis())
            return
        }
        if (intent.hasExtra("revoke")) {
            for (viewer in Viewers(context).all()) HostService.send(context, HostService.REVOKE) { putExtra("key", viewer.key) }
            resultData = "removed"
            return
        }
        intent.getStringExtra("relay")?.let {
            OwnRelay(context).set(it, intent.getStringExtra("secret") ?: "")
            resultData = "set"
            return
        }
        val label = intent.getStringExtra("label")
        val found = WindowInspector.getGlobalWindowViews().asReversed().flatMap(::below).filterIsInstance<TextView>()
            .firstOrNull { it.isShown && it.hasOnClickListeners() && it.text.toString() == label }
        if (intent.hasExtra("sink")) {
            trySink(context, goAsync())
            return
        }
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

    /** Reads the shared screen through a sink of another shape for two seconds: how many frames, and the last one as a file. */
    private fun trySink(context: Context, pending: PendingResult) {
        val screen = HostService.current?.screen ?: return pending.finish()
        val reader = android.media.ImageReader.newInstance(1280, 720, android.graphics.PixelFormat.RGBA_8888, 3)
        val sink = com.lkjsxc.akebono.media.SurfaceSink(HostService.current!!.egl.eglBaseContext, reader.surface, 1280, 720)
        val main = android.os.Handler(context.mainLooper)
        var frames = 0
        var last: android.graphics.Bitmap? = null
        reader.setOnImageAvailableListener({
            val image = it.acquireLatestImage() ?: return@setOnImageAvailableListener
            frames++
            val plane = image.planes[0]
            last = android.graphics.Bitmap.createBitmap(plane.rowStride / 4, 720, android.graphics.Bitmap.Config.ARGB_8888)
                .apply { copyPixelsFromBuffer(plane.buffer) }
            image.close()
        }, main)
        screen.add(sink)
        main.postDelayed({
            screen.remove(sink)
            sink.close()
            reader.close()
            context.openFileOutput("sink.png", Context.MODE_PRIVATE).use { last?.compress(android.graphics.Bitmap.CompressFormat.PNG, 90, it) }
            pending.resultData = "$frames frames"
            pending.finish()
        }, 2000)
    }

    private fun below(view: View): List<View> =
        listOf(view) + if (view is ViewGroup) (0 until view.childCount).flatMap { below(view.getChildAt(it)) } else emptyList()
}
