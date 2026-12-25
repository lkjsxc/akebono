package com.lkjsxc.akebono

import android.Manifest
import android.app.Activity
import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputFilter
import android.text.InputType
import android.text.format.DateUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.lkjsxc.akebono.media.Quality
import com.lkjsxc.akebono.stream.MoonlightLink
import com.lkjsxc.akebono.stream.PrivateStore
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

private const val PAPER = 0xFFF4EFE6.toInt()
private const val INK = 0xFF1F2A44.toInt()
private const val SOFT = 0xFF667089.toInt()
private const val LINE = 0xFFDCD4C6.toInt()
private const val SUN = 0xFFD8432B.toInt()
/** The sun, dark enough to be read as text. */
private const val LINK = 0xFFB03018.toInt()

class MainActivity : Activity() {
    companion object {
        /** While true, no viewer can touch or type: these screens decide who may connect. */
        val shown get() = count > 0
        // Two of these can overlap for a moment when one replaces the other.
        @Volatile private var count = 0
        var onShown: (() -> Unit)? = null
    }

    private lateinit var sky: SkyView
    private lateinit var head: TextView
    private lateinit var sub: TextView
    private lateinit var body: LinearLayout
    private var pairing: Dialog? = null
    private var asking: Dialog? = null
    private var confirming: Dialog? = null
    private var typingPin: Dialog? = null
    private var relaying: Dialog? = null
    private var choosing: Dialog? = null

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        sky = SkyView(this)
        head = text("", 34f, INK, Typeface.create("sans-serif-medium", Typeface.NORMAL))
        sub = text("", 16f, SOFT)
        body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), 0, dp(24), dp(32))
            addView(head)
            addView(sub, space(top = 4))
            addView(body)
        }
        val all = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(sky, LinearLayout.LayoutParams(MATCH_PARENT, dp(236)))
            addView(page)
        }
        setContentView(ScrollView(this).apply {
            setBackgroundColor(PAPER)
            isFillViewport = true
            addView(all)
            setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars())
                view.setPadding(bars.left, 0, bars.right, bars.bottom)
                insets
            }
        })
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
    }

    // Not onStart and onStop: Android may call onStop seconds after these screens have gone.
    override fun onResume() { super.onResume(); count++; ControlService.instance?.release(); onShown?.invoke(); HostService.onState = { runOnUiThread(::draw) }; draw() }
    override fun onPause() {
        super.onPause()
        // Before viewers may touch again: these windows can still be on their way out. The question returns with the screen.
        pairing?.dismiss()
        confirming?.dismiss()
        relaying?.dismiss()
        choosing?.dismiss()
        asking?.dismiss(); asking = null
        typingPin?.dismiss(); typingPin = null
        count--
        onShown?.invoke()
        HostService.onState = null
    }
    override fun onRequestPermissionsResult(code: Int, names: Array<out String>, results: IntArray) = draw()

    private fun draw() {
        val s = HostService.state
        val (title, detail) = when {
            !s.running -> R.string.head_off to getString(R.string.sub_off)
            s.connected.isNotEmpty() -> R.string.head_connected to s.connected.joinToString()
            !s.reachable -> R.string.head_connecting to getString(R.string.sub_connecting)
            s.sharing -> R.string.head_ready to getString(R.string.sub_ready)
            else -> R.string.head_reachable to getString(R.string.sub_reachable)
        }
        head.setText(title)
        sub.text = detail
        sky.rise(when {
            !s.running -> -0.35f
            s.connected.isNotEmpty() -> 1.25f
            !s.reachable -> 0f
            s.sharing -> 0.72f
            else -> 0.35f
        })
        body.removeAllViews()
        if (s.running && s.connected.isNotEmpty()) body.addView(turnOff(), space(top = 20))
        if (!s.running) {
            body.addView(button(R.string.turn_on, true) { HostService.start(this) }, space(top = 28))
            return
        }
        if (!s.sharing) {
            body.addView(button(R.string.share, true) { startActivity(Intent(this, ShareActivity::class.java)) }, space(top = 28))
            body.addView(text(getString(R.string.share_note), 14f, SOFT), space(top = 10))
        }
        if (ControlService.instance == null) {
            body.addView(need(R.string.control_off, R.string.control_text, R.string.control_open) {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            })
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            body.addView(need(R.string.sound_off, R.string.sound_text, R.string.sound_allow) {
                requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 2)
            })
        }
        body.addView(text(getString(R.string.viewers), 20f, INK, Typeface.create("sans-serif-medium", Typeface.NORMAL)), space(top = 36))
        val viewers = Viewers(this).all().sortedByDescending { it.lastSeen }
        if (viewers.isEmpty()) body.addView(text(getString(R.string.no_viewers), 16f, SOFT), space(top = 6))
        val names = viewers.groupingBy { it.name }.eachCount()
        for (viewer in viewers) body.addView(row(viewer, names[viewer.name]!! > 1, viewer.key in s.connectedKeys))
        body.addView(button(R.string.pair, s.sharing) { showPairing() }, space(top = 20))
        drawPicture()
        drawRelay()
        drawMoonlight(s.moonlight)
        if (s.connected.isEmpty()) {
            drawSpeed()
            body.addView(turnOff(), space(top = 36))
        }
        showQuestion(s.asking)
        askPin(s.pinFor.takeIf { s.asking == null })
    }

    private fun turnOff() = button(R.string.turn_off, false) { HostService.send(this, HostService.STOP) }

    private fun drawMoonlight(state: MoonlightLink.State) {
        val on = state != MoonlightLink.State.OFF
        body.addView(text("Moonlight", 20f, INK, Typeface.create("sans-serif-medium", Typeface.NORMAL)), space(top = 36))
        body.addView(text(getString(when (state) {
            MoonlightLink.State.OFF -> R.string.moonlight_off
            MoonlightLink.State.FAILED -> R.string.moonlight_failed
            else -> R.string.moonlight_on
        }), 16f, SOFT), space(top = 6))
        if (on) for (client in PrivateStore(this).clients().sortedByDescending { it.pairedAt }) {
            body.addView(row("Moonlight", getString(R.string.paired, DateUtils.getRelativeTimeSpanString(client.pairedAt))) {
                HostService.send(this, HostService.FORGET) { putExtra("certificate", client.certificate) }
            })
        }
        body.addView(button(if (on) R.string.moonlight_stop else R.string.moonlight_allow, false) {
            HostService.send(this, HostService.MOONLIGHT) { putExtra("on", !on) }
        }, space(top = 14))
    }

    private fun askPin(address: String?) {
        if (address == null || !shown) { typingPin?.dismiss(); typingPin = null; return }
        if (typingPin != null) return
        pairing?.dismiss()
        val field = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            imeOptions = EditorInfo.IME_ACTION_DONE
            filters = arrayOf(InputFilter.LengthFilter(4))
            textSize = 34f
            letterSpacing = .3f
            gravity = Gravity.CENTER
            setTextColor(INK)
            backgroundTintList = ColorStateList.valueOf(INK)
            contentDescription = getString(R.string.pin_title)
        }
        val reply = { pin: String? -> HostService.send(this, HostService.PIN) { putExtra("pin", pin) } }
        val allow = { if (field.text.length == 4) reply(field.text.toString()) else field.requestFocus() }
        field.setOnEditorActionListener { _, _, _ -> allow(); true }
        typingPin = sheet {
            addView(text(getString(R.string.pin_title), 24f, INK, Typeface.create("sans-serif-medium", Typeface.NORMAL)))
            addView(text(getString(R.string.pin_text, address), 16f, SOFT), space(top = 8))
            addView(field, space(top = 16))
            addView(button(R.string.allow, true) { allow() }, space(top = 20))
            addView(button(R.string.refuse, false) { reply(null) }, space(top = 10))
            aboveKeyboard()
        }.apply {
            setCancelable(false)
            typing()
            show()
        }
        field.requestFocus()
    }

    /** The keyboard is up from the start, and Android no longer moves a window out of its way. */
    private fun LinearLayout.aboveKeyboard() = setOnApplyWindowInsetsListener { view, insets ->
        view.setPadding(dp(24), dp(28), dp(24), dp(28) + insets.getInsets(WindowInsets.Type.ime()).bottom)
        insets
    }

    /** [secret] keeps it out of screenshots and brings the keyboard at once. */
    private fun Dialog.typing(secret: Boolean = true) {
        if (secret) window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        @Suppress("DEPRECATION") // Without it the keyboard's height is not reported.
        window?.setSoftInputMode((if (secret) WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE else WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN) or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        window?.setDecorFitsSystemWindows(false)
    }

    /** Which numbers may be typed, how a chosen one reads, and what stands behind the field. */
    private class Exact(val range: IntRange, val named: Int, val unit: Int)

    private class Choice(val value: Int, val name: String, val effect: String)

    private fun drawPicture() {
        val quality = Quality(this)
        val auto = getString(R.string.auto)
        body.addView(text(getString(R.string.picture), 20f, INK, Typeface.create("sans-serif-medium", Typeface.NORMAL)), space(top = 36))
        body.addView(text(getString(R.string.picture_text), 16f, SOFT), space(top = 6))
        fun setting(title: Int, about: Int, now: Int, choices: List<Choice>, exact: Exact? = null, again: Boolean = false, set: (Int) -> Unit) {
            val name = choices.firstOrNull { it.value == now }?.name ?: exact?.let { getString(it.named, now) } ?: choices[0].name
            body.addView(row(getString(title), name, R.string.change) {
                choose(title, about, now, choices, exact) { set(it); HostService.send(this, HostService.TUNE) { putExtra("again", again) }; draw() }
            })
        }
        setting(R.string.bitrate, R.string.bitrate_text, quality.mbps, listOf(Choice(0, auto, getString(R.string.bitrate_auto))) +
            listOf(5 to R.string.bitrate_5, 10 to R.string.bitrate_10, 20 to R.string.bitrate_20, 35 to R.string.bitrate_35, 50 to R.string.bitrate_50)
                .map { (n, effect) -> Choice(n, getString(R.string.mbps, n), getString(effect)) }, Exact(Quality.MBPS, R.string.mbps, R.string.unit_mbps)) { quality.mbps = it }
        val screen = display.mode.let { maxOf(it.physicalWidth, it.physicalHeight) }
        setting(R.string.size, R.string.size_text, quality.side, listOf(Choice(0, auto, getString(R.string.size_auto))) +
            listOf(1920 to R.string.size_1920, 1600 to R.string.size_1600, 1280 to R.string.size_1280).filter { it.first < screen }
                .map { (n, effect) -> Choice(n, getString(R.string.pixels, n), getString(effect)) }, Exact(minOf(Quality.LEAST_SIDE, screen)..screen, R.string.pixels, R.string.unit_pixels)) { quality.side = it }
        val fastest = display.supportedModes.maxOf { it.refreshRate }.roundToInt()
        setting(R.string.rate, R.string.rate_text, quality.fps, listOfNotNull(60 to R.string.rate_60, 30 to R.string.rate_30, (120 to R.string.rate_120).takeIf { fastest > 100 })
            .map { (n, effect) -> Choice(n, getString(R.string.fps, n), getString(effect)) }, Exact(Quality.LEAST_FPS..maxOf(60, fastest), R.string.fps, R.string.unit_fps)) { quality.fps = it }
        setting(R.string.hold, R.string.hold_text, quality.hold, listOf(Quality.USUAL_HOLD to R.string.hold_usual, 0 to R.string.hold_0, 40 to R.string.hold_40)
            .map { (n, effect) -> Choice(n, if (n == 0) getString(R.string.hold_none) else getString(R.string.ms, n), getString(effect)) }, Exact(Quality.HOLD, R.string.ms, R.string.unit_ms), again = true) { quality.hold = it }
        if (HostService.current?.hardware?.contains("H265") == true) setting(R.string.codec, R.string.codec_text, quality.h264Only,
            listOf(Choice(0, auto, getString(R.string.codec_auto)), Choice(1, "H.264", getString(R.string.codec_h264))), again = true) { quality.h264Only = it }
    }

    private fun choose(title: Int, about: Int, now: Int, choices: List<Choice>, exact: Exact?, set: (Int) -> Unit) {
        if (!shown) return
        choosing?.dismiss()
        choosing = sheet {
            addView(text(getString(title), 24f, INK, Typeface.create("sans-serif-medium", Typeface.NORMAL)))
            addView(text(getString(about), 16f, SOFT), space(top = 8))
            val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            for (choice in choices) list.addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(10), dp(16), dp(10))
                isSelected = choice.value == now
                if (isSelected) background = GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setStroke(dp(2), INK) }
                addView(text(choice.name, 17f, INK, Typeface.create(if (isSelected) "sans-serif-medium" else "sans-serif", Typeface.NORMAL)))
                addView(text(choice.effect, 14f, SOFT))
                setOnClickListener { choosing?.dismiss(); set(choice.value) }
                accessibilityDelegate = AsButton
            }, space(top = 4))
            // On a phone held sideways the choices are taller than the screen.
            addView(ScrollView(context).apply { addView(list) }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply { topMargin = dp(12) })
            if (exact != null) addView(exactly(exact, now.takeIf { n -> choices.none { it.value == n } }) { choosing?.dismiss(); set(it) }, space(top = 8))
            aboveKeyboard()
        }.apply { typing(secret = false); show() }
    }

    /** A number of one's own, below the choices. */
    private fun exactly(exact: Exact, now: Int?, set: (Int) -> Unit) = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(16), 0, dp(16), 0)
        val range = getString(R.string.exact_range, exact.range.first, exact.range.last)
        val field = EditText(context).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            imeOptions = EditorInfo.IME_ACTION_DONE
            filters = arrayOf(InputFilter.LengthFilter(4))
            textSize = 17f
            setTextColor(INK)
            setHintTextColor(SOFT)
            backgroundTintList = ColorStateList.valueOf(INK)
            hint = range
            setSelectAllOnFocus(true) // Typing replaces the number that is there.
            contentDescription = "${getString(R.string.exact)}, $range"
            now?.let { setText(it.toString()) }
        }
        val use = { field.text.toString().toIntOrNull().let { if (it != null && it in exact.range) set(it) else { field.error = range; field.requestFocus() } } }
        field.setOnEditorActionListener { _, _, _ -> use(); true }
        addView(text(getString(R.string.exact), 17f, INK))
        addView(field, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(12); marginEnd = dp(8) })
        addView(text(getString(exact.unit), 17f, INK))
        addView(link(R.string.exact_use) { use() }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(20) })
    }

    private fun drawRelay() {
        val address = OwnRelay(this).address
        body.addView(text(getString(R.string.relay), 20f, INK, Typeface.create("sans-serif-medium", Typeface.NORMAL)), space(top = 36))
        body.addView(text(if (address.isEmpty()) getString(R.string.relay_none) else getString(R.string.relay_set, address), 16f, SOFT), space(top = 6))
        body.addView(button(if (address.isEmpty()) R.string.relay_add else R.string.relay_change, false) { showRelay() }, space(top = 14))
    }

    private fun showRelay() {
        if (!shown) return
        val relay = OwnRelay(this)
        fun field(label: Int, kind: Int) = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or kind
            setHint(label)
            textSize = 17f
            setTextColor(INK)
            setHintTextColor(SOFT)
            backgroundTintList = ColorStateList.valueOf(INK)
        }
        val address = field(R.string.relay_address, InputType.TYPE_TEXT_VARIATION_URI).apply { setText(relay.address) }
        val secret = field(R.string.relay_secret, InputType.TYPE_TEXT_VARIATION_PASSWORD)
        val done = { a: String, s: String -> relay.set(a, s); relaying?.dismiss(); draw() }
        relaying = sheet {
            addView(text(getString(R.string.relay), 24f, INK, Typeface.create("sans-serif-medium", Typeface.NORMAL)))
            addView(text(getString(R.string.relay_text), 16f, SOFT), space(top = 8))
            addView(address, space(top = 16))
            addView(secret, space(top = 8))
            addView(button(R.string.relay_save, true) {
                val a = address.text.toString().trim()
                val s = secret.text.toString().trim()
                if (!OwnRelay.accepts(a)) { address.error = getString(R.string.relay_wrong); address.requestFocus() }
                else if (s.isEmpty()) secret.requestFocus()
                else done(a, s)
            }, space(top = 20))
            if (relay.address.isNotEmpty()) addView(button(R.string.remove, false) { done("", "") }, space(top = 10))
            addView(button(R.string.close, false) { relaying?.dismiss() }, space(top = 10))
            aboveKeyboard()
        }.apply { typing(); show() }
        address.requestFocus()
    }

    /** What the last connection measured. Copying it is the only way it leaves the device. */
    private fun drawSpeed() {
        val list = JSONArray(getSharedPreferences("speed", MODE_PRIVATE).getString("list", "[]"))
        val last = list.optJSONObject(0) ?: return
        val hardware = if (last.isNull("hardware")) "" else getString(if (last.getBoolean("hardware")) R.string.speed_hardware else R.string.speed_software)
        val lines = listOf(
            getString(R.string.speed_picture, last.getLong("width"), last.getLong("height"), last.getLong("framesPerSecond")),
            getString(R.string.speed_encoding, last.getDouble("encodeMs"), last.getDouble("encodeWorstMs"), last.getString("codec"), hardware).trim(),
            if (last.isNull("roundTripMs")) "" else getString(if (last.getBoolean("relayed")) R.string.speed_relayed else R.string.speed_direct, last.getDouble("roundTripMs")),
        )
        body.addView(text(getString(R.string.speed), 20f, INK, Typeface.create("sans-serif-medium", Typeface.NORMAL)), space(top = 36))
        body.addView(text(lines.filter { it.isNotEmpty() }.joinToString("\n"), 16f, SOFT).apply { setLineSpacing(0f, 1.2f) }, space(top = 6))
        body.addView(link(R.string.speed_copy) {
            val about = JSONObject().put("device", "${Build.MANUFACTURER} ${Build.MODEL}").put("android", Build.VERSION.RELEASE).put("akebono", BuildConfig.VERSION_NAME).put("connections", list)
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("akebono", about.toString(1)))
        })
    }

    private fun showQuestion(name: String?) {
        if (name == null || !shown) { asking?.dismiss(); asking = null; return }
        if (asking != null) return
        pairing?.dismiss()
        confirming?.dismiss()
        relaying?.dismiss()
        choosing?.dismiss()
        asking = sheet {
            addView(text(getString(R.string.ask_title, name), 24f, INK, Typeface.create("sans-serif-medium", Typeface.NORMAL)))
            addView(text(getString(R.string.ask_text), 16f, SOFT), space(top = 8))
            val reply = { allow: Boolean -> HostService.send(this@MainActivity, HostService.ANSWER) { putExtra("allow", allow) } }
            addView(button(R.string.allow, true) { reply(true) }, space(top = 24))
            addView(button(R.string.refuse, false) { reply(false) }, space(top = 10))
        }.apply { setCancelable(false); show() }
    }

    private fun showPairing() {
        if (!shown) return
        val link = Pairing.link(System.currentTimeMillis())
        pairing = sheet {
            addView(text(getString(R.string.pair_title), 24f, INK, Typeface.create("sans-serif-medium", Typeface.NORMAL)))
            addView(text(getString(R.string.pair_text), 16f, SOFT), space(top = 8))
            addView(ImageView(context).apply {
                setImageBitmap(qr(link))
                contentDescription = getString(R.string.pair_title)
            }, LinearLayout.LayoutParams(dp(232), dp(232)).apply { gravity = Gravity.CENTER; topMargin = dp(20) })
            addView(button(R.string.pair_send, true) {
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, link), null))
            }, space(top = 20))
            addView(button(R.string.close, false) { pairing?.dismiss() }, space(top = 10))
        }.apply {
            // The link is a key: keep it out of screenshots and of the shared picture itself.
            window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            show()
        }
    }

    private fun qr(content: String): Bitmap {
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 0))
        val scale = maxOf(1, dp(232) / matrix.width)
        val size = matrix.width * scale
        return Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).apply {
            for (y in 0 until size) for (x in 0 until size) setPixel(x, y, if (matrix[x / scale, y / scale]) INK else PAPER)
        }
    }

    private fun sheet(fill: LinearLayout.() -> Unit) = Dialog(this, android.R.style.Theme_Material_Light_NoActionBar).apply {
        setContentView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(28), dp(24), dp(28))
            background = GradientDrawable().apply { setColor(PAPER); cornerRadii = FloatArray(8) { if (it < 4) dp(24).toFloat() else 0f } }
            fill()
        })
        window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            setLayout(MATCH_PARENT, WRAP_CONTENT)
            setGravity(Gravity.BOTTOM)
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(0.45f)
        }
    }

    private fun row(viewer: Viewer, twin: Boolean, live: Boolean): View {
        // Browsers of one kind have one name, so two of them are told apart by the end of their keys.
        val name = viewer.name.ifEmpty { getString(R.string.unnamed) } + if (twin) " (${viewer.key.takeLast(4)})" else ""
        val seen = if (System.currentTimeMillis() - viewer.lastSeen < DateUtils.MINUTE_IN_MILLIS) getString(R.string.seen_now)
            else getString(R.string.seen, DateUtils.getRelativeTimeSpanString(viewer.lastSeen))
        return row(name, if (live) getString(R.string.head_connected) else seen) {
            confirm(getString(R.string.remove_title, name)) {
                Viewers(this).remove(viewer.key)
                HostService.send(this, HostService.REVOKE) { putExtra("key", viewer.key) }
                draw()
            }
        }
    }

    private fun confirm(title: String, remove: () -> Unit) {
        confirming?.dismiss()
        confirming = sheet {
            addView(text(title, 24f, INK, Typeface.create("sans-serif-medium", Typeface.NORMAL)))
            addView(text(getString(R.string.remove_text), 16f, SOFT), space(top = 8))
            addView(button(R.string.remove, true) { confirming?.dismiss(); remove() }, space(top = 24))
            addView(button(R.string.keep, false) { confirming?.dismiss() }, space(top = 10))
        }.apply { show() }
    }

    private fun row(name: String, detail: String, action: Int = R.string.remove, run: () -> Unit) = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(14), 0, dp(14))
        val words = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(text(name, 17f, INK))
            addView(text(detail, 14f, SOFT))
        }
        addView(words, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        addView(link(action, run))
    }

    private fun need(title: Int, detail: Int, action: Int, run: () -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18), dp(16), dp(18), dp(6))
        background = GradientDrawable().apply { cornerRadius = dp(16).toFloat(); setStroke(dp(1), LINE) }
        layoutParams = space(top = 20)
        addView(text(getString(title), 17f, INK, Typeface.create("sans-serif-medium", Typeface.NORMAL)))
        addView(text(getString(detail), 15f, SOFT), space(top = 4))
        addView(link(action, run), LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
    }

    private fun link(label: Int, run: () -> Unit) = text(getString(label), 16f, LINK, Typeface.create("sans-serif-medium", Typeface.NORMAL)).apply {
        gravity = Gravity.CENTER_VERTICAL
        minHeight = dp(48)
        setOnClickListener { run() }
        accessibilityDelegate = AsButton
    }

    private fun button(label: Int, main: Boolean, run: () -> Unit) =
        text(getString(label), 17f, if (main) Color.WHITE else INK, Typeface.create("sans-serif-medium", Typeface.NORMAL)).apply {
            gravity = Gravity.CENTER
            minHeight = dp(54)
            val shape = GradientDrawable().apply {
                cornerRadius = dp(27).toFloat()
                if (main) setColor(INK) else setStroke(dp(1), SOFT)
            }
            val mask = GradientDrawable().apply { cornerRadius = dp(27).toFloat(); setColor(Color.WHITE) }
            background = RippleDrawable(ColorStateList.valueOf(0x33888888), shape, mask)
            setOnClickListener { run() }
            accessibilityDelegate = AsButton
        }

    private object AsButton : View.AccessibilityDelegate() {
        override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            info.className = "android.widget.Button"
        }
    }

    private fun text(content: CharSequence, size: Float, color: Int, face: Typeface = Typeface.DEFAULT) = TextView(this).apply {
        text = content
        textSize = size
        setTextColor(color)
        typeface = face
    }

    private fun space(top: Int) = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(top) }
}

/** The state as a sunrise: below the horizon when off, clear of it when someone is here. */
class SkyView(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var height = -0.35f
    private var target = -0.35f

    fun rise(to: Float) {
        if (to == target) return
        target = to
        android.animation.ValueAnimator.ofFloat(height, to).apply {
            duration = 900
            interpolator = android.view.animation.DecelerateInterpolator(2f)
            addUpdateListener { height = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val d = resources.displayMetrics.density
        val horizon = getHeight() - 44 * d
        val radius = 56 * d
        canvas.save()
        canvas.clipRect(0f, 0f, width.toFloat(), horizon)
        paint.color = SUN
        canvas.drawCircle(24 * d + radius, horizon + radius - height * 2 * radius, radius, paint)
        canvas.restore()
        paint.color = INK
        canvas.drawRect(0f, horizon, width.toFloat(), horizon + 2 * d, paint)
    }
}
