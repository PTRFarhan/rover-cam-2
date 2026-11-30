package com.steminist.rovercam.common

import android.content.Context
import com.google.firebase.database.DataSnapshot
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription

object Rtc {
    @Volatile private var inited = false

    fun init(ctx: Context) {
        synchronized(this) {
            if (!inited) {
                PeerConnectionFactory.initialize(
                    PeerConnectionFactory.InitializationOptions.builder(ctx.applicationContext)
                        .createInitializationOptions()
                )
                inited = true
            }
        }
    }

    fun iceServers(p: Prefs): List<PeerConnection.IceServer> {
        val list = mutableListOf(
            PeerConnection.IceServer.builder(
                listOf("stun:stun.l.google.com:19302", "stun:stun1.l.google.com:19302")
            ).createIceServer()
        )
        val urls = p.turnUrlEff().split(",").map { it.trim() }.filter { it.isNotEmpty() }
        if (urls.isNotEmpty()) {
            list += PeerConnection.IceServer.builder(urls)
                .setUsername(p.turnUserEff())
                .setPassword(p.turnPassEff())
                .createIceServer()
        }
        return list
    }

    fun config(p: Prefs): PeerConnection.RTCConfiguration =
        PeerConnection.RTCConfiguration(iceServers(p)).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
        }

    fun candToMap(c: IceCandidate): Map<String, Any> = mapOf(
        "candidate" to c.sdp,
        "sdpMid" to (c.sdpMid ?: "0"),
        "sdpMLineIndex" to c.sdpMLineIndex
    )

    fun snapToCand(s: DataSnapshot): IceCandidate? {
        val sdp = s.child("candidate").getValue(String::class.java) ?: return null
        if (sdp.isBlank()) return null
        val mid = s.child("sdpMid").getValue(String::class.java) ?: "0"
        val idx = s.child("sdpMLineIndex").getValue(Long::class.java)?.toInt() ?: 0
        return IceCandidate(mid, idx, sdp)
    }
}

/** Observer PeerConnection dengan implementasi kosong. */
open class PcObserver : PeerConnection.Observer {
    override fun onSignalingChange(state: PeerConnection.SignalingState?) {}
    override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {}
    override fun onIceConnectionReceivingChange(receiving: Boolean) {}
    override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {}
    override fun onIceCandidate(candidate: IceCandidate?) {}
    override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}
    override fun onAddStream(stream: MediaStream?) {}
    override fun onRemoveStream(stream: MediaStream?) {}
    override fun onDataChannel(dc: DataChannel?) {}
    override fun onRenegotiationNeeded() {}
    override fun onAddTrack(receiver: RtpReceiver?, streams: Array<out MediaStream>?) {}
}

class SdpAdapter(
    private val onCreate: (SessionDescription) -> Unit = {},
    private val onSet: () -> Unit = {},
    private val onFail: (String) -> Unit = {}
) : SdpObserver {
    override fun onCreateSuccess(sdp: SessionDescription?) { if (sdp != null) onCreate(sdp) }
    override fun onSetSuccess() = onSet()
    override fun onCreateFailure(error: String?) = onFail(error ?: "createOffer/Answer gagal")
    override fun onSetFailure(error: String?) = onFail(error ?: "setDescription gagal")
}
