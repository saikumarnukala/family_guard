package family.guard

import org.json.JSONObject

data class Device(val id: String, val name: String, val role: String, val online: Boolean)
data class LiveSession(val id: String, val kind: String, val expiresAt: Long, val accepted: Boolean = false)
data class ChildRequest(val id: String, val command: String, val minutes: Int)
data class Usage(val name: String, val minutes: Int)
data class IceConfiguration(val servers: org.json.JSONArray, val relayOnly: Boolean)
data class SharedLocation(val latitude: Double, val longitude: Double, val at: Long)
data class Report(val at: Long, val battery: Int?, val location: SharedLocation?, val usage: List<Usage>)
data class GuardState(
    val registered: Boolean = false,
    val server: String = "",
    val role: String = "parent",
    val name: String = "",
    val connecting: Boolean = false,
    val connected: Boolean = false,
    val autoReconnect: Boolean = true,
    val retryAt: Long = 0,
    val connectionMessage: String? = null,
    val busy: Boolean = false,
    val peer: Device? = null,
    val invite: String? = null,
    val inviteExpires: Long = 0,
    val report: Report? = null,
    val live: LiveSession? = null,
    val request: ChildRequest? = null,
    val notice: String? = null,
    val sos: String? = null,
    val focusUntil: Long = 0,
    val relayConfigured: Boolean = false
)

fun JSONObject.device() = Device(getString("id"), getString("name"), getString("role"), optBoolean("online"))
fun JSONObject.report(): Report {
    val location = optJSONObject("location")?.let {
        SharedLocation(it.getDouble("latitude"), it.getDouble("longitude"), it.getLong("at"))
    }
    val list = optJSONArray("usage")
    val usage = if (list == null) emptyList() else (0 until list.length()).map {
        val item = list.getJSONObject(it); Usage(item.getString("name"), item.getInt("minutes"))
    }
    return Report(optLong("at"), if (has("battery")) getInt("battery") else null, location, usage)
}
