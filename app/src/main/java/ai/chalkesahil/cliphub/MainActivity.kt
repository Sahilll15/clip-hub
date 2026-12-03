package ai.chalkesahil.cliphub

import ai.chalkesahil.cliphub.core.Clip
import ai.chalkesahil.cliphub.core.Device
import ai.chalkesahil.cliphub.core.HUB_DEVICE_ID
import ai.chalkesahil.cliphub.core.HubServer
import ai.chalkesahil.cliphub.core.Mode
import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.format.DateUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.animation.OvershootInterpolator
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.Toast

/** The hub's single screen. Built in code to keep the app free of extra UI libraries. */
class MainActivity : Activity() {
    private val ui by lazy { Ui(this) }
    private val main = Handler(Looper.getMainLooper())
    private lateinit var scroll: ScrollView
    private lateinit var root: LinearLayout
    private var codeView: android.widget.TextView? = null
    private var qrView: ImageView? = null
    private var barLeft: View? = null
    private var barRight: View? = null
    private var shownCode = ""
    private var lastLatestId = -1L
    private val refresh: () -> Unit = { render() }
    private val tick = object : Runnable {
        override fun run() {
            updateCode()
            main.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        HubRuntime.init(this)
        root = ui.column(20, 0).apply { setPadding(ui.dp(18), ui.dp(16), ui.dp(18), ui.dp(48)) }
        scroll = ScrollView(this).apply {
            setBackgroundColor(Palette.BG)
            isVerticalScrollBarEnabled = false
            addView(root)
            clipToPadding = false
            setOnApplyWindowInsetsListener { v, insets ->
                val bars = insets.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
        }
        setContentView(scroll)
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        if (HubRuntime.server == null) HubService.start(this)
    }

    override fun onResume() {
        super.onResume()
        HubRuntime.addListener(refresh)
        render()
        main.post(tick)
        // Restarts copy detection if Android withheld log access while the hub ran in the background.
        if (HubRuntime.server != null) HubService.start(this, HubService.ACTION_REFRESH_CAPTURE)
    }

    override fun onPause() {
        HubRuntime.removeListener(refresh)
        main.removeCallbacks(tick)
        super.onPause()
    }

    private fun render() {
        root.removeAllViews()
        codeView = null
        val server = HubRuntime.server
        val running = server != null
        val online = server?.connectedDeviceIds().orEmpty()
        val devices = HubRuntime.devices.list()
        val clips = HubRuntime.store.list(21)

        header(running)
        hero(running, devices.count { it.id in online })
        clips.firstOrNull()?.let { latest(it) }
        if (running) pairCard()
        devicesSection(devices, online)
        detectionSection(running)
        historySection(clips.drop(1))
        settingsSection()
        updateCode()
    }

    // Sections

    private fun header(running: Boolean) {
        root.addView(ui.row().apply {
            setPadding(ui.dp(4), ui.dp(8), ui.dp(4), ui.dp(18))
            addView(ui.text("Clip Hub", 26f, bold = true).apply { letterSpacing = -0.01f })
            addView(ui.weight())
            addView(
                if (running) ui.pill("Live", Palette.GREEN, Palette.GREEN_SOFT, withDot = true)
                else ui.pill("Off", Palette.MUTED, Palette.PANEL_HI, withDot = true),
            )
        })
    }

    private fun hero(running: Boolean, onlineCount: Int) {
        val card = ui.card(20)
        if (!running) {
            card.addView(ui.text("The hub is off", 20f, bold = true))
            card.addView(ui.space(6))
            card.addView(ui.text("Your devices can't reach this phone until you start it.", 14f, Palette.MUTED))
            card.addView(ui.space(16))
            card.addView(ui.button("Start hub", primary = true) { HubService.start(this); main.postDelayed({ render() }, 500) })
            root.addView(card)
            return
        }
        val address = "${HubRuntime.lanAddress(this) ?: "No Wi-Fi"}:${HubServer.DEFAULT_PORT}"
        card.addView(
            ui.text(
                when (onlineCount) {
                    0 -> "Waiting for devices"
                    1 -> "1 device connected"
                    else -> "$onlineCount devices connected"
                },
                20f, bold = true,
            ),
        )
        card.addView(ui.space(6))
        card.addView(ui.text("Copy on any paired device and it lands here.", 14f, Palette.MUTED))
        card.addView(ui.space(16))
        card.addView(ui.row().apply {
            background = ui.rounded(Palette.BG, radius = 12, stroke = 1)
            setPadding(ui.dp(14), ui.dp(12), ui.dp(10), ui.dp(12))
            addView(ui.text("http://$address", 15f, mono = true, lines = 1).apply {
                layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
            })
            addView(ui.icon(R.drawable.ic_copy, Palette.MUTED, 18))
            setOnClickListener { copyToClipboard("http://$address", "Address copied") }
        })
        card.addView(ui.space(12))
        card.addView(ui.textButton("Stop hub", Palette.MUTED) {
            HubService.stop(this)
            main.postDelayed({ render() }, 400)
        }.apply { setPadding(0, ui.dp(4), 0, 0) })
        root.addView(card)
    }

    /** The designed peak: the newest clip, which animates in when it arrives while you watch. */
    private fun latest(clip: Clip) {
        val isNew = lastLatestId != -1L && clip.id != lastLatestId
        lastLatestId = clip.id
        val card = ui.card(18, Palette.PANEL_HI, stroke = false).apply {
            background = ui.rounded(Palette.PANEL_HI, stroke = 1, strokeColor = if (isNew) Palette.ACCENT else Palette.LINE)
        }
        card.addView(ui.row().apply {
            addView(ui.pill("LATEST", Palette.ACCENT, Palette.ACCENT_SOFT))
            addView(ui.weight())
            addView(ui.text(ago(clip.ts), 12f, Palette.MUTED))
        })
        card.addView(ui.space(12))
        card.addView(ui.text(clip.text, 17f, lines = 5))
        card.addView(ui.space(14))
        card.addView(ui.row().apply {
            addView(ui.icon(iconFor(clip.deviceName, clip.deviceId), Palette.MUTED, 16))
            addView(ui.text("  from ${clip.deviceName}", 13f, Palette.MUTED, lines = 1).apply {
                layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
            })
            addView(ui.pill("Copy", Palette.ACCENT_INK, Palette.ACCENT).apply {
                setOnClickListener { copyClip(clip) }
            })
        })
        card.setOnClickListener { copyClip(clip) }
        root.addView(card)
        if (isNew) {
            card.alpha = 0f
            card.translationY = -ui.dpf(18f)
            card.scaleX = 0.97f
            card.scaleY = 0.97f
            card.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f)
                .setDuration(420).setInterpolator(OvershootInterpolator(1.4f)).start()
            card.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
            main.postDelayed({ card.background = ui.rounded(Palette.PANEL_HI, stroke = 1) }, 1600)
        }
    }

    private fun pairCard() {
        val card = ui.card(18)
        card.addView(ui.row(Gravity.TOP).apply {
            val qrSize = ui.dp(124)
            addView(ImageView(this@MainActivity).apply {
                background = ui.rounded(0xFFFFFFFF.toInt(), radius = 14)
                setPadding(ui.dp(8), ui.dp(8), ui.dp(8), ui.dp(8))
                layoutParams = LinearLayout.LayoutParams(qrSize, qrSize).apply { marginEnd = ui.dp(16) }
                qrView = this
            })
            addView(ui.column().apply {
                layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
                addView(ui.text("Pair a device", 16f, bold = true))
                addView(ui.space(8))
                addView(ui.text("", 30f, Palette.ACCENT, bold = true, mono = true).apply { codeView = this })
                addView(ui.space(10))
                addView(ui.row().apply {
                    background = ui.rounded(Palette.LINE, radius = 99)
                    layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, ui.dp(4))
                    barLeft = View(this@MainActivity).apply { background = ui.rounded(Palette.ACCENT, radius = 99) }
                    barRight = View(this@MainActivity)
                    addView(barLeft, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
                    addView(barRight, LinearLayout.LayoutParams(0, MATCH_PARENT, 0f))
                })
                addView(ui.space(10))
                addView(ui.text("Scan with your iPhone camera, or type the code in the Mac app.", 13f, Palette.MUTED))
            })
        })
        shownCode = ""
        root.addView(card)
    }

    private fun devicesSection(devices: List<Device>, online: Set<String>) {
        root.addView(ui.sectionHeader("DEVICES", ui.text("${devices.size}", 13f, Palette.MUTED)))
        if (devices.isEmpty()) {
            root.addView(ui.card(18).apply {
                addView(ui.text("No devices yet", 15f, bold = true))
                addView(ui.space(4))
                addView(ui.text("Scan the code above with your iPhone, or pair the Mac app. Each device gets its own key.", 13f, Palette.MUTED))
            })
            return
        }
        val list = ui.card(6)
        devices.sortedByDescending { it.id in online }.forEachIndexed { i, d ->
            if (i > 0) list.addView(divider())
            val isOnline = d.id in online
            list.addView(ui.row().apply {
                setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(12))
                addView(ui.iconTile(iconFor(d.name, d.id), if (isOnline) Palette.TEXT else Palette.MUTED, Palette.BG))
                addView(ui.column().apply {
                    layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
                    addView(ui.text(d.name, 15f, lines = 1))
                    addView(ui.space(4))
                    addView(ui.row().apply {
                        addView(ui.dot(if (isOnline) Palette.GREEN else Palette.LINE, 7))
                        val status = if (isOnline) "Online" else "Seen ${ago(d.lastSeen).lowercase()}"
                        addView(ui.text("  $status  ·  ${d.mode.label}", 12f, Palette.MUTED, lines = 1))
                    })
                })
                addView(ui.text("›", 22f, Palette.MUTED))
                setOnClickListener { editDevice(d) }
            })
        }
        root.addView(list)
    }

