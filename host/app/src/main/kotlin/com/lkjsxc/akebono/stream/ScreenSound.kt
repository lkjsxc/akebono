package com.lkjsxc.akebono.stream

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import com.lkjsxc.akebono.moonlight.Sound

/** What the device is playing, for Moonlight. The microphone is never opened. */
class ScreenSound(private val projection: () -> MediaProjection?) : Sound {
    private var record: AudioRecord? = null

    @SuppressLint("MissingPermission") // Without RECORD_AUDIO this throws and the stream continues silently.
    override fun start() {
        val config = AudioPlaybackCaptureConfiguration.Builder(projection() ?: return)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA).addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN).build()
        val format = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(48_000).setChannelMask(AudioFormat.CHANNEL_IN_STEREO).build()
        record = runCatching {
            AudioRecord.Builder().setAudioFormat(format).setBufferSizeInBytes(48 * 40 * 4)
                .setAudioPlaybackCaptureConfig(config).build().also { it.startRecording() }
        }.onFailure { android.util.Log.w("akebono", "No playback sound for Moonlight", it) }.getOrNull()
    }

    override fun read(into: ShortArray): Boolean {
        var done = 0
        while (done < into.size) {
            val got = record?.read(into, done, into.size - done, AudioRecord.READ_BLOCKING) ?: return false
            if (got <= 0) return false
            done += got
        }
        return true
    }

    override fun stop() {
        record?.runCatching { stop() }
        record?.release()
        record = null
    }
}
