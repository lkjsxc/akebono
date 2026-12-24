package com.lkjsxc.akebono

import com.lkjsxc.akebono.media.Codecs
import org.junit.Assert.assertEquals
import org.junit.Test

class CodecsTest {
    private val offer = listOf(
        "v=0", "m=audio 9 UDP/TLS/RTP/SAVPF 111", "a=rtpmap:111 opus/48000/2",
        "m=video 9 UDP/TLS/RTP/SAVPF 96 97 103 104 45 107", "a=rtpmap:96 VP8/90000", "a=rtpmap:97 rtx/90000",
        "a=rtpmap:103 H264/90000", "a=rtpmap:104 rtx/90000", "a=rtpmap:45 AV1/90000", "a=rtpmap:107 H264/90000",
        "m=application 9 UDP/DTLS/SCTP webrtc-datachannel", "",
    ).joinToString("\r\n")

    private fun video(sdp: String) = sdp.lines().single { it.startsWith("m=video") }.substringAfter("SAVPF ")

    @Test fun hardwareComesFirst() = assertEquals("103 107 45 96 97 104", video(Codecs.prefer(offer, listOf("AV1", "H264"))))

    @Test fun h265ComesBeforeH264WhereBothKnowIt() =
        assertEquals("45 103 96 97 104 107", video(Codecs.prefer(offer.replace("45 AV1", "45 H265").replace("107 H264", "107 VP9"), listOf("H264", "H265"))))

    @Test fun nothingElseChanges() = assertEquals(offer, Codecs.prefer(offer, listOf("H264")).replace("103 107 96 97 104 45", "96 97 103 104 45 107"))

    @Test fun withoutHardwareTheOfferStands() {
        assertEquals(offer, Codecs.prefer(offer, emptyList()))
        assertEquals(offer, Codecs.prefer(offer, listOf("H265")))
    }

    /** What Chromium offers without a hardware decoder. */
    @Test fun theBestKindOfH264ComesFirst() {
        val kinds = listOf("1;profile-level-id=42001f", "0;profile-level-id=42001f", "1;profile-level-id=42e01f", "1;profile-level-id=4d001f", "0;profile-level-id=f4001f", "1;profile-level-id=f4001f")
        val offer = (listOf("m=video 9 UDP/TLS/RTP/SAVPF 96 1 2 3 4 5 6", "a=rtpmap:96 VP8/90000") + kinds.flatMapIndexed { i, kind ->
            listOf("a=rtpmap:${i + 1} H264/90000", "a=fmtp:${i + 1} level-asymmetry-allowed=1;packetization-mode=$kind")
        }).joinToString("\r\n")
        assertEquals("6 4 3 1 5 2 96", video(Codecs.prefer(offer, listOf("H264"))))
    }
}
