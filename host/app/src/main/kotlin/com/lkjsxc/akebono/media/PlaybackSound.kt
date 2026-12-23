package com.lkjsxc.akebono.media

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import org.webrtc.audio.JavaAudioDeviceModule
import java.nio.ByteBuffer

/** Feeds WebRTC with what the device is playing. The microphone is never opened. */
class PlaybackSound : JavaAudioDeviceModule.AudioBufferCallback {
    private var record: AudioRecord? = null

    @SuppressLint("MissingPermission") // The caller checks RECORD_AUDIO.
    @Synchronized fun start(projection: MediaProjection) {
        stop()
        val config = AudioPlaybackCaptureConfiguration.Builder(projection)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()
        val format = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_IN_STEREO).build()
        record = AudioRecord.Builder().setAudioFormat(format).setBufferSizeInBytes(RATE / 25 * 4)
            .setAudioPlaybackCaptureConfig(config).build().also { it.startRecording() }
    }

    @Synchronized fun stop() {
        record?.runCatching { stop(); release() }
        record = null
    }

    /** Called on WebRTC's audio thread. A blocking read also sets its pace. */
    override fun onBuffer(buffer: ByteBuffer, format: Int, channels: Int, rate: Int, bytes: Int, timeNs: Long): Long {
        val source = synchronized(this) { record }
        buffer.clear()
        val read = source?.read(buffer, buffer.capacity(), AudioRecord.READ_BLOCKING) ?: 0
        if (read <= 0) {
            for (i in 0 until buffer.capacity()) buffer.put(i, 0)
            Thread.sleep(10)
        }
        return System.nanoTime()
    }

    companion object { const val RATE = 48_000 }
}
