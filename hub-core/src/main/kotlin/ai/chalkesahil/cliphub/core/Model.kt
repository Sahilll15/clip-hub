package ai.chalkesahil.cliphub.core

import org.json.JSONObject

data class Clip(
    val id: Long,
    val text: String,
    val deviceId: String,
    val deviceName: String,
    val ts: Long,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("text", text)
        .put("deviceId", deviceId)
        .put("deviceName", deviceName)
        .put("ts", ts)

    companion object {
        fun fromJson(o: JSONObject) = Clip(
            id = o.getLong("id"),
            text = o.getString("text"),
            deviceId = o.optString("deviceId", "unknown"),
            deviceName = o.optString("deviceName", "unknown"),
            ts = o.optLong("ts", 0L),
        )
    }
}

/** What a paired device may do. The hub enforces this on every request. */
enum class Mode(val canSend: Boolean, val canReceive: Boolean, val label: String) {
    SYNC(true, true, "Sync both ways"),
    SEND_ONLY(true, false, "Send only"),
    RECEIVE_ONLY(false, true, "Receive only"),
    DISABLED(false, false, "Disabled");

    companion object {
        fun parse(s: String?): Mode = entries.firstOrNull { it.name == s } ?: SYNC
    }
}

data class Device(
    val id: String,
    val name: String,
    val tokenHash: String,
    val mode: Mode,
    val createdAt: Long,
    val lastSeen: Long,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("tokenHash", tokenHash)
        .put("mode", mode.name)
        .put("createdAt", createdAt)
        .put("lastSeen", lastSeen)

    fun toPublicJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("mode", mode.name)
        .put("lastSeen", lastSeen)

    companion object {
        fun fromJson(o: JSONObject) = Device(
            id = o.getString("id"),
            name = o.getString("name"),
            tokenHash = o.getString("tokenHash"),
            mode = Mode.parse(o.optString("mode")),
            createdAt = o.optLong("createdAt"),
            lastSeen = o.optLong("lastSeen"),
        )
    }
}

/** The phone itself, for clips captured on the hub device. */
const val HUB_DEVICE_ID = "hub"
