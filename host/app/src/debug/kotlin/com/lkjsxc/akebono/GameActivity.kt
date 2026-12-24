package com.lkjsxc.akebono

import android.app.Activity
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import java.util.Random
import kotlin.math.PI
import kotlin.math.sin

/**
 * Debug builds only, for tools/game.mjs: a detailed world that scrolls like a game's, the same for the same time. The time of each frame stands
 * on top as 32 black or white cells, and the bar below them changes colour when touched. --el at TIME draws that moment and stands still.
 */
class GameActivity : Activity() {
    private lateinit var view: View
    private var still = -1L

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        still = intent.getLongExtra("at", -1)
        view.invalidate()
    }

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        still = intent.getLongExtra("at", -1)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        window.attributes = window.attributes.apply { layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val far = world(1, 1024, 1100, 0xFF31506E.toInt(), 5000)
        val near = world(2, 1024, 420, 0xFF3F6B3A.toInt(), 9000)
        view = object : View(this) {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            var white = false
            override fun onTouchEvent(event: MotionEvent): Boolean {
                if (event.actionMasked == MotionEvent.ACTION_DOWN) { white = !white; invalidate() }
                return true
            }
            fun strip(canvas: Canvas, tile: Bitmap, shift: Float, top: Float) {
                var x = -(shift % tile.width)
                while (x < width) { canvas.drawBitmap(tile, x, top, null); x += tile.width }
            }
            override fun onDraw(canvas: Canvas) {
                val unit = width / 1280f
                val now = if (still >= 0) still else System.currentTimeMillis()
                val t = now % 1_000_000
                strip(canvas, far, t * .25f, 0f)
                strip(canvas, near, t * .7f, height - near.height.toFloat())
                for (i in 0 until 14) {
                    val x = ((t * (.2f + i * .05f) + i * 331) % (width + 200)) - 100
                    val y = height * (.45f + .3f * sin(2 * PI * (t / 1400.0 + i / 14.0)).toFloat())
                    paint.color = Color.HSVToColor(floatArrayOf(i * 25f, .8f, .95f))
                    canvas.drawCircle(x, y, 26 * unit, paint)
                    paint.color = Color.WHITE
                    paint.textSize = 15 * unit
                    canvas.drawText("Lv ${i * 7 + 3}  HP ${(t / 50 + i * 97) % 1000}", x - 30 * unit, y - 32 * unit, paint)
                }
                paint.color = Color.BLACK
                canvas.drawRect(0f, 0f, 512 * unit, 100 * unit, paint)
                for (bit in 0 until 32) {
                    paint.color = if (now ushr (31 - bit) and 1L == 1L) Color.WHITE else Color.BLACK
                    canvas.drawRect(bit * 16 * unit, 0f, (bit + 1) * 16 * unit, 40 * unit, paint)
                }
                paint.color = if (white && still < 0) Color.WHITE else Color.BLACK
                canvas.drawRect(0f, 48 * unit, 512 * unit, 96 * unit, paint)
                if (still < 0) invalidate()
            }
        }
        setContentView(view)
        window.insetsController?.hide(WindowInsets.Type.systemBars())
    }

    /** Edges, texture and small text in every size, as a tile. */
    private fun world(seed: Long, width: Int, height: Int, ground: Int, pieces: Int): Bitmap {
        val random = Random(seed)
        val tile = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(tile)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        canvas.drawColor(ground)
        repeat(pieces) {
            val x = random.nextFloat() * width
            val y = random.nextFloat() * height
            val size = 2 + random.nextFloat() * random.nextFloat() * 40
            fun near(value: Int) = (value + random.nextInt(90) - 45).coerceIn(0, 255)
            paint.color = Color.rgb(near(Color.red(ground)), near(Color.green(ground)), near(Color.blue(ground)))
            when (it % 4) {
                0 -> canvas.drawRect(x, y, x + size, y + size * .6f, paint)
                1 -> canvas.drawCircle(x, y, size * .4f, paint)
                2 -> canvas.drawLine(x, y, x + size * 2, y - size, paint.apply { strokeWidth = 1.5f })
                else -> canvas.drawText(Integer.toHexString(it), x, y, paint.apply { textSize = 9 + size * .4f })
            }
        }
        return tile
    }
}
