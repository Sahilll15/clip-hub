package ai.chalkesahil.cliphub.core

import java.io.File

/** Runs the hub on a desktop JVM, for development and end-to-end tests without a phone. */
fun main(args: Array<String>) {
    val port = args.getOrNull(0)?.toIntOrNull() ?: HubServer.DEFAULT_PORT
    val dataDir = File(args.getOrNull(1) ?: "data")
    val store = ClipStore(File(dataDir, "clips.json"))
    val devices = DeviceRegistry(File(dataDir, "devices.json"))
    val server = HubServer(
        port = port,
        store = store,
        devices = devices,
        webPage = { WebPage.html() },
        onRemoteClip = { println("clip from ${it.deviceName}: ${it.text.take(60)}") },
        log = { println(it) },
    )
    server.startHub()
    println("Clip Hub listening on port $port, data in ${dataDir.absolutePath}")
    var lastCode = ""
    while (true) {
        val code = devices.currentCode()
        if (code != lastCode) {
            println("Pairing code: $code")
            lastCode = code
        }
        Thread.sleep(1000)
    }
}

object WebPage {
    fun html(): String =
        WebPage::class.java.getResourceAsStream("/web/index.html")!!.bufferedReader().use { it.readText() }
}
