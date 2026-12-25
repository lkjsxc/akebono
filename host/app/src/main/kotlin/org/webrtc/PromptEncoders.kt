package org.webrtc

import android.media.MediaCodec
import android.media.MediaCodecInfo.CodecCapabilities
import android.media.MediaCodecInfo.CodecProfileLevel
import android.media.MediaCodecList
import android.media.MediaCrypto
import android.media.MediaFormat
import android.opengl.GLES20
import android.util.Log
import android.view.Surface
import com.lkjsxc.akebono.media.Late
import com.lkjsxc.akebono.media.Order
import com.lkjsxc.akebono.media.Waits

/**
 * The encoders WebRTC chooses, each asked to return every picture at once and H.264 in the best kind both ends know. WebRTC asks for neither, and offers
 * no way to: that is why this file stands in its package. [soft] names the codecs for which Android's software encoder takes the place of a hardware one,
 * to test this path on an emulator, and [late] makes its drawing late there.
 * [plain] says whether the encoder has to do without pictures that refer to later ones, and [disorder] is told when one sends such pictures anyway.
 */
fun promptEncoders(egl: EglBase.Context, soft: List<String>, late: Late?, between: Int, plain: () -> Boolean, disorder: () -> Unit): VideoEncoderFactory {
    val stock = HardwareVideoEncoderFactory(egl, true, true)
    val avc = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.firstOrNull {
        it.isEncoder && (if (soft.isNotEmpty()) it.name == "c2.android.avc.encoder" else it.isHardwareAccelerated) && it.supportedTypes.any { type -> type.equals("video/avc", true) }
    }
    val able = avc?.getCapabilitiesForType("video/avc")?.profileLevels?.map { it.profile }.orEmpty()
    // WebRTC knows of High only in encoders named OMX.Exynos, so every newer phone would send Baseline.
    val kinds = avcKinds.filter { (_, profile) -> profile == null || profile in able }
    val own = kinds.map { (id, _) -> VideoCodecInfo("H264", MediaCodecUtils.getCodecProperties(VideoCodecMimeType.H264, false) + ("profile-level-id" to id), listOf()) }
    return DefaultVideoEncoderFactory(object : VideoEncoderFactory {
        override fun getSupportedCodecs(): Array<VideoCodecInfo> {
            val all = if (soft.isEmpty()) stock.supportedCodecs.toList() else soft.map { VideoCodecInfo(it, mapOf(), listOf()) }
            return (all.filter { it.name != "H264" } + if (all.any { it.name == "H264" }) own else emptyList()).toTypedArray()
        }

        override fun createEncoder(info: VideoCodecInfo): VideoEncoder? {
            val h264 = info.name == "H264"
            if (soft.isNotEmpty() && info.name !in soft) return null
            // The stock factory refuses the kinds it does not know. Which one it is matters only in Prompt.
            val known = if (h264) VideoCodecInfo("H264", MediaCodecUtils.getCodecProperties(VideoCodecMimeType.H264, false), listOf()) else info
            val encoder = if (soft.isEmpty()) stock.createEncoder(known) else
                HardwareVideoEncoder(MediaCodecWrapperFactoryImpl(), if (h264) "c2.android.avc.encoder" else "c2.android.hevc.encoder", VideoCodecMimeType.valueOf(info.name), CodecCapabilities.COLOR_FormatSurface,
                    CodecCapabilities.COLOR_FormatYUV420SemiPlanar, known.params, 3600, 0, FramerateBitrateAdjuster(), egl as EglBase14.Context)
            val id = info.params["profile-level-id"].orEmpty().lowercase()
            val profile = when {
                !h264 -> null
                // By name: left to itself an encoder may take Main, which has pictures that refer to later ones.
                plain() -> CodecProfileLevel.AVCProfileBaseline
                else -> avcKinds.firstOrNull { it.first.take(4) == id.take(4) }?.second
            }
            if (encoder !is HardwareVideoEncoder) return encoder
            runCatching {
                HardwareVideoEncoder::class.java.getDeclaredField("mediaCodecWrapperFactory").apply { isAccessible = true }
                    .set(encoder, MediaCodecWrapperFactory { Prompt(MediaCodecWrapperFactoryImpl().createByCodecName(it), profile, if (plain()) 0 else between, disorder) })
            }.onFailure { Log.w("akebono", "Encoder left as it is", it) }
            return Settled(encoder, late)
        }
    })
}

/** H.264 as negotiated, and what the encoder is then asked for. A decoder for High 4:4:4 reads plain High. */
private val avcKinds = listOf(
    "640c1f" to CodecProfileLevel.AVCProfileHigh, "64001f" to CodecProfileLevel.AVCProfileHigh, "f4001f" to CodecProfileLevel.AVCProfileHigh,
    "4d001f" to CodecProfileLevel.AVCProfileMain, "42e01f" to null, "42001f" to null,
)

/**
 * Keeps a picture of the screen until the graphics chip has read it. WebRTC gives it back as soon as the drawing for the encoder is ordered, and Android
 * may then paint the next picture into the same memory. With the chip busy, as in a game, the encoder so got a later picture in the place of an earlier
 * one, and then the one between: the viewer saw the game jump back for an instant.
 */
private class Settled(private val encoder: VideoEncoder, private val late: Late?) : VideoEncoder by encoder {
    override fun encode(frame: VideoFrame, info: VideoEncoder.EncodeInfo): VideoCodecStatus {
        late?.before()
        val status = encoder.encode(frame, info)
        if (frame.buffer is VideoFrame.TextureBuffer) {
            // The encoder's graphics context is the current one on this thread.
            val drawn = System.nanoTime()
            GLES20.glFinish()
            Waits.read.add((System.nanoTime() - drawn) / 1e6)
        }
        late?.after()
        return status
    }
    // Kotlin does not hand on what a Java interface already answers by itself.
    override fun createNative(environment: Long) = encoder.createNative(environment)
    override fun isHardwareEncoder() = encoder.isHardwareEncoder
    override fun setRates(rates: VideoEncoder.RateControlParameters): VideoCodecStatus = encoder.setRates(rates)
    override fun getResolutionBitrateLimits(): Array<VideoEncoder.ResolutionBitrateLimits> = encoder.resolutionBitrateLimits
    override fun getEncoderInfo(): VideoEncoder.EncoderInfo = encoder.encoderInfo
}

private class Prompt(private val codec: MediaCodecWrapper, private val profile: Int?, private val between: Int, private val disorder: () -> Unit) : MediaCodecWrapper by codec {
    private val order = Order()

    /** WebRTC gives each picture out of the encoder the time of the next one that went in. That holds only while the encoder keeps their order. */
    override fun dequeueOutputBuffer(info: MediaCodec.BufferInfo, timeoutUs: Long): Int = codec.dequeueOutputBuffer(info, timeoutUs).also {
        if (it >= 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && order.breaks(info.presentationTimeUs)) disorder()
    }

    override fun configure(format: MediaFormat, surface: Surface?, crypto: MediaCrypto?, flags: Int) {
        val asked = MediaFormat(format).apply {
            setInteger(MediaFormat.KEY_LATENCY, 1)
            setInteger(MediaFormat.KEY_PRIORITY, 0)
            setInteger(MediaFormat.KEY_MAX_B_FRAMES, between)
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
