package ai.chalkesahil.cliphub

import ai.chalkesahil.cliphub.core.HubServer
import ai.chalkesahil.cliphub.core.WebPage
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.util.Log

/** Foreground service that owns the HTTP/WebSocket hub, mDNS advert and copy detection. */
class HubService : Service() {
    private var nsd: NsdManager? = null
    private var nsdListener: NsdManager.RegistrationListener? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var watcher: LogcatWatcher? = null
    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener { }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        HubRuntime.init(this)
        createChannel()
        startForeground(NOTIF_ID, buildNotification("Starting"), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        startServer()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_CLEAR -> HubRuntime.clearHistory()
            ACTION_REFRESH_CAPTURE -> refreshCapture(fromForeground = true)
        }
        return START_STICKY
    }

    override fun onDestroy() {
        watcher?.stop()
        runCatching { getSystemService(ClipboardManager::class.java).removePrimaryClipChangedListener(clipListener) }
        nsdListener?.let { l -> runCatching { nsd?.unregisterService(l) } }
        wifiLock?.let { if (it.isHeld) it.release() }
        HubRuntime.server?.stopHub()
        HubRuntime.server = null
        HubRuntime.notifyUi()
        super.onDestroy()
    }

    private fun startServer() {
        val server = HubServer(
            port = HubServer.DEFAULT_PORT,
            store = HubRuntime.store,
            devices = HubRuntime.devices,
            webPage = { WebPage.html() },
            onRemoteClip = { clip ->
                if (HubRuntime.writeIncoming(this)) HubRuntime.writeToPhoneClipboard(this, clip.text)
            },
            log = { Log.i(TAG, it) },
        )
        server.onClipsChanged = { HubRuntime.notifyUi() }
        server.onConnectionsChanged = { HubRuntime.notifyUi() }
        try {
            server.startHub()
        } catch (e: Exception) {
            Log.e(TAG, "could not start hub", e)
            updateNotification("Could not open port ${HubServer.DEFAULT_PORT}: ${e.message}")
            return
        }
        HubRuntime.server = server
        acquireWifiLock()
        registerNsd()
        refreshCapture()
        val ip = HubRuntime.lanAddress(this) ?: "no Wi-Fi"
        updateNotification("Listening on http://$ip:${HubServer.DEFAULT_PORT}")
        HubRuntime.notifyUi()
    }

    private fun refreshCapture(fromForeground: Boolean = false) {
        val cm = getSystemService(ClipboardManager::class.java)
        val enabled = HubRuntime.autoCapture(this) && HubRuntime.hasReadLogs(this)
        // Each new logcat process makes Android 13+ ask for log access, and a background start is refused
        // silently, so restart only from the foreground and only while access is unproven.
        if (enabled && watcher != null && (watcher?.confirmed == true || !fromForeground)) return
        cm.removePrimaryClipChangedListener(clipListener)
        watcher?.stop()
        watcher = null
        if (!enabled) return
        // The listener does nothing itself; registering it makes ClipboardService log a denial on every copy.
        cm.addPrimaryClipChangedListener(clipListener)
        val w = LogcatWatcher(packageName) { onPhoneCopy() }
        watcher = w
        captureConfirmed = { w.confirmed }
        w.start()
    }

    private fun onPhoneCopy() {
        if (System.currentTimeMillis() < HubRuntime.muteCaptureUntil) return
        val i = Intent(this, ClipCaptureActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
        try {
            startActivity(i)
        } catch (e: Exception) {
            Log.w(TAG, "capture screen blocked: ${e.message}")
        }
    }

    private fun acquireWifiLock() {
        val wm = applicationContext.getSystemService(WifiManager::class.java)
        wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "cliphub").apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    private fun registerNsd() {
        val info = NsdServiceInfo().apply {
            serviceName = "Clip Hub (${Build.MODEL})"
            serviceType = SERVICE_TYPE
            port = HubServer.DEFAULT_PORT
            setAttribute("path", "/")
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(s: NsdServiceInfo) { Log.i(TAG, "mDNS registered ${s.serviceName}") }
            override fun onRegistrationFailed(s: NsdServiceInfo, code: Int) { Log.w(TAG, "mDNS failed $code") }
            override fun onServiceUnregistered(s: NsdServiceInfo) {}
            override fun onUnregistrationFailed(s: NsdServiceInfo, code: Int) {}
        }
        nsd = getSystemService(NsdManager::class.java).also {
            it.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
        }
        nsdListener = listener
    }

    private fun createChannel() {
        val ch = NotificationChannel(CHANNEL, "Hub running", NotificationManager.IMPORTANCE_LOW)
        ch.setShowBadge(false)
        getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
    }

    private fun updateNotification(text: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(text))
    }

    private fun buildNotification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        fun action(label: String, act: String, req: Int) = Notification.Action.Builder(
            null, label,
            PendingIntent.getService(this, req, Intent(this, HubService::class.java).setAction(act), PendingIntent.FLAG_IMMUTABLE),
        ).build()
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_clip)
            .setContentTitle("Clip Hub")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .addAction(action("Clear history", ACTION_CLEAR, 1))
            .addAction(action("Stop", ACTION_STOP, 2))
            .build()
    }

    companion object {
        @Volatile var captureConfirmed: () -> Boolean = { false }
        const val TAG = "ClipHub"
        const val SERVICE_TYPE = "_cliphub._tcp"
        private const val CHANNEL = "hub"
        private const val NOTIF_ID = 1
        const val ACTION_STOP = "ai.chalkesahil.cliphub.STOP"
        const val ACTION_CLEAR = "ai.chalkesahil.cliphub.CLEAR"
        const val ACTION_REFRESH_CAPTURE = "ai.chalkesahil.cliphub.REFRESH_CAPTURE"

        fun start(ctx: Context, action: String? = null) {
            ctx.startForegroundService(Intent(ctx, HubService::class.java).setAction(action))
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, HubService::class.java))
        }
    }
}
