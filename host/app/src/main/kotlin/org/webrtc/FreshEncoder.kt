package org.webrtc

import java.util.concurrent.BlockingDeque

/**
 * An encoder that takes a picture only while fewer than [most] are inside it. WebRTC lets in three, and with an encoder that is slower than the screen each
 * of them waits for those before it: the whole encoding time is added to the delay again and again, for no more pictures. A picture that is turned away is
 * asked for [again] once there is room, or the last one before the screen stands still would never be sent.
 */
class FreshEncoder private constructor(
    private val inner: HardwareVideoEncoder,
    private val inside: BlockingDeque<*>,
    private var most: Int,
    private val again: () -> Unit,
) : VideoEncoder {
    @Volatile private var missed = false
    private var entered = 0L

    override fun initEncode(settings: VideoEncoder.Settings, callback: VideoEncoder.Callback): VideoCodecStatus {
        missed = false
        return inner.initEncode(settings) { image, info ->
            callback.onEncodedFrame(image, info)
            if (missed) { missed = false; again() }
        }
    }

    override fun encode(frame: VideoFrame, info: VideoEncoder.EncodeInfo): VideoCodecStatus {
        val key = info.frameTypes.any { it == EncodedImage.FrameType.VideoFrameKey }
        val now = System.nanoTime()
        if (!key && inside.size >= most) {
            // Said before looking again: if one leaves in between, it goes in now, and otherwise the one that leaves later sees this.
            missed = true
            if (inside.size >= most) {
                if (now - entered < 500_000_000) return VideoCodecStatus.NO_OUTPUT
                // The encoder dropped one without a word, and WebRTC counts it for good. One more may go in, up to WebRTC's own limit.
                most++
            }
        }
        entered = now
        missed = false // This one is newer.
        return inner.encode(frame, info)
    }

    override fun release(): VideoCodecStatus = inner.release()
    override fun setRateAllocation(allocation: VideoEncoder.BitrateAllocation, framerate: Int): VideoCodecStatus = inner.setRateAllocation(allocation, framerate)
    override fun getScalingSettings(): VideoEncoder.ScalingSettings = inner.scalingSettings
    override fun getImplementationName(): String = inner.implementationName
    // Kotlin's "by" would leave these three at what the interface says.
    override fun isHardwareEncoder() = inner.isHardwareEncoder
    override fun setRates(rates: VideoEncoder.RateControlParameters): VideoCodecStatus = inner.setRates(rates)
    override fun getResolutionBitrateLimits(): Array<VideoEncoder.ResolutionBitrateLimits> = inner.resolutionBitrateLimits
    override fun getEncoderInfo(): VideoEncoder.EncoderInfo = inner.encoderInfo

    companion object {
        /** [encoder] itself when this WebRTC keeps its list of pictures elsewhere. */
        fun of(encoder: VideoEncoder, most: Int, again: () -> Unit): VideoEncoder = runCatching {
            val list = HardwareVideoEncoder::class.java.getDeclaredField("outputBuilders").apply { isAccessible = true }.get(encoder) as BlockingDeque<*>
            FreshEncoder(encoder as HardwareVideoEncoder, list, most, again)
        }.getOrDefault(encoder)
    }
}