    private fun detectionSection(running: Boolean) {
        root.addView(ui.sectionHeader("COPIES ON THIS PHONE"))
        val card = ui.card(18)
        val logs = HubRuntime.hasReadLogs(this)
        val overlay = HubRuntime.hasOverlay(this)
        val auto = HubRuntime.autoCapture(this)
        val (color, title, body) = when {
            !logs -> Triple(Palette.ACCENT, "One-time setup needed", "Run this once from a computer with ADB so the hub can notice copies:")
            !overlay -> Triple(Palette.ACCENT, "One permission left", "Allow Clip Hub to display over other apps so it can grab a copy the moment it happens.")
            !auto -> Triple(Palette.MUTED, "Automatic detection is off", "Use the Share sheet, the text selection menu or the Send clipboard tile instead.")
            running && HubService.captureConfirmed() -> Triple(Palette.GREEN, "Copies sync automatically", "Copy anything on this phone and your devices get it.")
            else -> Triple(Palette.GREEN, "Ready", "Confirms itself on your first copy. If Android asks for log access, tap Allow one-time access.")
        }
        card.addView(ui.row().apply {
            addView(ui.dot(color, 9))
            addView(ui.text("  $title", 16f, bold = true))
        })
        card.addView(ui.space(6))
        card.addView(ui.text(body, 13f, Palette.MUTED))
        if (!logs) {
            card.addView(ui.space(12))
            card.addView(ui.row().apply {
                background = ui.rounded(Palette.BG, radius = 12, stroke = 1)
                setPadding(ui.dp(12), ui.dp(10), ui.dp(10), ui.dp(10))
                addView(ui.text(ADB_GRANT, 11f, mono = true).apply { layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f) })
                addView(ui.icon(R.drawable.ic_copy, Palette.MUTED, 18))
                setOnClickListener { copyToClipboard(ADB_GRANT, "Command copied") }
            })
        } else if (!overlay) {
            card.addView(ui.space(14))
            card.addView(ui.button("Allow display over other apps", primary = true) {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            })
        }
        card.addView(ui.space(8))
        card.addView(switch("Detect copies automatically", auto) {
            HubRuntime.setAutoCapture(this, it)
            if (HubRuntime.server != null) HubService.start(this, HubService.ACTION_REFRESH_CAPTURE)
            main.postDelayed({ render() }, 300)
        })
        root.addView(card)
    }

    private fun historySection(older: List<Clip>) {
        val clear = if (older.isNotEmpty() || HubRuntime.store.latest() != null) ui.textButton("Clear") { confirmClear() } else null
        root.addView(ui.sectionHeader("HISTORY", clear))
        if (older.isEmpty()) {
            root.addView(ui.card(18).apply {
                addView(ui.text(
                    if (HubRuntime.store.latest() == null) "Copies from your devices will show up here." else "Older clips will stack up here.",
                    14f, Palette.MUTED,
                ))
            })
            return
        }
        val list = ui.card(6)
        older.forEachIndexed { i, c ->
            if (i > 0) list.addView(divider())
            list.addView(ui.column(12, 12).apply {
                addView(ui.text(c.text.replace('\n', ' '), 14f, lines = 2))
                addView(ui.space(6))
                addView(ui.row().apply {
                    addView(ui.icon(iconFor(c.deviceName, c.deviceId), Palette.MUTED, 14))
                    addView(ui.text("  ${c.deviceName}  ·  ${ago(c.ts)}", 12f, Palette.MUTED, lines = 1))
                })
                setOnClickListener { copyClip(c) }
            })
        }
        root.addView(list)
    }

    private fun settingsSection() {
        root.addView(ui.sectionHeader("SETTINGS"))
        val card = ui.card(14)
        card.addView(switch("Put incoming clips on this phone's clipboard", HubRuntime.writeIncoming(this)) {
            HubRuntime.setWriteIncoming(this, it)
        })
        card.addView(switch("Start the hub when the phone boots", HubRuntime.runOnBoot(this)) {
            HubRuntime.setRunOnBoot(this, it)
        })
        if (!getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)) {
            card.addView(ui.space(8))
            card.addView(ui.button("Keep running in the background", primary = false) {
                startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
            })
        }
        root.addView(card)
        root.addView(ui.text(
            "Clips stay on this phone and never leave your Wi-Fi. No account, no cloud.",
            12f, Palette.MUTED,
        ).apply {
            gravity = Gravity.CENTER
            setPadding(ui.dp(24), ui.dp(12), ui.dp(24), 0)
        })
    }

    // Behaviour

    private fun updateCode() {
        val view = codeView ?: return
        val devices = HubRuntime.devices
        if (devices.isLocked()) {
            view.text = "--- ---"
            return
        }
        val code = devices.currentCode()
        if (code != shownCode) {
            shownCode = code
            view.text = "${code.substring(0, 3)} ${code.substring(3)}"
            val ip = HubRuntime.lanAddress(this)
            if (ip != null) qrView?.setImageBitmap(ui.qr("http://$ip:${HubServer.DEFAULT_PORT}/?pair=$code", ui.dp(108)))
        }
        val total = 5 * 60_000f
        val left = (devices.codeExpiresAt() - System.currentTimeMillis()).coerceIn(0, total.toLong())
        (barLeft?.layoutParams as? LinearLayout.LayoutParams)?.weight = left / total
        (barRight?.layoutParams as? LinearLayout.LayoutParams)?.weight = 1f - left / total
        barLeft?.requestLayout()
    }

    private fun editDevice(d: Device) {
        val modes = Mode.entries
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(d.name)
            .setSingleChoiceItems(modes.map { it.label }.toTypedArray(), modes.indexOf(d.mode)) { dlg, which ->
                HubRuntime.devices.setMode(d.id, modes[which])
                HubRuntime.server?.dropSocketsNotAllowed()
                dlg.dismiss()
            }
            .setNeutralButton("Unpair") { _, _ ->
                AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setMessage("Unpair ${d.name}? It will need a new code to connect again.")
                    .setPositiveButton("Unpair") { _, _ ->
                        HubRuntime.devices.remove(d.id)
                        HubRuntime.server?.dropSocketsNotAllowed()
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
            .setNegativeButton("Done", null)
            .show()
    }

    private fun confirmClear() {
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Clear history?")
            .setMessage("Every clip stored on this phone will be deleted. Paired devices stay paired.")
            .setPositiveButton("Clear") { _, _ -> HubRuntime.clearHistory() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun copyClip(c: Clip) = copyToClipboard(c.text, "Copied")

    private fun copyToClipboard(text: String, toast: String) {
        HubRuntime.muteCaptureUntil = System.currentTimeMillis() + 2500
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(HubRuntime.CLIP_LABEL, text))
        Toast.makeText(this, toast, Toast.LENGTH_SHORT).show()
    }

    private fun switch(label: String, value: Boolean, onChange: (Boolean) -> Unit) = Switch(this).apply {
        text = label
        isChecked = value
        textSize = 14f
        setTextColor(Palette.TEXT)
        setPadding(ui.dp(4), ui.dp(10), 0, ui.dp(10))
        setOnCheckedChangeListener { _, v -> onChange(v) }
    }

    private fun divider() = View(this).apply {
        setBackgroundColor(Palette.LINE)
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, 1).apply { marginStart = ui.dp(12); marginEnd = ui.dp(12) }
    }

    private fun ago(ts: Long): String {
        val diff = System.currentTimeMillis() - ts
        return if (diff < 60_000) "Just now" else DateUtils.getRelativeTimeSpanString(ts).toString()
    }

    private fun iconFor(name: String, id: String): Int {
        val n = name.lowercase()
        return when {
            id == HUB_DEVICE_ID -> R.drawable.ic_phone
            "browser" in n -> R.drawable.ic_globe
            "iphone" in n || "phone" in n || "pixel" in n -> R.drawable.ic_phone
            "mac" in n || "book" in n || "laptop" in n || "pc" in n -> R.drawable.ic_laptop
            else -> R.drawable.ic_globe
        }
    }

    companion object {
        const val ADB_GRANT = "adb shell pm grant ai.chalkesahil.cliphub android.permission.READ_LOGS"
    }
}
