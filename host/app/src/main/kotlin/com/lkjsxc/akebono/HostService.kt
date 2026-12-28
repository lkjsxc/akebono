package com.lkjsxc.akebono

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.ConnectivityManager
import android.net.Network
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import com.lkjsxc.akebono.media.Codecs
import com.lkjsxc.akebono.media.Late
import com.lkjsxc.akebono.media.Pace
import com.lkjsxc.akebono.media.PlaybackSound
import com.lkjsxc.akebono.media.Quality
import com.lkjsxc.akebono.media.ScreenSource
import com.lkjsxc.akebono.media.Speed
import com.lkjsxc.akebono.stream.MoonlightLink
import org.json.JSONArray
import org.json.JSONObject
import org.webrtc.AudioTrack
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.EglBase
import org.webrtc.HardwareVideoEncoderFactory
import org.webrtc.MediaConstraints
import org.webrtc.PeerConnectionFactory
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import org.webrtc.YuvConverter
import org.webrtc.audio.JavaAudioDeviceModule
import org.webrtc.promptEncoders

data class HostState(
    val running: Boolean = false,
    val reachable: Boolean = false,
    val sharing: Boolean = false,
    val connected: List<String> = emptyList(),
    val connectedKeys: Set<String> = emptySet(),
    val asking: String? = null,
    val moonlight: MoonlightLink.State = MoonlightLink.State.OFF,
    /** The address of a Moonlight client that shows a PIN and waits for it to be typed here. */
    val pinFor: String? = null,
)

