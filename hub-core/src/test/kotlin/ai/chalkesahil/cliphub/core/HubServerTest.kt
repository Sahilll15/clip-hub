package ai.chalkesahil.cliphub.core

import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.json.JSONObject

class HubServerTest {
    private lateinit var dir: File
    private lateinit var server: HubServer
    private val port = 18765
    private val received = mutableListOf<Clip>()

    @BeforeTest
    fun setUp() {
        dir = Files.createTempDirectory("cliphub").toFile()
        server = HubServer(
            port, ClipStore(File(dir, "clips.json")), DeviceRegistry(File(dir, "devices.json")),
            webPage = { "<html></html>" }, onRemoteClip = { received.add(it) },
        )
        server.startHub()
    }

    @AfterTest
    fun tearDown() {
        server.stopHub()
        dir.deleteRecursively()
    }

    private fun call(method: String, path: String, body: String? = null, token: String? = null, type: String = "text/plain; charset=utf-8"): Pair<Int, String> {
        val c = URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection
        c.requestMethod = method
        token?.let { c.setRequestProperty("Authorization", "Bearer $it") }
        if (body != null) {
            c.doOutput = true
            c.setRequestProperty("Content-Type", type)
            c.outputStream.use { it.write(body.toByteArray()) }
        }
        val code = c.responseCode
        val text = (if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.readText().orEmpty()
        return code to text
    }

    private fun pair(name: String): String {
        val code = server.devices.currentCode()
        val (status, body) = call("POST", "/pair", """{"code":"$code","name":"$name"}""", type = "application/json")
        assertEquals(200, status, body)
        return JSONObject(body).getString("token")
    }

    @Test
    fun pairingRequiresTheCurrentCodeAndRotatesIt() {
        val first = server.devices.currentCode()
        val wrong = if (first == "123456") "654321" else "123456"
        assertEquals(401, call("POST", "/pair", """{"code":"$wrong","name":"x"}""", type = "application/json").first)
        pair("Mac")
        assertTrue(server.devices.currentCode() != first)
    }

    @Test
    fun requestsWithoutATokenAreRejected() {
        assertEquals(401, call("GET", "/clip").first)
        assertEquals(401, call("POST", "/clip", "hi", token = "nope").first)
    }

    @Test
    fun postedClipIsReadableAndUtf8Survives() {
        val mac = pair("Mac")
        val iphone = pair("iPhone")
        val text = "héllo 👋 नमस्ते"
        assertEquals(200, call("POST", "/clip", text, mac).first)
        assertEquals(text, call("GET", "/clip", token = iphone).second)
        assertEquals(1, received.size)
        assertEquals("Mac", received[0].deviceName)
    }

    @Test
    fun jsonBodyFromShortcutsIsAccepted() {
        val t = pair("iPhone")
        call("POST", "/clip", """{"text":"from shortcut"}""", t, "application/json")
        assertEquals("from shortcut", call("GET", "/clip", token = t).second)
    }

    @Test
    fun repeatedTextIsNotStoredTwice() {
        val t = pair("Mac")
        call("POST", "/clip", "same", t)
        val (_, body) = call("POST", "/clip", "same", t)
        assertTrue(JSONObject(body).optBoolean("duplicate"))
        assertEquals(1, server.store.list().size)
    }

    @Test
    fun modesAreEnforced() {
        val t = pair("Work Mac")
        val id = server.devices.list().first().id
        server.devices.setMode(id, Mode.RECEIVE_ONLY)
        assertEquals(403, call("POST", "/clip", "secret", t).first)
        server.devices.setMode(id, Mode.SEND_ONLY)
        assertEquals(403, call("GET", "/clip", token = t).first)
        server.devices.setMode(id, Mode.DISABLED)
        assertEquals(403, call("POST", "/clip", "x", t).first)
        assertNull(server.store.latest())
    }

    @Test
    fun clearEmptiesHistory() {
        val t = pair("Mac")
        call("POST", "/clip", "a", t)
        assertEquals(200, call("DELETE", "/clips", token = t).first)
        assertEquals(204, call("GET", "/clip", token = t).first)
    }

    @Test
    fun tokensAreStoredHashed() {
        val t = pair("Mac")
        val saved = File(dir, "devices.json").readText()
        assertFalse(saved.contains(t))
        assertNotNull(server.devices.authenticate(t))
    }

    @Test
    fun verifyProvesKnowledgeOfTheTokenHash() {
        val t = pair("Mac")
        val id = server.devices.list().first().id
        val nonce = "0123456789abcdef"
        val (status, body) = call("POST", "/verify", """{"deviceId":"$id","nonce":"$nonce"}""", type = "application/json")
        assertEquals(200, status)
        assertEquals(HubServer.hmacHex(DeviceRegistry.sha256(t), nonce), JSONObject(body).getString("proof"))
        assertEquals(404, call("POST", "/verify", """{"deviceId":"nope","nonce":"$nonce"}""", type = "application/json").first)
    }

    @Test
    fun lanCheckAcceptsPrivateAndRejectsPublic() {
        assertTrue(HubServer.isLanAddress("192.168.1.20"))
        assertTrue(HubServer.isLanAddress("10.0.0.5"))
        assertTrue(HubServer.isLanAddress("127.0.0.1"))
        assertFalse(HubServer.isLanAddress("8.8.8.8"))
    }
}
