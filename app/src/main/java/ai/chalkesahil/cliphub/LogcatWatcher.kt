package ai.chalkesahil.cliphub

import kotlin.concurrent.thread

/**
 * Detects copies made in other apps. A background app may not read the clipboard, but when one
 * is copied ClipboardService logs that it denied our listener, and READ_LOGS lets us see that line.
 */
class LogcatWatcher(private val packageName: String, private val onCopy: () -> Unit) {
    @Volatile private var running = false
    @Volatile private var process: Process? = null

    /** True once any ClipboardService line arrives, which proves Android granted log access. */
    @Volatile var confirmed = false
        private set
    private var lastTrigger = 0L

    fun start() {
        if (running) return
        running = true
        thread(name = "cliphub-logcat", isDaemon = true) { loop() }
    }

    fun stop() {
        running = false
        process?.destroy()
    }

    private fun loop() {
        var backoffMs = 2_000L
        while (running) {
            val startedAt = System.currentTimeMillis()
            try {
                val since = java.text.SimpleDateFormat("MM-dd HH:mm:ss.SSS", java.util.Locale.US).format(java.util.Date())
                val p = ProcessBuilder("logcat", "-T", since, "-v", "brief", "ClipboardService:*", "*:S")
                    .redirectErrorStream(true)
                    .start()
                process = p
                p.inputStream.bufferedReader().useLines { lines ->
                    for (line in lines) {
                        if (!running) break
                        if (!confirmed && line.contains("Denying clipboard access")) {
                            confirmed = true
                            HubRuntime.notifyUi()
                        }
                        if (isDenialForUs(line)) trigger()
                    }
                }
            } catch (_: Exception) {
            }
            // A quick exit usually means log access was refused; back off so the consent dialog does not loop.
            val ranLong = System.currentTimeMillis() - startedAt > 60_000L
            backoffMs = if (ranLong) 2_000L else (backoffMs * 4).coerceAtMost(30 * 60_000L)
            if (running) Thread.sleep(backoffMs)
        }
    }

    private fun isDenialForUs(line: String) =
        line.contains("Denying clipboard access to $packageName")

    private fun trigger() {
        val now = System.currentTimeMillis()
        if (now - lastTrigger < 400) return
        lastTrigger = now
        onCopy()
    }
}
