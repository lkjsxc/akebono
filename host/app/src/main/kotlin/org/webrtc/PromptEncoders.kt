package org.webrtc

import android.media.MediaCodec
import android.media.MediaCodecInfo.CodecCapabilities
import android.media.MediaCodecInfo.CodecProfileLevel
import android.media.MediaCodecList
import android.media.MediaCrypto
import android.media.MediaFormat
import android.util.Log
import android.view.Surface

/**
 * The encoders WebRTC chooses, each asked to return every picture at once and H.264 in the best kind both ends know. WebRTC asks for neither, and offers
 * no way to: that is why this file stands in its package. [soft] puts Android's software H.264 encoder in place of a hardware one, to test this path on
 * an emulator. [again] is called from any thread when the newest picture should be sent once more.
 */
fun promptEncoders(egl: EglBase.Context, soft: Boolean, again: () -> Unit): VideoEncoderFactory {
    val stock = HardwareVideoEncoderFactory(egl, true, true)
    val avc = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.firstOrNull {
        it.isEncoder && (if (soft) it.name == "c2.android.avc.encoder" else it.isHardwareAccelerated) && it.supportedTypes.any { type -> type.equals("video/avc", true) }
    }
    val able = avc?.getCapabilitiesForType("video/avc")?.profileLevels?.map { it.profile }.orEmpty()
    // WebRTC knows of High only in encoders named OMX.Exynos, so every newer phone would send Baseline.
    val kinds = avcKinds.filter { (_, profile) -> profile == null || profile in able }
    val own = kinds.map { (id, _) -> VideoCodecInfo("H264", MediaCodecUtils.getCodecProperties(VideoCodecMimeType.H264, false) + ("profile-level-id" to id), listOf()) }
    return DefaultVideoEncoderFactory(object : VideoEncoderFactory {
        override fun getSupportedCodecs(): Array<VideoCodecInfo> {
            val others = if (soft) emptyList() else stock.supportedCodecs.toList()
            return (others.filter { it.name != "H264" } + if (soft || others.any { it.name == "H264" }) own else emptyList()).toTypedArray()
        }

        override fun createEncoder(info: VideoCodecInfo): VideoEncoder? {
            val h264 = info.name == "H264"
            if (soft && !h264) return null
            // The stock factory refuses the kinds it does not know. Which one it is matters only in Prompt.
            val plain = if (h264) VideoCodecInfo("H264", MediaCodecUtils.getCodecProperties(VideoCodecMimeType.H264, false), listOf()) else info
            val encoder = if (!soft) stock.createEncoder(plain) else
                HardwareVideoEncoder(MediaCodecWrapperFactoryImpl(), "c2.android.avc.encoder", VideoCodecMimeType.H264, CodecCapabilities.COLOR_FormatSurface,
                    CodecCapabilities.COLOR_FormatYUV420SemiPlanar, plain.params, 3600, 0, FramerateBitrateAdjuster(), egl as EglBase14.Context)
            val id = info.params["profile-level-id"].orEmpty().lowercase()
            val profile = if (h264) avcKinds.firstOrNull { it.first.take(4) == id.take(4) }?.second else null
            if (encoder !is HardwareVideoEncoder) return encoder
            runCatching {
                HardwareVideoEncoder::class.java.getDeclaredField("mediaCodecWrapperFactory").apply { isAccessible = true }
                    .set(encoder, MediaCodecWrapperFactory { Prompt(MediaCodecWrapperFactoryImpl().createByCodecName(it), profile) })
            }.onFailure { Log.w("akebono", "Encoder left as it is", it) }
            // A hardware encoder may work on two at once, or hold one until the next comes.
            return FreshEncoder.of(encoder, if (soft) 1 else 2, again)
        }
    })
}

/** H.264 as negotiated, and what the encoder is then asked for. A decoder for High 4:4:4 reads plain High. */
private val avcKinds = listOf(
    "640c1f" to CodecProfileLevel.AVCProfileHigh, "64001f" to CodecProfileLevel.AVCProfileHigh, "f4001f" to CodecProfileLevel.AVCProfileHigh,
    "4d001f" to CodecProfileLevel.AVCProfileMain, "42e01f" to null, "42001f" to null,
)

private class Prompt(private val codec: MediaCodecWrapper, private val profile: Int?) : MediaCodecWrapper by codec {
    override fun configure(format: MediaFormat, surface: Surface?, crypto: MediaCrypto?, flags: Int) {
        val asked = MediaFormat(format).apply {
            setInteger(MediaFormat.KEY_LATENCY, 1)
            setInteger(MediaFormat.KEY_PRIORITY, 0)
            setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
            if (profile != null) {
                setInteger(MediaFormat.KEY_PROFILE, profile)
                setInteger(MediaFormat.KEY_LEVEL, CodecProfileLevel.AVCLevel51) // Enough for 2772 by 1280 at 60.
            }
        }
        try {
            codec.configure(asked, surface, crypto, flags)
            Log.i("akebono", "Encoder takes prompt settings, profile $profile")
        } catch (e: RuntimeException) {
            // Some encoder may refuse one of them. It still works as WebRTC sets it up.
            Log.w("akebono", "Encoder refuses prompt settings", e)
            val inner = codec.javaClass.getDeclaredField("mediaCodec").apply { isAccessible = true }.get(codec) as MediaCodec
            inner.reset()
            codec.configure(format, surface, crypto, flags)
        }
    }
}
