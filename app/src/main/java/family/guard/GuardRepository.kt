package family.guard

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.net.URI
import java.util.concurrent.TimeUnit

class GuardRepository(context: Context) {
    private val store = DeviceStore(context)
    private val client = OkHttpClient.Builder().connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS).pingInterval(15, TimeUnit.SECONDS).build()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutable = MutableStateFlow(GuardState(registered = store.token.isNotEmpty(),
        server = store.server, role = store.role, name = store.name, autoReconnect = store.autoReconnect))
    val state = mutable.asStateFlow()
    private var socket: WebSocket? = null
    private var retryJob: Job? = null
    private val recovery = ConnectionRecovery()
    var appVisible: Boolean = false
        private set
    var onSignal: (JSONObject) -> Unit = {}
    var onParentSession: (String) -> Unit = {}
    var onSessionEnd: () -> Unit = {}

    private suspend fun api(path: String, method: String = "GET", data: JSONObject? = null,
        server: String = store.server, token: String = store.token): JSONObject = withContext(Dispatchers.IO) {
        val builder = Request.Builder().url(server + path)
        if (token.isNotBlank()) builder.header("Authorization", "Bearer $token")
        val body = if (method == "GET") null else (data ?: JSONObject()).toString().toRequestBody("application/json".toMediaType())
        client.newCall(builder.method(method, body).build()).execute().use { response ->
            val value = runCatching { JSONObject(response.body?.string() ?: "{}") }.getOrDefault(JSONObject())
            check(response.isSuccessful) { value.optString("error", "Server returned ${response.code}") }
            value
        }
    }
    private fun action(block: suspend () -> Unit) {
        if (state.value.busy) return
        scope.launch {
            mutable.update { it.copy(busy = true) }
            try { block() } catch (e: Exception) { notice(e.message ?: "Request failed") }
            finally { mutable.update { it.copy(busy = false) } }
        }
    }
    fun register(server: String, role: String, name: String, enrollmentCode: String = "") = action {
        val base = server.trim().trimEnd('/')
        val uri = URI(base)
        require(uri.host != null && uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null &&
            uri.path.isNullOrEmpty() && (uri.scheme == "https" || (BuildConfig.DEBUG && uri.scheme == "http"))) {
            "Enter an HTTPS server address with no path. Debug builds also allow HTTP for local testing."
        }
        require(name.trim().isNotEmpty()) { "Give this phone a name" }
        val result = api("/api/register", "POST", JSONObject().put("role", role).put("name", name.trim())
            .put("enrollmentCode", enrollmentCode.trim()), base, "")
        store.server = base; store.role = role; store.name = name.trim(); store.token = result.getString("token")
        store.autoReconnect = true
        mutable.value = GuardState(registered = true, server = base, role = role, name = name.trim())
        connect()
    }
    fun onAppVisibilityChanged(visible: Boolean) {
        appVisible = visible
        if (visible) {
            if (state.value.autoReconnect && !recovery.blocked && retryJob?.isActive != true) openSocket()
        } else {
            retryJob?.cancel(); retryJob = null
            mutable.update { it.copy(retryAt = 0) }
        }
    }
    fun setAutoReconnect(enabled: Boolean) {
        store.autoReconnect = enabled
        mutable.update { it.copy(autoReconnect = enabled) }
        if (enabled) connect()
        else {
            retryJob?.cancel(); retryJob = null
            mutable.update { it.copy(retryAt = 0, connectionMessage = if (!it.connected && !it.connecting) "Automatic reconnect is off. Tap Connect when you’re ready." else it.connectionMessage) }
        }
    }
    fun pauseConnection() {
        setAutoReconnect(false)
        disconnect()
        mutable.update { it.copy(connectionMessage = "Connection paused. No requests will be received until you reconnect.") }
    }
    fun connect() {
        retryJob?.cancel(); retryJob = null
        recovery.manualRetry()
        mutable.update { it.copy(retryAt = 0) }
        openSocket()
    }
    private fun openSocket() {
        if (!state.value.registered || !appVisible || socket != null) return
        mutable.update { it.copy(connecting = true, retryAt = 0, connectionMessage = "Connecting to your family…") }
        val url = store.server.replaceFirst("https://", "wss://").replaceFirst("http://", "ws://") + "/socket"
        socket = client.newWebSocket(Request.Builder().url(url).header("Authorization", "Bearer ${store.token}").build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                scope.launch {
                    if (socket === webSocket) mutable.update { it.copy(connected = true, connecting = false, retryAt = 0, connectionMessage = null) }
                }
            }
            override fun onMessage(webSocket: WebSocket, text: String) {
                scope.launch { if (socket === webSocket) runCatching { event(JSONObject(text)) }.onFailure { notice("Invalid server response") } }
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                scope.launch {
                    if (socket === webSocket) {
                        val unauthorized = response?.code == 401 || response?.code == 403
                        connectionLost(if (unauthorized) "This device’s registration was rejected. Check your family setup before trying again."
                            else "Connection lost. Live sharing has stopped.", unauthorized)
                    }
                }
            }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(code, reason) }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                scope.launch {
                    if (socket === webSocket) {
                        val replaced = reason == "Connection replaced" || reason == "Device removed"
                        connectionLost(if (replaced) "Connection ended: $reason. Automatic retries are paused." else "Connection ended. Live sharing has stopped.", replaced)
                    }
                }
            }
        })
    }
    private fun connectionLost(message: String, blocked: Boolean) {
        disconnected(null)
        if (blocked) recovery.stopRetrying()
        mutable.update { it.copy(connectionMessage = message) }
        scheduleReconnect()
    }
    private fun scheduleReconnect() {
        if (retryJob?.isActive == true || socket != null) return
        val delayMs = recovery.nextDelay(state.value.registered, appVisible, state.value.autoReconnect) ?: return
        mutable.update { it.copy(retryAt = System.currentTimeMillis() + delayMs) }
        retryJob = scope.launch {
            delay(delayMs)
            retryJob = null
            if (appVisible && state.value.autoReconnect && !recovery.blocked) openSocket()
            else mutable.update { it.copy(retryAt = 0) }
        }
    }
    private fun disconnected(message: String?) {
        socket = null
        mutable.update { it.copy(connected = false, connecting = false, live = null, request = null,
            report = null, retryAt = 0, peer = it.peer?.copy(online = false), notice = message ?: it.notice) }
        onSessionEnd()
    }
    fun disconnect() {
        retryJob?.cancel(); retryJob = null
        val old = socket; socket = null
        old?.close(1000, "App paused")
        disconnected(null)
    }
    fun send(message: JSONObject): Boolean {
        if (!state.value.connected || socket?.send(message.toString()) != true) {
            notice("Not connected yet. Keep FamilyGuard open and check the connection status."); return false
        }
        return true
    }
    private fun event(event: JSONObject) {
        when (event.optString("type")) {
            "state" -> {
                recovery.connected()
                val peer = event.optJSONObject("peer")?.device()
                mutable.update { it.copy(peer = peer, report = event.optJSONObject("telemetry")?.report(),
                    invite = if (peer != null) null else it.invite,
                    request = if (peer?.online == true) it.request else null) }
            }
            "telemetry" -> mutable.update { it.copy(report = event.getJSONObject("data").report()) }
            "session_requested" -> mutable.update { it.copy(live = LiveSession(event.getString("sessionId"), event.getString("kind"), event.getLong("expiresAt"))) }
            "session_accepted" -> {
                val live = LiveSession(event.getString("sessionId"), event.getString("kind"), event.getLong("expiresAt"), true)
                mutable.update { it.copy(live = live) }
                if (state.value.role == "parent") onParentSession(live.id)
            }
            "session_ended" -> if (state.value.live?.id == event.optString("sessionId")) {
                mutable.update { it.copy(live = null, notice = event.optString("reason", "Sharing ended")) }; onSessionEnd()
            }
            "signal" -> if (state.value.live?.id == event.optString("sessionId")) onSignal(event.getJSONObject("signal"))
            "command" -> mutable.update { it.copy(request = ChildRequest(event.getString("commandId"), event.getString("command"), event.optInt("minutes", 25))) }
            "command_expired" -> if (state.value.request?.id == event.optString("commandId")) mutable.update { it.copy(request = null) }
            "sos" -> mutable.update { it.copy(sos = "${event.optString("name")}: I need help. Please contact me now.") }
            "notice", "error" -> notice(event.optString("message"))
        }
    }
    fun createInvite() = action {
        val result = api("/api/invite", "POST")
        mutable.update { it.copy(invite = result.getString("code"), inviteExpires = result.getLong("expiresAt")) }
    }
    fun pair(code: String) = action { event(api("/api/pair", "POST", JSONObject().put("code", code.trim()))) }
    fun unpair() = action { event(api("/api/unpair", "POST")); stopSharing() }
    fun removeDevice() = action {
        api("/api/me", "DELETE"); disconnect(); store.clear(); mutable.value = GuardState()
    }
    fun requestShare(kind: String) { send(JSONObject().put("type", "request_session").put("kind", kind)) }
    fun respondShare(id: String, accept: Boolean) = send(JSONObject().put("type", "session_response").put("sessionId", id).put("accept", accept))
    fun signal(id: String, data: JSONObject) { send(JSONObject().put("type", "signal").put("sessionId", id).put("signal", data)) }
    fun stopSharing() {
        state.value.live?.let { send(JSONObject().put("type", "stop_session").put("sessionId", it.id)) }
        mutable.update { it.copy(live = null) }; onSessionEnd()
    }
    fun command(kind: String, minutes: Int = 25) { send(JSONObject().put("type", "command").put("command", kind).put("minutes", minutes)) }
    fun respondCommand(request: ChildRequest, accept: Boolean) {
        send(JSONObject().put("type", "command_response").put("commandId", request.id).put("accept", accept))
        mutable.update { it.copy(request = null, focusUntil = if (accept && request.command == "focus")
            System.currentTimeMillis() + request.minutes * 60_000L else it.focusUntil) }
    }
    fun endFocus() { mutable.update { it.copy(focusUntil = 0) } }
    fun report(data: JSONObject) = send(JSONObject().put("type", "telemetry").put("data", data))
    fun sos() { send(JSONObject().put("type", "sos")) }
    fun dismissSos() { mutable.update { it.copy(sos = null) } }
    fun notice(message: String?) { mutable.update { it.copy(notice = message) } }
    suspend fun ice(): IceConfiguration {
        val result = api("/api/ice")
        mutable.update { it.copy(relayConfigured = result.optBoolean("relayConfigured")) }
        return IceConfiguration(result.getJSONArray("iceServers"), result.optString("iceTransportPolicy") == "relay")
    }
}
