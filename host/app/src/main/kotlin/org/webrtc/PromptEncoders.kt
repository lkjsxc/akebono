package org.webrtc

import android.media.MediaCodec
import android.media.MediaCodecInfo.CodecCapabilities
import android.media.MediaCodecInfo.CodecProfileLevel
import android.media.MediaCrypto
import android.media.MediaFormat
import android.util.Log
import android.view.Surface

/**
 * The encoders WebRTC chooses, each asked to return every picture at once. WebRTC does not ask, and offers no way to: that is why this file
 * stands in its package. [soft] puts Android's software H.264 encoder in place of a hardware one, to test this path on an emulator.
 */
fun promptEncoders(egl: EglBase.Context, soft: Boolean): VideoEncoderFactory {
    val stock = HardwareVideoEncoderFactory(egl, true, true)
    return DefaultVideoEncoderFactory(object : VideoEncoderFactory {
        override fun getSupportedCodecs() =
            if (soft) arrayOf(VideoCodecInfo("H264", MediaCodecUtils.getCodecProperties(VideoCodecMimeType.H264, false), listOf())) else stock.supportedCodecs

        override fun createEncoder(info: VideoCodecInfo): VideoEncoder? {
            val encoder = if (!soft) stock.createEncoder(info) else if (info.name != "H264") null else
                HardwareVideoEncoder(MediaCodecWrapperFactoryImpl(), "c2.android.avc.encoder", VideoCodecMimeType.H264, CodecCapabilities.COLOR_FormatSurface,
                    CodecCapabilities.COLOR_FormatYUV420SemiPlanar, info.params, 3600, 0, FramerateBitrateAdjuster(), egl as EglBase14.Context)
            if (encoder is HardwareVideoEncoder) runCatching {
                HardwareVideoEncoder::class.java.getDeclaredField("mediaCodecWrapperFactory").apply { isAccessible = true }
                    .set(encoder, MediaCodecWrapperFactory { Prompt(MediaCodecWrapperFactoryImpl().createByCodecName(it)) })
            }.onFailure { Log.w("akebono", "Encoder left as it is", it) }
            return encoder
        }
    })
}

private class Prompt(private val codec: MediaCodecWrapper) : MediaCodecWrapper by codec {
    override fun configure(format: MediaFormat, surface: Surface?, crypto: MediaCrypto?, flags: Int) {
        val asked = MediaFormat(format).apply {
            setInteger(MediaFormat.KEY_LATENCY, 1)
            setInteger(MediaFormat.KEY_PRIORITY, 0)
            setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
            // WebRTC names level 3 for H.264 High, which ends at 720 by 480.
            if (containsKey(MediaFormat.KEY_LEVEL)) setInteger(MediaFormat.KEY_LEVEL, CodecProfileLevel.AVCLevel51)
        }
        try {
            codec.configure(asked, surface, crypto, flags)
            Log.i("akebono", "Encoder takes prompt settings")
        } catch (e: RuntimeException) {
            // Some encoder may refuse one of them. It still works as WebRTC sets it up.
            Log.w("akebono", "Encoder refuses prompt settings", e)
            val inner = codec.javaClass.getDeclaredField("mediaCodec").apply { isAccessible = true }.get(codec) as MediaCodec
            inner.reset()
            codec.configure(format, surface, crypto, flags)
        }
    }
}
