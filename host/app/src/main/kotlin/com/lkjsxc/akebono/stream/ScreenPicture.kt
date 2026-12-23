package com.lkjsxc.akebono.stream

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import com.lkjsxc.akebono.media.ScreenSink
import com.lkjsxc.akebono.media.ScreenSource
import com.lkjsxc.akebono.media.SurfaceSink
import com.lkjsxc.akebono.moonlight.Picture
import com.lkjsxc.akebono.moonlight.PictureRequest
import org.webrtc.EglBase
import org.webrtc.VideoFrame

/** Encodes the shared screen for Moonlight, in the size its client asked for. */
class ScreenPicture(
    private val egl: EglBase.Context,
    private val main: Handler,
    private val screen: () -> ScreenSource?,
    /** Told the width / height of each picture. */
    private val shaped: (Float) -> Unit,
) : Picture {
    /** An encoder drops a frame that is not later than the one before, which a repeated one never is. */
    private class Later(val to: SurfaceSink, private val waiting: Waiting) : ScreenSink {
        private var last = 0L
        override fun onFrame(frame: VideoFrame) {
            val late = frame.timestampNs <= last
            val time = if (late) maxOf(System.nanoTime(), last + 1000) else frame.timestampNs
            if (!waiting.enter(time / 1000, System.nanoTime() / 1_000_000)) return
            last = time
            // Shares the buffer: whoever keeps the new frame holds the buffer itself.
            to.onFrame(if (late) VideoFrame(frame.buffer, frame.rotation, last) else frame)
        }
    }

    private var sink: Later? = null
    private var surface: Surface? = null
    private var codec: MediaCodec? = null
    private var thread: HandlerThread? = null

    @Synchronized override fun start(request: PictureRequest, send: (ByteArray, Boolean) -> Unit) {
        stop()
        val width = request.width / 16 * 16
        val height = request.height / 16 * 16
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, request.kbps * 1000)
            setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)
            setInteger(MediaFormat.KEY_FRAME_RATE, request.fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 10)
            setInteger(MediaFormat.KEY_PRIORITY, 0)
            setInteger(MediaFormat.KEY_LATENCY, 1)
            setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
            // A still screen produces no frames, and Moonlight takes silence for a broken connection.
            setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000)
            setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER, request.fps.toFloat())
        }
        val looper = HandlerThread("ml-encoder", android.os.Process.THREAD_PRIORITY_DISPLAY).apply { start() }
        val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        thread = looper
        codec = encoder
        var headers = ByteArray(0)
        // Each frame in a software encoder adds its whole encoding time to the delay (measured on the emulator: 100, 140 and 190 ms
        // with 1, 2 and 3 frames, at the same frame rate). A hardware one may hold a frame until the next arrives, so it gets more.
        val waiting = Waiting(if (encoder.codecInfo.isSoftwareOnly) 1 else 3)
        encoder.setCallback(object : MediaCodec.Callback() {
            override fun onInputBufferAvailable(codec: MediaCodec, index: Int) {}
            override fun onOutputFormatChanged(codec: MediaCodec, format: MediaFormat) {}
            override fun onError(codec: MediaCodec, e: MediaCodec.CodecException) { Log.w("akebono", "Encoder", e) }
            override fun onOutputBufferAvailable(codec: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
                val data = runCatching {
                    ByteArray(info.size).also { codec.getOutputBuffer(index)!!.apply { position(info.offset) }.get(it) }
                        .also { codec.releaseOutputBuffer(index, false) }
                }.getOrNull() ?: return
                if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && waiting.leave(info.presentationTimeUs)) main.post { screen()?.repeatFrame() }
                if (data.isEmpty()) return
                if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) { headers = data; return }
                val key = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                // Android can be asked for headers in front, but an encoder that cannot do it then refuses to start.
                send(if (key && !beginsWithSps(data)) headers + data else data, key)
            }
        }, Handler(looper.looper))
        encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val input = encoder.createInputSurface()
        surface = input
        encoder.start()
        val drawing = Later(SurfaceSink(egl, input, width, height), waiting)
        sink = drawing
        shaped(width.toFloat() / height)
        main.post { screen()?.add(drawing) }
    }

    private fun beginsWithSps(data: ByteArray): Boolean {
        val at = if (data.size > 4 && data[2] == 1.toByte()) 3 else 4
        return data.size > at && data[at].toInt() and 31 == 7
    }

    @Synchronized override fun requestKeyFrame() {
        runCatching { codec?.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }) }
        // The encoder only answers with its next frame, and a still screen has none.
        if (codec != null) main.post { screen()?.repeatFrame() }
    }

    @Synchronized override fun stop() {
        val encoder = codec ?: return
        codec = null
        sink?.let { drawing ->
            // Not awaited: the main thread may be waiting for this. A closed sink ignores what still arrives.
            main.post { screen()?.remove(drawing) }
            drawing.to.close()
        }
        sink = null
        runCatching { encoder.stop() }
        encoder.release()
        surface?.release()
        surface = null
        thread?.quitSafely()
        thread = null
    }
}
