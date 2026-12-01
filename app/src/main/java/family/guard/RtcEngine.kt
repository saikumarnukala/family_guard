package family.guard

import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjection
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import org.webrtc.*

class RtcEngine(private val context: Context, private val repository: GuardRepository) {
    val egl: EglBase = EglBase.create()
    private val factory: PeerConnectionFactory
    private var peer: PeerConnection? = null
    private var capturer: VideoCapturer? = null
    private var texture: SurfaceTextureHelper? = null
    private var videoSource: VideoSource? = null
    private var audioSource: AudioSource? = null
    private var localVideo: VideoTrack? = null
    private var audioTrack: AudioTrack? = null
    private var sessionId: String? = null
    private var startJob: Job? = null
    private var connectionDeadline: Job? = null
    private val queuedSignals = mutableListOf<JSONObject>()
    private val candidates = mutableListOf<IceCandidate>()
    private var remoteReady = false
    private val mutableVideo = MutableStateFlow<VideoTrack?>(null)
    val video = mutableVideo.asStateFlow()
    private val mutableStatus = MutableStateFlow("Ready")
    val status = mutableStatus.asStateFlow()
    init {
        PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(context).createInitializationOptions())
        factory = PeerConnectionFactory.builder()
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(egl.eglBaseContext, true, true))
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(egl.eglBaseContext)).createPeerConnectionFactory()
    }
    fun startReceiver(id: String) = start(id, null, null)
    fun startChild(id: String, kind: String, projection: Intent?) = start(id, kind, projection)
    private fun start(id: String, kind: String?, projection: Intent?) {
        stop(); sessionId = id; mutableStatus.value = "Connecting securely…"
        connectionDeadline = repository.scope.launch {
            delay(30_000)
            if (sessionId == id) failed(id, "Media connection timed out. Check the network and TURN relay configuration.")
        }
        startJob = repository.scope.launch {
            try {
                val iceConfiguration = repository.ice()
                val servers = iceConfiguration.servers
                if (sessionId != id) return@launch
                val ice = (0 until servers.length()).map { index ->
                    val value = servers.getJSONObject(index)
                    val urls = value.getJSONArray("urls")
                    PeerConnection.IceServer.builder((0 until urls.length()).map { urls.getString(it) })
                        .setUsername(value.optString("username")).setPassword(value.optString("credential")).createIceServer()
                }
                val config = PeerConnection.RTCConfiguration(ice).apply {
                    iceTransportsType = if (iceConfiguration.relayOnly) PeerConnection.IceTransportsType.RELAY else PeerConnection.IceTransportsType.ALL
                    sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
                    continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
                }
                peer = factory.createPeerConnection(config, observer(id)) ?: error("Could not create a media connection")
                if (kind != null) {
                    if (kind == "microphone") {
                        audioSource = factory.createAudioSource(MediaConstraints())
                        audioTrack = factory.createAudioTrack("child-audio", audioSource)
                        peer!!.addTrack(audioTrack, listOf("familyguard"))
                    } else {
                        capturer = if (kind == "screen") {
                            requireNotNull(projection) { "Screen capture permission is required" }
                            ScreenCapturerAndroid(projection, object : MediaProjection.Callback() {
                                override fun onStop() { repository.scope.launch { if (sessionId == id) repository.stopSharing() } }
                            })
                        } else {
                            val enumerator: CameraEnumerator = if (Camera2Enumerator.isSupported(context)) Camera2Enumerator(context) else Camera1Enumerator(true)
                            val camera = enumerator.deviceNames.firstOrNull { enumerator.isFrontFacing(it) }
                                ?: enumerator.deviceNames.firstOrNull() ?: error("No camera is available")
                            enumerator.createCapturer(camera, null) ?: error("Camera is unavailable")
                        }
                        videoSource = factory.createVideoSource(kind == "screen")
                        texture = SurfaceTextureHelper.create("FamilyGuardCapture", egl.eglBaseContext)
                        capturer!!.initialize(texture, context, videoSource!!.capturerObserver)
                        localVideo = factory.createVideoTrack("child-video", videoSource)
                        mutableVideo.value = localVideo
                        peer!!.addTrack(localVideo, listOf("familyguard"))
                        capturer!!.startCapture(720, 1280, 15)
                    }
                    offer(id)
                }
                queuedSignals.toList().also { queuedSignals.clear() }.forEach(::receive)
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { failed(id, e.message ?: "Could not start media") }
        }
    }
    private fun observer(id: String) = object : PeerConnection.Observer {
        override fun onSignalingChange(state: PeerConnection.SignalingState) {}
        override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {
            repository.scope.launch {
                if (sessionId != id) return@launch
                when (state) {
                    PeerConnection.IceConnectionState.CONNECTED, PeerConnection.IceConnectionState.COMPLETED -> {
                        connectionDeadline?.cancel(); connectionDeadline = null
                        mutableStatus.value = "Live • encrypted connection"
                    }
                    PeerConnection.IceConnectionState.FAILED -> failed(id, "Media connection failed. Configure a TURN relay for different networks.")
                    PeerConnection.IceConnectionState.DISCONNECTED -> failed(id, "Media connection was interrupted. Sharing stopped.")
                    else -> Unit
                }
            }
        }
        override fun onIceConnectionReceivingChange(receiving: Boolean) {}
        override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) {}
        override fun onIceCandidate(candidate: IceCandidate) {
            repository.scope.launch {
                if (sessionId == id) repository.signal(id, JSONObject().put("type", "candidate").put("candidate", candidate.sdp)
                    .put("sdpMid", candidate.sdpMid ?: "0").put("sdpMLineIndex", candidate.sdpMLineIndex))
            }
        }
        override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>) {}
        override fun onAddStream(stream: MediaStream) {}
        override fun onRemoveStream(stream: MediaStream) {}
        override fun onDataChannel(channel: DataChannel) {}
        override fun onRenegotiationNeeded() {}
        override fun onAddTrack(receiver: RtpReceiver, streams: Array<out MediaStream>) {
            repository.scope.launch {
                if (sessionId == id) (receiver.track() as? VideoTrack)?.let { mutableVideo.value = it }
            }
        }
    }
    private fun offer(id: String) {
        val connection = peer ?: return
        connection.createOffer(sdpObserver(id, created = { description ->
            connection.setLocalDescription(sdpObserver(id, set = {
                repository.signal(id, JSONObject().put("type", "offer").put("sdp", description.description))
            }), description)
        }), MediaConstraints())
    }
    fun receive(signal: JSONObject) {
        if (sessionId == null) return
        val connection = peer
        if (connection == null) { queuedSignals.add(signal); return }
        val id = sessionId ?: return
        when (signal.getString("type")) {
            "candidate" -> {
                val candidate = IceCandidate(signal.getString("sdpMid"), signal.getInt("sdpMLineIndex"), signal.getString("candidate"))
                if (remoteReady) connection.addIceCandidate(candidate) else candidates.add(candidate)
            }
            "offer", "answer" -> {
                val offer = signal.getString("type") == "offer"
                val description = SessionDescription(if (offer) SessionDescription.Type.OFFER else SessionDescription.Type.ANSWER, signal.getString("sdp"))
                connection.setRemoteDescription(sdpObserver(id, set = {
                    remoteReady = true; candidates.forEach { connection.addIceCandidate(it) }; candidates.clear()
                    if (offer) connection.createAnswer(sdpObserver(id, created = { answer ->
                        connection.setLocalDescription(sdpObserver(id, set = {
                            repository.signal(id, JSONObject().put("type", "answer").put("sdp", answer.description))
                        }), answer)
                    }), MediaConstraints())
                }), description)
            }
        }
    }
    private fun sdpObserver(id: String, created: (SessionDescription) -> Unit = {}, set: () -> Unit = {}) = object : SdpObserver {
        override fun onCreateSuccess(description: SessionDescription) { repository.scope.launch { if (sessionId == id) created(description) } }
        override fun onSetSuccess() { repository.scope.launch { if (sessionId == id) set() } }
        override fun onCreateFailure(error: String) { repository.scope.launch { failed(id, error) } }
        override fun onSetFailure(error: String) { repository.scope.launch { failed(id, error) } }
    }
    private fun failed(id: String, message: String) {
        if (sessionId != id) return
        repository.stopSharing(); repository.notice(message)
    }
    fun switchCamera() { (capturer as? CameraVideoCapturer)?.switchCamera(null) }
    fun stop() {
        sessionId = null; startJob?.cancel(); startJob = null
        connectionDeadline?.cancel(); connectionDeadline = null
        mutableVideo.value = null; mutableStatus.value = "Ready"
        queuedSignals.clear(); candidates.clear(); remoteReady = false
        runCatching { capturer?.stopCapture() }
        capturer?.dispose(); capturer = null
        peer?.close(); peer?.dispose(); peer = null
        localVideo?.dispose(); localVideo = null
        audioTrack?.dispose(); audioTrack = null
        videoSource?.dispose(); videoSource = null
        audioSource?.dispose(); audioSource = null
        texture?.dispose(); texture = null
    }
}
