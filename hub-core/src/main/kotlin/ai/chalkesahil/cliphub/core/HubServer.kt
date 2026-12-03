package ai.chalkesahil.cliphub.core

import fi.iki.elonen.NanoHTTPD
import fi.iki.elonen.NanoWSD
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * HTTP + WebSocket clipboard hub. Runs the same on Android and on a desktop JVM.
 * `onRemoteClip` fires for clips that arrive from other devices.
 */
class HubServer(
    port: Int,
    val store: ClipStore,
    val devices: DeviceRegistry,
    private val webPage: () -> String,
    private val onRemoteClip: (Clip) -> Unit = {},
    private val log: (String) -> Unit = {},
) : NanoWSD(null, port) {

    private val sockets = CopyOnWriteArrayList<ClientSocket>()
    private val pinger = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "cliphub-ping").apply { isDaemon = true } }

    /** Updated by the hub app for its own UI (recent clips, device list). */
    var onClipsChanged: (() -> Unit)? = null

    fun startHub() {
        // Timeout 0 keeps idle WebSockets open; pings below drop dead ones.
        start(0, false)
        pinger.scheduleAtFixedRate({ pingAll() }, 20, 20, TimeUnit.SECONDS)
    }

    fun stopHub() {
        pinger.shutdownNow()
        sockets.forEach { runCatching { it.close(WebSocketFrame.CloseCode.GoingAway, "hub stopping", false) } }
        sockets.clear()
        stop()
    }

    /** A copy made on the hub device itself. */
    fun addLocalClip(text: String, sourceName: String = "Hub phone"): Clip? {
        val clip = store.add(text, HUB_DEVICE_ID, sourceName) ?: return null
        broadcast(clip, exceptDeviceId = null)
        return clip
    }

    fun clearHistory() {
        store.clear()
        val msg = JSONObject().put("type", "cleared").toString()
        sockets.forEach { it.trySend(msg) }
        onClipsChanged?.invoke()
    }

    /** Called after a mode change so a newly blocked device stops getting pushes at once. */
    fun dropSocketsNotAllowed() {
        sockets.filter { s -> devices.get(s.deviceId)?.mode?.canReceive != true }
            .forEach { runCatching { it.close(WebSocketFrame.CloseCode.PolicyViolation, "receiving disabled", false) } }
    }

    override fun serve(session: IHTTPSession): Response {
        if (!isLanAddress(session.remoteIpAddress)) {
            return text(Response.Status.FORBIDDEN, "Clip Hub only answers on the local network")
        }
        if (isWebsocketRequested(session)) {
            val device = devices.authenticate(session.parameters["token"]?.firstOrNull())
                ?: return text(Response.Status.UNAUTHORIZED, "bad token")
            if (!device.mode.canReceive) return text(Response.Status.FORBIDDEN, "receiving disabled for this device")
        }
        return super.serve(session)
    }

    override fun openWebSocket(handshake: IHTTPSession): WebSocket {
        val device = devices.authenticate(handshake.parameters["token"]?.firstOrNull())
        return ClientSocket(handshake, device?.id ?: "")
    }

    override fun serveHttp(session: IHTTPSession): Response {
        val resp = try {
            route(session)
        } catch (e: BodyTooLarge) {
            text(Response.Status.BAD_REQUEST, "clip too large (max ${MAX_BODY / 1024} KB)")
        } catch (e: Exception) {
            log("request failed: ${e.message}")
            text(Response.Status.INTERNAL_ERROR, "error")
        }
        resp.closeConnection(true)
        resp.addHeader("Cache-Control", "no-store")
        return resp
    }

    private fun route(s: IHTTPSession): Response {
        val path = s.uri.trimEnd('/').ifEmpty { "/" }
        return when {
            path == "/" && s.method == Method.GET -> newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", webPage())
            path == "/health" -> json(JSONObject().put("ok", true).put("app", "cliphub"))
            path == "/pair" && s.method == Method.POST -> pair(s)
            path == "/clip" && s.method == Method.GET -> authed(s, needReceive = true) { _ ->
                val latest = store.latest()
                if (latest == null) text(Response.Status.NO_CONTENT, "") else text(Response.Status.OK, latest.text)
            }
            path == "/clip" && s.method == Method.POST -> authed(s, needSend = true) { d -> postClip(s, d) }
            path == "/clips" && s.method == Method.GET -> authed(s, needReceive = true) { _ ->
                val limit = s.parameters["limit"]?.firstOrNull()?.toIntOrNull() ?: 50
                val arr = JSONArray()
                store.list(limit).forEach { arr.put(it.toJson()) }
                json(JSONObject().put("clips", arr))
            }
            path == "/clips" && s.method == Method.DELETE -> authed(s, needSend = true) { _ ->
                clearHistory()
                json(JSONObject().put("ok", true))
            }
            path == "/verify" && s.method == Method.POST -> verify(s)
            path == "/me" && s.method == Method.GET -> authed(s) { d -> json(d.toPublicJson()) }
            else -> text(Response.Status.NOT_FOUND, "not found")
        }
    }

    private fun pair(s: IHTTPSession): Response {
        val body = readBody(s)
        val o = runCatching { JSONObject(body) }.getOrNull() ?: return text(Response.Status.BAD_REQUEST, "expected JSON")
        if (devices.isLocked()) return text(Response.Status.TOO_MANY_REQUESTS, "too many wrong codes, wait 30 seconds")
        val result = devices.pair(o.optString("code"), o.optString("name"))
            ?: return text(Response.Status.UNAUTHORIZED, "wrong or expired code")
        log("paired ${result.device.name}")
        return json(
            JSONObject()
                .put("token", result.token)
                .put("deviceId", result.device.id)
                .put("name", result.device.name),
        )
    }

    /** Proves to a client that rediscovered us that this is its real hub, without the client sending its token. */
    private fun verify(s: IHTTPSession): Response {
        val o = runCatching { JSONObject(readBody(s)) }.getOrNull() ?: return text(Response.Status.BAD_REQUEST, "expected JSON")
        val nonce = o.optString("nonce")
        val device = devices.get(o.optString("deviceId"))
        if (device == null || nonce.length !in 16..128) return text(Response.Status.NOT_FOUND, "unknown device")
        return json(JSONObject().put("proof", hmacHex(device.tokenHash, nonce)))
    }

    private fun postClip(s: IHTTPSession, d: Device): Response {
        val body = readBody(s)
        val type = s.headers["content-type"].orEmpty()
        val text = if (type.startsWith("application/json")) {
            runCatching { JSONObject(body).optString("text") }.getOrDefault("")
        } else {
            body
        }
        if (text.isEmpty()) return text(Response.Status.BAD_REQUEST, "empty clip")
        val clip = store.add(text, d.id, d.name)
            ?: return json(JSONObject().put("ok", true).put("duplicate", true))
        onRemoteClip(clip)
        broadcast(clip, exceptDeviceId = null)
        return json(JSONObject().put("ok", true).put("id", clip.id))
    }

    private inline fun authed(
        s: IHTTPSession,
        needSend: Boolean = false,
        needReceive: Boolean = false,
        block: (Device) -> Response,
    ): Response {
        val device = devices.authenticate(tokenOf(s)) ?: return text(Response.Status.UNAUTHORIZED, "pair this device first")
        if (needSend && !device.mode.canSend) return text(Response.Status.FORBIDDEN, "sending is off for ${device.name}")
        if (needReceive && !device.mode.canReceive) return text(Response.Status.FORBIDDEN, "receiving is off for ${device.name}")
        return block(device)
    }

    private fun broadcast(clip: Clip, exceptDeviceId: String?) {
        val msg = JSONObject().put("type", "clip").put("clip", clip.toJson()).toString()
        for (s in sockets) {
            if (s.deviceId == exceptDeviceId) continue
            if (devices.get(s.deviceId)?.mode?.canReceive != true) continue
            s.trySend(msg)
        }
        onClipsChanged?.invoke()
    }

    private fun pingAll() {
        for (s in sockets) {
            try {
                s.ping(ByteArray(0))
            } catch (e: IOException) {
                sockets.remove(s)
            }
        }
    }

    inner class ClientSocket(handshake: IHTTPSession, val deviceId: String) : WebSocket(handshake) {
        override fun onOpen() {
            sockets.add(this)
            trySend(JSONObject().put("type", "hello").toString())
        }

        override fun onClose(code: WebSocketFrame.CloseCode?, reason: String?, initiatedByRemote: Boolean) {
            sockets.remove(this)
        }

        override fun onMessage(message: WebSocketFrame) {}
        override fun onPong(pong: WebSocketFrame) {}

        override fun onException(exception: IOException) {
            sockets.remove(this)
        }

        fun trySend(msg: String) {
            try {
                send(msg)
            } catch (e: IOException) {
                sockets.remove(this)
            }
        }
    }

    private class BodyTooLarge : Exception()

    companion object {
        const val DEFAULT_PORT = 8765
        const val MAX_BODY = 512 * 1024

        fun hmacHex(key: String, message: String): String {
            val mac = javax.crypto.Mac.getInstance("HmacSHA256")
            mac.init(javax.crypto.spec.SecretKeySpec(key.toByteArray(), "HmacSHA256"))
            return mac.doFinal(message.toByteArray()).joinToString("") { "%02x".format(it) }
        }

        private fun tokenOf(s: IHTTPSession): String? {
            val auth = s.headers["authorization"]
            if (auth != null && auth.startsWith("Bearer ", ignoreCase = true)) return auth.substring(7).trim()
            return s.headers["x-cliphub-token"]
        }

        // NanoHTTPD decodes bodies as US-ASCII unless told otherwise, so read raw bytes as UTF-8.
        private fun readBody(s: IHTTPSession): String {
            val len = s.headers["content-length"]?.toIntOrNull() ?: 0
            if (len > MAX_BODY) throw BodyTooLarge()
            val buf = ByteArray(len)
            var off = 0
            while (off < len) {
                val r = s.inputStream.read(buf, off, len - off)
                if (r < 0) break
                off += r
            }
            return String(buf, 0, off, Charsets.UTF_8)
        }

        fun isLanAddress(ip: String?): Boolean {
            if (ip.isNullOrEmpty()) return false
            val addr = runCatching { InetAddress.getByName(ip) }.getOrNull() ?: return false
            return addr.isLoopbackAddress || addr.isSiteLocalAddress || addr.isLinkLocalAddress ||
                isUniqueLocalV6(addr)
        }

        private fun isUniqueLocalV6(addr: InetAddress): Boolean {
            val b = addr.address
            return b.size == 16 && (b[0].toInt() and 0xfe) == 0xfc
        }

        private fun text(status: Response.Status, body: String): Response =
            NanoHTTPD.newFixedLengthResponse(status, "text/plain; charset=utf-8", body)

        private fun json(o: JSONObject): Response =
            NanoHTTPD.newFixedLengthResponse(Response.Status.OK, "application/json; charset=utf-8", o.toString())
    }
}
