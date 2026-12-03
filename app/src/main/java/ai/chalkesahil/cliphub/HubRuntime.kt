package ai.chalkesahil.cliphub

import ai.chalkesahil.cliphub.core.ClipStore
import ai.chalkesahil.cliphub.core.DeviceRegistry
import ai.chalkesahil.cliphub.core.HubServer
import android.Manifest
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import java.io.File
import java.net.Inet4Address

/** Process-wide hub state shared by the service, the activities and the tile. */
object HubRuntime {
    const val CLIP_LABEL = "Clip Hub"
    private const val PREFS = "cliphub"

    lateinit var store: ClipStore
        private set
    lateinit var devices: DeviceRegistry
        private set

    @Volatile
    var server: HubServer? = null

    /** Our own clipboard writes also trip the copy detector, so it is muted briefly after each. */
    @Volatile
    var muteCaptureUntil = 0L

    private val listeners = mutableSetOf<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())
    private var ready = false

    @Synchronized
    fun init(ctx: Context) {
        if (ready) return
        val dir = File(ctx.filesDir, "hub")
        store = ClipStore(File(dir, "clips.json"))
        devices = DeviceRegistry(File(dir, "devices.json"))
        devices.onChange = { notifyUi() }
        ready = true
    }

    fun addListener(l: () -> Unit) = synchronized(listeners) { listeners.add(l) }
    fun removeListener(l: () -> Unit) = synchronized(listeners) { listeners.remove(l) }

    fun notifyUi() {
        val copy = synchronized(listeners) { listeners.toList() }
        main.post { copy.forEach { it() } }
    }

    /** Records a copy made on this phone and pushes it to connected devices. */
    fun captureLocal(text: String) {
        val s = server
        if (s != null) s.addLocalClip(text) else store.add(text, "hub", "Hub phone")
        notifyUi()
    }

    fun clearHistory() {
        val s = server
        if (s != null) s.clearHistory() else store.clear()
        notifyUi()
    }

    fun writeToPhoneClipboard(ctx: Context, text: String) {
        main.post {
            muteCaptureUntil = System.currentTimeMillis() + 2500
            val cm = ctx.getSystemService(ClipboardManager::class.java)
            cm.setPrimaryClip(ClipData.newPlainText(CLIP_LABEL, text))
        }
    }

    fun isOwnClip(desc: ClipDescription?): Boolean = desc?.label?.toString() == CLIP_LABEL

    fun isSensitive(desc: ClipDescription?): Boolean =
        desc?.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true

    fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun writeIncoming(ctx: Context) = prefs(ctx).getBoolean("write_incoming", true)
    fun setWriteIncoming(ctx: Context, v: Boolean) = prefs(ctx).edit().putBoolean("write_incoming", v).apply()

    fun autoCapture(ctx: Context) = prefs(ctx).getBoolean("auto_capture", true)
    fun setAutoCapture(ctx: Context, v: Boolean) = prefs(ctx).edit().putBoolean("auto_capture", v).apply()

    fun runOnBoot(ctx: Context) = prefs(ctx).getBoolean("run_on_boot", false)
    fun setRunOnBoot(ctx: Context, v: Boolean) = prefs(ctx).edit().putBoolean("run_on_boot", v).apply()

    fun hasReadLogs(ctx: Context) =
        ctx.checkSelfPermission(Manifest.permission.READ_LOGS) == PackageManager.PERMISSION_GRANTED

    fun hasOverlay(ctx: Context) = Settings.canDrawOverlays(ctx)

    fun lanAddress(ctx: Context): String? {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val lp = cm.getLinkProperties(cm.activeNetwork) ?: return null
        return lp.linkAddresses.map { it.address }
            .firstOrNull { it is Inet4Address && !it.isLoopbackAddress }?.hostAddress
    }
}
