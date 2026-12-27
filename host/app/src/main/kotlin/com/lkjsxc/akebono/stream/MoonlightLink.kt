package com.lkjsxc.akebono.stream

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Base64
import android.util.Log
import com.lkjsxc.akebono.BuildConfig
import com.lkjsxc.akebono.ControlService
import com.lkjsxc.akebono.HostService
import com.lkjsxc.akebono.moonlight.MoonlightHost
import com.lkjsxc.akebono.moonlight.Owner
import com.lkjsxc.akebono.moonlight.PairedClient
import com.lkjsxc.akebono.moonlight.Ports
import com.lkjsxc.akebono.moonlight.Store
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Announces this device to Moonlight on the local network, and joins its clients to the shared screen, the sound
 * and the accessibility service. Everything public is for the main thread, which never waits for the network here
 * except in [close].
 */
class MoonlightLink(private val service: HostService) {
    enum class State { OFF, STARTING, ON, FAILED }
    private class Viewer(val certificate: ByteArray)
    private class Question(val address: String) { val answer = CompletableFuture<String?>() }

    private val main = Handler(Looper.getMainLooper())
    private val name = Settings.Global.getString(service.contentResolver, Settings.Global.DEVICE_NAME) ?: Build.MODEL
    private val net = service.getSystemService(ConnectivityManager::class.java)
    private val nsd = service.getSystemService(NsdManager::class.java)
    private var host: MoonlightHost? = null
    private var closed = false
    @Volatile private var viewer: Viewer? = null
    private var question: Question? = null

    var state = State.STARTING
        private set
    val streaming get() = viewer != null
    val asking get() = question?.address

    private val owner = object : Owner {
        override fun askPin(address: String): String? {
            val mine = Question(address)
            main.post { if (closed) mine.answer.complete(null) else { question = mine; service.moonlightChanged() } }
            val pin = runCatching { mine.answer.get(60, TimeUnit.SECONDS) }.getOrNull()
            main.post { if (question === mine) { question = null; service.moonlightChanged() } }
            return pin
        }
        override fun refusal() = if (service.projection == null) "Start screen sharing on the device first." else null
        @Suppress("DEPRECATION") // The replacement reports changes and has no answer for right now.
        override fun mobileInterfaces() = net.allNetworks.filter { net.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true &&
            net.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) != true }
            .mapNotNull { net.getLinkProperties(it)?.interfaceName }.toSet()
        override fun onPaired(client: PairedClient) { changed() }
        override fun onStreaming(client: PairedClient?) {
            val before = viewer
            viewer = client?.let { Viewer(it.certificate) }
            main.post { before?.let { ControlService.instance?.forget(it) } }
            changed()
        }
        private fun changed() { main.post { if (!closed) service.moonlightChanged() } }
    }

    private val announced = object : NsdManager.RegistrationListener {
        override fun onServiceRegistered(info: NsdServiceInfo) {}
        override fun onRegistrationFailed(info: NsdServiceInfo, error: Int) { Log.w("akebono", "Not announced to Moonlight: $error") }
        override fun onServiceUnregistered(info: NsdServiceInfo) {}
        override fun onUnregistrationFailed(info: NsdServiceInfo, error: Int) {}
    }

    init {
        if (BuildConfig.DEBUG) com.lkjsxc.akebono.moonlight.Log.info = { Log.i("moonlight", it) }
        val egl = service.egl.eglBaseContext
        // Another first port only for testing beside a second host on one machine.
        val ports = Ports(service.getSharedPreferences("host", Context.MODE_PRIVATE).getInt("moonlightPort", 47989))
        // The first start makes a key, which takes a moment.
        thread(name = "ml-open") {
            val opened = runCatching {
                MoonlightHost(name, PrivateStore(service), owner, ScreenPicture(egl, main, { service.screen }) { picture = it },
                    ScreenSound { service.projection }, MoonlightInput(::shape, { ms, run -> main.postDelayed(run, ms) }, ::input), ports)
            }.onFailure { Log.w("akebono", "Moonlight cannot start", it) }.getOrNull()
            main.post {
                if (closed) { opened?.let { thread { it.close() } }; return@post }
                host = opened
                state = if (opened == null) State.FAILED else State.ON
                if (opened != null) nsd.registerService(
                    NsdServiceInfo().apply { serviceName = name; serviceType = "_nvstream._tcp"; port = ports.http },
                    NsdManager.PROTOCOL_DNS_SD, announced,
                )
                service.moonlightChanged()
            }
        }
    }

    /** The shapes of the screen and of the picture. The picture has the client's own size, and the screen sits centred in it. */
    private fun shape(): Pair<Float, Float> {
        val screen = service.screen?.size?.let { it.x.toFloat() / it.y } ?: 1f
        return screen to (picture ?: screen)
    }
    @Volatile private var picture: Float? = null

    private fun input(message: JSONObject) {
        val from = viewer ?: return
        // Whoever was removed in the meantime no longer acts.
        main.post { if (viewer === from) ControlService.instance?.input(from, message) }
    }

    /** What the person typed; null refuses. */
    fun answer(pin: String?) { question?.answer?.complete(pin) }

    fun forget(certificate: ByteArray) {
        val gone = viewer?.takeIf { it.certificate.contentEquals(certificate) }
        if (gone != null) viewer = null
        host?.forget(PairedClient(certificate, 0))
        gone?.let { ControlService.instance?.forget(it) }
        service.moonlightChanged()
    }

    /** The shared screen is going away. */
    fun endStream() { host?.let { thread(name = "ml-end") { it.endStream() } } }

    /** Returns once nothing draws or records for Moonlight any more, or after three seconds. */
    fun close() {
        closed = true
        viewer?.let { gone -> viewer = null; ControlService.instance?.forget(gone) }
        question?.answer?.complete(null)
        question = null
        val open = host ?: return
        host = null
        runCatching { nsd.unregisterService(announced) }
        thread(name = "ml-close") { open.close() }.join(3000)
    }
}

/** App-private preferences; the app is excluded from backup. */
class PrivateStore(context: Context) : Store {
    private val saved = context.getSharedPreferences("moonlight", Context.MODE_PRIVATE)
    private fun bytes(text: String) = Base64.decode(text, Base64.NO_WRAP)
    private fun text(bytes: ByteArray) = Base64.encodeToString(bytes, Base64.NO_WRAP)

    override fun loadIdentity(): Pair<ByteArray, ByteArray>? {
        return bytes(saved.getString("key", null) ?: return null) to bytes(saved.getString("certificate", null) ?: return null)
    }
    override fun saveIdentity(key: ByteArray, certificate: ByteArray) =
        saved.edit().putString("key", text(key)).putString("certificate", text(certificate)).apply()
    override fun clients() = JSONArray(saved.getString("clients", "[]")).let { list ->
        List(list.length()) { i -> list.getJSONObject(i).let { PairedClient(bytes(it.getString("c")), it.getLong("t")) } }
    }
    override fun saveClients(clients: List<PairedClient>) = saved.edit().putString("clients", JSONArray().apply {
        clients.forEach { put(JSONObject().put("c", text(it.certificate)).put("t", it.pairedAt)) }
    }.toString()).apply()
    override fun hostId() = saved.getString("id", null) ?: UUID.randomUUID().toString().also { saved.edit().putString("id", it).apply() }
}