/** Stays reachable, holds the screen consent, and runs the sessions. All on the main thread. */
class HostService : Service(), Relays.Listener, Session.Host {
    companion object {
        private const val NOTE = 1
        private const val ASK = 2
        /** Viewers at once, and as many again that have not proved themselves yet. */
        private const val MOST = 8
        const val SHARE = "share"
        const val ANSWER = "answer"
        const val REVOKE = "revoke"
        const val STOP = "stop"
        const val TUNE = "tune"
        const val MOONLIGHT = "moonlight"
        const val PIN = "pin"
        const val FORGET = "forget"

        var state = HostState()
            private set(value) { field = value; onState?.invoke() }
        var onState: (() -> Unit)? = null
        internal var current: HostService? = null
            private set

        fun start(context: Context) {
            context.getSharedPreferences("host", MODE_PRIVATE).edit().putBoolean("on", true).apply()
            context.startForegroundService(Intent(context, HostService::class.java))
        }
        fun send(context: Context, action: String, fill: Intent.() -> Unit = {}) {
            context.startService(Intent(context, HostService::class.java).setAction(action).apply(fill))
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private val sessions = linkedMapOf<String, Session>()
    private lateinit var viewers: Viewers
    private lateinit var relays: Relays
    /** Where this device listens, by topic: for each viewer, and for whoever holds the link. */
    private var rooms = mapOf<String, Pair<Room, String?>>()
    private val outbox = linkedMapOf<Session, MutableList<JSONObject>>()
    /** Sessions that are over. A relay, or anyone who listens there, can repeat their greeting. */
    private val over = ArrayDeque<String>()
    internal lateinit var egl: EglBase
        private set
    private lateinit var helper: SurfaceTextureHelper
    private lateinit var adm: JavaAudioDeviceModule
    private val sound = PlaybackSound()
    override lateinit var factory: PeerConnectionFactory
    override lateinit var video: VideoTrack
    override lateinit var audio: AudioTrack
    override lateinit var hardware: List<String>
    override val quality by lazy { Quality(this) }
    /** For tests on an emulator: Android's software encoder in the place of a hardware one, and the emulator's network as one at home. */
    private val soft by lazy {
        val file = java.io.File(filesDir, "soft")
        if (BuildConfig.DEBUG && file.exists()) file.readText().split(Regex("\\s+")).filter { it.isNotEmpty() }.ifEmpty { listOf("H264") } else emptyList()
    }
    /** The same for a graphics chip that is busy with a game (how much, see Late), and for an encoder that sends
     * pictures out of their order (how many between two others). */
    private fun test(name: String) = java.io.File(filesDir, name).takeIf { BuildConfig.DEBUG && it.exists() }?.readText()?.trim()?.toIntOrNull() ?: 0
    /** An encoder has sent pictures out of their order. From then on, until akebono is turned off, only what cannot do that. */
    @Volatile private var plain = false
    override val metered get() = soft.isEmpty() && getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered
    private lateinit var source: VideoSource
    private val pace = Pace()
    internal var projection: MediaProjection? = null
        private set
    internal var screen: ScreenSource? = null
        private set
    private var moonlight: MoonlightLink? = null
    private var question: Pair<Session, (Boolean) -> Unit>? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        getSystemService(NotificationManager::class.java).createNotificationChannels(listOf(
            NotificationChannel("status", getString(R.string.channel_status), NotificationManager.IMPORTANCE_LOW),
            NotificationChannel("ask", getString(R.string.channel_ask), NotificationManager.IMPORTANCE_HIGH),
        ))
        startForeground(NOTE, note(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE.takeIf { android.os.Build.VERSION.SDK_INT >= 34 } ?: 0)
        viewers = Viewers(this)
        PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(this)
            // A screen that sends no frames leaves only the sound's small allowance. Without this WebRTC then probes at that rate, takes
            // the result for the whole link, and drops nearly every frame for seconds once the screen moves again.
            .setFieldTrials("WebRTC-Bwe-ProbingConfiguration/skip_if_est_larger_than_fraction_of_max:1.0/" +
                // Tells the viewer to show each picture the moment it is decoded. Otherwise a browser holds pictures back to even them out and to
                // wait for the sound: about 60 of 105 ms from screen to screen, measured with tools/game.mjs.
                "WebRTC-ForceSendPlayoutDelay/min_ms:0,max_ms:0/")
            .createInitializationOptions())
        if (BuildConfig.DEBUG) org.webrtc.Logging.enableLogToDebugOutput(org.webrtc.Logging.Severity.LS_INFO)
        egl = EglBase.create()
        helper = SurfaceTextureHelper.create("akebono-screen", egl.eglBaseContext, false, YuvConverter(), pace)
        adm = JavaAudioDeviceModule.builder(this).setSampleRate(PlaybackSound.RATE).setUseStereoInput(true)
            .setUseHardwareAcousticEchoCanceler(false).setUseHardwareNoiseSuppressor(false)
            .setAudioBufferCallback(sound).createAudioDeviceModule()
        adm.setAudioRecordEnabled(false)
        hardware = soft.ifEmpty { HardwareVideoEncoderFactory(egl.eglBaseContext, true, true).supportedCodecs.map { it.name }.distinct() }
        factory = PeerConnectionFactory.builder().setAudioDeviceModule(adm)
            .setVideoEncoderFactory(promptEncoders(egl.eglBaseContext, soft, test("late").takeIf { it > 0 }?.let(::Late), test("between"), { plain }) {
                main.post { straighten() }
            })
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(egl.eglBaseContext)).createPeerConnectionFactory()
        // Not as a screencast: WebRTC then sends no faster than the picture's average rate, and packets wait in the phone (59 ms instead of 9).
        source = factory.createVideoSource(false)
        video = factory.createVideoTrack("screen", source)
        val plain = MediaConstraints().apply {
            for (name in listOf("googEchoCancellation", "googAutoGainControl", "googNoiseSuppression", "googHighpassFilter")) {
                mandatory += MediaConstraints.KeyValuePair(name, "false")
            }
        }
        audio = factory.createAudioTrack("sound", factory.createAudioSource(plain))
        relays = Relays(main, this)
        listen()
        relays.fill()
        Pairing.onChange = { main.post(listen) }
        getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(network, main)
        getSystemService(DisplayManager::class.java).registerDisplayListener(turned, main)
        ControlService.onChange = { main.post(::refresh) }
        MainActivity.onShown = { tellAll(); remind() }
        current = this
        main.postDelayed(measure, 1000)
        if (getSharedPreferences("host", MODE_PRIVATE).getBoolean("moonlight", false)) moonlight = MoonlightLink(this)
        refresh()
    }

    /** Pictures from the screen in each of the last seconds. A viewer that comes back after a break reads from it whether this device went on. */
    private val past = ArrayDeque<Int>()
    private var ran = 0L

    private val measure = object : Runnable {
        override fun run() {
            val captured = screen?.let { pace.take() }
            // Where Android let the whole app stand still, those seconds had no pictures.
            val now = android.os.SystemClock.elapsedRealtime()
            if (ran > 0) repeat(((now - ran) / 1000 - 1).coerceIn(0, 20).toInt()) { past.addLast(0) }
            ran = now
            past.addLast(captured?.count ?: 0)
            while (past.size > 20) past.removeFirst()
            sessions.values.filter { it.live }.forEach { it.measure(captured, past.toList()) }
            main.postDelayed(this, 1000)
        }
    }

    /** H.264 Baseline has no pictures that refer to later ones; H.265 has no such kind. The viewers come back by themselves. */
    private fun straighten() {
        if (plain) return
        android.util.Log.w("akebono", "The encoder changes the order of pictures")
        plain = true
        hardware = hardware - "H265"
        sessions.values.filter { it.live }.forEach { it.speed.disorder = true; end(it) }
    }

    private fun keepSpeed(session: Session) {
        val result = session.speed.result() ?: return
        val prefs = getSharedPreferences("speed", MODE_PRIVATE)
        result.put("at", System.currentTimeMillis()).put("name", session.name)
            // What the person chose: "limitedBy" says "bandwidth" for a low bitrate of their own too.
            .put("settings", "mbps ${quality.mbps}, side ${quality.side}, fps ${quality.fps}, h264 only ${quality.h264Only}, wait ${quality.hold}")
        prefs.edit().putString("list", Speed.keep(JSONArray(prefs.getString("list", "[]")), result).toString()).apply()
    }

    private val network = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = relays.hurry()
    }
    private val turned = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(id: Int) {}
        override fun onDisplayRemoved(id: Int) {}
        override fun onDisplayChanged(id: Int) { if (screen?.refreshSize() == true) tellAll() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            SHARE -> share(intent)
            ANSWER -> answer(intent.getBooleanExtra("allow", false))
            REVOKE -> intent.getStringExtra("key")?.let { key ->
                viewers.remove(key)
                sessions.values.filter { it.viewerKey == key }.forEach { it.refuse("unpaired") }
                listen()
            }
            MOONLIGHT -> {
                val on = intent.getBooleanExtra("on", false)
                getSharedPreferences("host", MODE_PRIVATE).edit().putBoolean("moonlight", on).apply()
                if (!on) { moonlight?.close(); moonlight = null } else if (moonlight == null) moonlight = MoonlightLink(this)
                moonlightChanged()
            }
            TUNE -> {
                if (screen?.refreshSize() == true) tellAll()
                // The kind of picture is agreed on at the start. The viewer comes back by itself.
                val again = intent.getBooleanExtra("again", false)
                sessions.values.filter { it.live }.forEach { if (again) end(it) else it.tune() }
            }
            PIN -> moonlight?.answer(intent.getStringExtra("pin"))
            FORGET -> intent.getByteArrayExtra("certificate")?.let { moonlight?.forget(it) }
            STOP -> {
                getSharedPreferences("host", MODE_PRIVATE).edit().putBoolean("on", false).apply()
                stopSelf()
            }
        }
        return START_STICKY
    }

    private fun share(intent: Intent) {
        @Suppress("DEPRECATION")
        val data = intent.getParcelableExtra<Intent>("data") ?: return
        stopSharing()
        startForeground(NOTE, note(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or
            if (android.os.Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0)
        val granted = getSystemService(MediaProjectionManager::class.java).getMediaProjection(intent.getIntExtra("code", 0), data) ?: return
        granted.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { if (projection === granted) stopSharing() }
        }, main)
        projection = granted
        screen = ScreenSource(this, granted, helper, source, pace, quality) { x, y -> soft.isNotEmpty() || Codecs.able(hardware, quality.fps)(x, y) }.also { it.start() }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            runCatching { sound.start(granted) }.onFailure { android.util.Log.w("akebono", "No playback sound", it) }
        }
        getSystemService(NotificationManager::class.java).cancel(ASK)
        refresh()
    }

    private fun stopSharing() {
        moonlight?.endStream()
        sound.stop()
        screen?.stop()
        screen = null
        projection?.also { projection = null }?.stop()
        refresh()
    }

    override fun onReachable(reachable: Boolean) {
        state = state.copy(reachable = reachable)
        refresh()
    }

    private val listen = Runnable { listen() }

    /** Follows the paired viewers, the link that is out, and links used by sessions that still need them. */
    private fun listen() {
        main.removeCallbacks(listen)
        val now = System.currentTimeMillis()
        val all = viewers.all().map { Room(Protocol.unb64(it.room)) to it.key } +
            sessions.values.map { it.room to it.owner } + listOfNotNull(Pairing.room(now)?.let { it to null })
        rooms = all.associateBy { it.first.topic }
        relays.listen(rooms.keys.sorted())
        Pairing.left(now).let { if (it > 0) main.postDelayed(listen, it + 100) }
    }

    override fun onSealed(topic: String, content: String) {
        val (room, owner) = rooms[topic] ?: return
        val said = room.unseal(topic, content) ?: return
        val session = sessions[said.peer] ?: arrive(said, room, owner) ?: return
        if (session.room.topic != topic) return
        for (body in said.bodies) if (sessions[session.peer] === session) runCatching { session.receive(body) }.onFailure { end(session) }
    }

    private fun arrive(said: Room.Said, room: Room, owner: String?): Session? {
        if (said.peer in over || said.bodies.firstOrNull()?.optString("k") != "hello") return null
        if (owner == null && Pairing.left(System.currentTimeMillis()) == 0L) return null
        // Whoever has not proved anything yet makes room for the next.
        val waiting = sessions.values.filter { !it.live && question?.first !== it }
        if (waiting.size >= MOST) end(waiting.first())
        return Session(said.peer, room, owner, this).also { sessions[said.peer] = it; expire(it) }
    }

    private fun expire(session: Session) {
        main.postDelayed({ if (sessions[session.peer] === session && !session.live) if (question?.first === session) expire(session) else end(session) }, 45_000)
    }

    override fun post(action: () -> Unit) { main.post(action) }

    override fun send(session: Session, body: JSONObject) {
        val box = outbox.getOrPut(session) { mutableListOf<JSONObject>().also { main.postDelayed({ flush(session) }, if (body.optString("k") == "ice") 60 else 0) } }
        box += body
    }

    /** Addresses are found in bursts; one message carries a burst. */
    private fun flush(session: Session) {
        val bodies = outbox.remove(session) ?: return
        val topic = session.room.topicOf(session.peer)
        relays.publish(topic, session.room.seal(topic, session.peer, bodies))
    }

    override fun vouch(session: Session) {
        val live = sessions.values.filter { it.live }
        // A page that was closed or reloaded can seem live for a while. It never keeps the same browser out.
        if (live.size >= MOST) end(live.firstOrNull { it.viewerKey == session.viewerKey } ?: return session.refuse("busy"))
        OwnRelay(this).servers { ours, theirs -> main.post { if (sessions[session.peer] === session) runCatching { session.servers(ours, theirs) }.onFailure { end(session) } } }
    }
    override fun isPaired(key: String) = viewers.find(key) != null

    override fun pair(session: Session, room: Room) {
        viewers.put(Viewer(session.viewerKey, session.name, System.currentTimeMillis(), Protocol.b64(room.secret)))
        listen()
    }

    override fun askToPair(session: Session, name: String, answer: (Boolean) -> Unit) {
        question?.second?.invoke(false)
        question = session to answer
        state = state.copy(asking = name.ifEmpty { getString(R.string.unnamed) })
        remind()
    }

    /** The question as a notification, while akebono's own screens are not there to show it. */
    private fun remind() {
        if (question == null) return
        if (MainActivity.shown) return getSystemService(NotificationManager::class.java).cancel(ASK)
        // Allowing is possible only in akebono itself, where a viewer already connected cannot press it.
        val refuse = PendingIntent.getService(this, 2, Intent(this, HostService::class.java).setAction(ANSWER).putExtra("allow", false),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        alert(getString(R.string.ask_title, state.asking), getString(R.string.ask_text), open()) {
            addAction(Notification.Action.Builder(null, getString(R.string.refuse), refuse).build())
        }
    }

    private fun answer(allow: Boolean) {
        val (session, reply) = question ?: return
        question = null
        state = state.copy(asking = null)
        getSystemService(NotificationManager::class.java).cancel(ASK)
        reply(allow)
    }

    override fun onLive(session: Session) {
        val viewer = viewers.find(session.viewerKey)
        if (sessions[session.peer] !== session || viewer == null) return end(session)
        viewers.put(viewer.copy(name = session.name, lastSeen = System.currentTimeMillis()))
        if (projection == null) {
            val share = PendingIntent.getActivity(this, 3, Intent(this, ShareActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            alert(getString(R.string.share_title, session.name), getString(R.string.share_text), share)
        }
        refresh()
        screen?.repeatFrame()
        // Beside another viewer the new encoder may start just after that frame.
        main.postDelayed({ screen?.repeatFrame() }, 300)
        main.postDelayed({ if (session.live) session.measure() }, 700)
    }

    override fun onInput(session: Session, message: JSONObject) {
        if (message.optString("k") == "ping") return tellAll()
        ControlService.instance?.input(session, message)
    }

    override fun end(session: Session) {
        session.end()
        if (sessions[session.peer] !== session) return
        flush(session)
        sessions.remove(session.peer)
        over.addLast(session.peer)
        if (over.size > 256) over.removeFirst()
        keepSpeed(session)
        ControlService.instance?.forget(session)
        if (question?.first === session) { question = null; state = state.copy(asking = null) }
        // Not from inside one of the connection's own callbacks.
        main.post { session.close() }
        listen()
        refresh()
    }

    /** Moonlight's question, stream or state changed. */
    internal fun moonlightChanged() {
        val pinFor = moonlight?.asking
        if (pinFor != state.pinFor && question == null) {
            if (pinFor == null) getSystemService(NotificationManager::class.java).cancel(ASK)
            else if (!MainActivity.shown) alert(getString(R.string.pin_title), getString(R.string.pin_text, pinFor), open())
        }
        refresh()
    }

    private fun refresh() {
        val live = sessions.values.filter { it.live }
        screen?.setActive(live.isNotEmpty())
        val names = live.map { it.name } + listOfNotNull("Moonlight".takeIf { moonlight?.streaming == true })
        ControlService.instance?.watched(names.isNotEmpty())
        state = state.copy(running = true, sharing = projection != null, connected = names, connectedKeys = live.mapTo(mutableSetOf()) { it.viewerKey },
            moonlight = moonlight?.state ?: MoonlightLink.State.OFF, pinFor = moonlight?.asking)
        getSystemService(NotificationManager::class.java).notify(NOTE, note())
        tellAll()
    }

    private val deviceName by lazy {
        android.provider.Settings.Global.getString(contentResolver, android.provider.Settings.Global.DEVICE_NAME)?.take(40) ?: android.os.Build.MODEL
    }

    private fun tellAll() {
        val size = screen?.size
        val message = JSONObject().put("k", "state").put("sharing", projection != null)
            .put("control", ControlService.instance != null).put("typing", android.os.Build.VERSION.SDK_INT >= 33)
            .put("own", MainActivity.shown).put("name", deviceName).put("relays", JSONArray(Relays.KNOWN))
            .put("w", size?.x ?: 0).put("h", size?.y ?: 0)
        sessions.values.filter { it.live }.forEach { it.tell(message) }
    }

    private fun open() = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)

    private fun note(): Notification {
        val names = state.connected
        val title = when {
            names.isNotEmpty() -> getString(R.string.note_connected, names.joinToString())
            state.reachable -> getString(R.string.note_ready)
            else -> getString(R.string.note_connecting)
        }
        val stop = PendingIntent.getService(this, 4, Intent(this, HostService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, "status").setSmallIcon(R.drawable.mark).setContentTitle(title).setOngoing(true)
            .setColor(getColor(R.color.sun)).setContentIntent(open())
            .addAction(Notification.Action.Builder(null, getString(R.string.turn_off), stop).build()).build()
    }

    private fun alert(title: String, text: String, tap: PendingIntent, more: Notification.Builder.() -> Unit = {}) =
        getSystemService(NotificationManager::class.java).notify(ASK, Notification.Builder(this, "ask")
            .setSmallIcon(R.drawable.mark).setContentTitle(title).setContentText(text).setColor(getColor(R.color.sun))
            .setContentIntent(tap).setAutoCancel(true).apply(more).build())

    override fun onDestroy() {
        getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(network)
        getSystemService(DisplayManager::class.java).unregisterDisplayListener(turned)
        ControlService.onChange = null
        MainActivity.onShown = null
        Pairing.onChange = null
        current = null
        ControlService.instance?.watched(false)
        main.removeCallbacks(listen)
        relays.close()
        // Before the graphics context it draws with goes.
        moonlight?.close()
        moonlight = null
        main.removeCallbacks(measure)
        sessions.values.forEach { keepSpeed(it); it.end(); ControlService.instance?.forget(it); it.close() }
        sessions.clear()
        stopSharing()
        video.dispose(); source.dispose(); audio.dispose(); factory.dispose(); adm.release(); helper.dispose(); egl.release()
        getSystemService(NotificationManager::class.java).cancelAll()
        state = HostState()
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (context.getSharedPreferences("host", Context.MODE_PRIVATE).getBoolean("on", false)) HostService.start(context)
    }
}
