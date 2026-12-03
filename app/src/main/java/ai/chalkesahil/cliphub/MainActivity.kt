package ai.chalkesahil.cliphub

import ai.chalkesahil.cliphub.core.HubServer
import ai.chalkesahil.cliphub.core.Mode
import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.format.DateUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

/** Hub control screen. Built in code to keep the app free of extra libraries. */
class MainActivity : Activity() {
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var root: LinearLayout
    private lateinit var codeView: TextView
    private lateinit var codeHint: TextView
    private val refresh: () -> Unit = { render() }
    private val tick = object : Runnable {
        override fun run() {
            updateCode()
            ui.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        HubRuntime.init(this)
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(28), dp(20), dp(40))
        }
        setContentView(ScrollView(this).apply { addView(root) })
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        if (HubRuntime.server == null) HubService.start(this)
    }

    override fun onResume() {
        super.onResume()
        HubRuntime.addListener(refresh)
        render()
        ui.post(tick)
        // Picks up a READ_LOGS grant made over ADB while the app was in the background.
        if (HubRuntime.server != null) HubService.start(this, HubService.ACTION_REFRESH_CAPTURE)
    }

    override fun onPause() {
        HubRuntime.removeListener(refresh)
        ui.removeCallbacks(tick)
        super.onPause()
    }

    private fun render() {
        root.removeAllViews()
        val running = HubRuntime.server != null
        val ip = HubRuntime.lanAddress(this)

        root.addView(text("Clip Hub", 28f, bold = true))
        root.addView(
            text(
                if (running) "Running at http://${ip ?: "?"}:${HubServer.DEFAULT_PORT}" else "Stopped",
                14f, color = if (running) GREEN else MUTED,
            ).apply { setTextIsSelectable(true) },
        )
        root.addView(button(if (running) "Stop hub" else "Start hub", primary = !running) {
            if (running) HubService.stop(this) else HubService.start(this)
            ui.postDelayed({ render() }, 400)
        })

        section("Pair a device")
        codeView = text("", 40f, bold = true, mono = true, color = ACCENT).apply { gravity = Gravity.CENTER }
        codeHint = text("", 13f, color = MUTED).apply { gravity = Gravity.CENTER }
        root.addView(card(codeView, codeHint))
        root.addView(text("Enter this code in the Mac app, or open the address above in any browser.", 13f, color = MUTED))
        updateCode()

        section("Devices")
        val devices = HubRuntime.devices.list()
        if (devices.isEmpty()) root.addView(text("No devices paired yet.", 14f, color = MUTED))
        devices.forEach { d ->
            val seen = DateUtils.getRelativeTimeSpanString(d.lastSeen).toString()
            root.addView(row(d.name, "${d.mode.label}  ·  seen $seen") { editDevice(d.id, d.name, d.mode) })
        }

        section("Copies made on this phone")
        val logs = HubRuntime.hasReadLogs(this)
        val overlay = HubRuntime.hasOverlay(this)
        root.addView(check("Log access (READ_LOGS)", logs))
        root.addView(check("Display over other apps", overlay))
        if (logs && running && HubRuntime.autoCapture(this)) {
            root.addView(
                text(
                    if (HubService.captureConfirmed()) "Copy detection is on."
                    else "Copy detection confirms itself on your first copy. If Android asks for log access, tap \"Allow one-time access\".",
                    13f, color = MUTED,
                ),
            )
        }
        if (!logs) {
            root.addView(text("Run once from a computer:", 13f, color = MUTED))
            root.addView(
                text(ADB_GRANT, 12f, mono = true).apply {
                    setTextIsSelectable(true)
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                    background = rounded(PANEL)
                },
            )
        }
        if (!overlay) {
            root.addView(button("Allow display over other apps") {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            })
        }
        root.addView(switch("Send phone copies automatically", HubRuntime.autoCapture(this)) {
            HubRuntime.setAutoCapture(this, it)
            if (HubRuntime.server != null) HubService.start(this, HubService.ACTION_REFRESH_CAPTURE)
        })
        root.addView(text("Without log access, use the Share sheet, the text selection menu or the \"Send clipboard\" Quick Settings tile.", 13f, color = MUTED))

        section("Settings")
        root.addView(switch("Put incoming clips on this phone's clipboard", HubRuntime.writeIncoming(this)) {
            HubRuntime.setWriteIncoming(this, it)
        })
        root.addView(switch("Start hub when the phone boots", HubRuntime.runOnBoot(this)) {
            HubRuntime.setRunOnBoot(this, it)
        })
        val pm = getSystemService(PowerManager::class.java)
        if (!pm.isIgnoringBatteryOptimizations(packageName)) {
            root.addView(button("Keep running in the background (battery)") {
                startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
            })
        }

        section("History")
        val clips = HubRuntime.store.list(15)
        if (clips.isEmpty()) root.addView(text("Nothing yet.", 14f, color = MUTED))
        clips.forEach { c ->
            val label = c.text.replace('\n', ' ').take(120)
            val meta = "${c.deviceName}  ·  ${DateUtils.getRelativeTimeSpanString(c.ts)}"
            root.addView(row(label, meta) {
                HubRuntime.muteCaptureUntil = System.currentTimeMillis() + 2500
                getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(HubRuntime.CLIP_LABEL, c.text))
                Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show()
            })
        }
        root.addView(button("Clear history") {
            AlertDialog.Builder(this)
                .setMessage("Delete every clip stored on this phone?")
                .setPositiveButton("Clear") { _, _ -> HubRuntime.clearHistory() }
                .setNegativeButton("Cancel", null)
                .show()
        })
    }

    private fun updateCode() {
        if (!::codeView.isInitialized) return
        val devices = HubRuntime.devices
        if (devices.isLocked()) {
            codeView.text = "------"
            codeHint.text = "Too many wrong codes. Try again in a moment."
            return
        }
        val code = devices.currentCode()
        codeView.text = "${code.substring(0, 3)} ${code.substring(3)}"
        val left = ((devices.codeExpiresAt() - System.currentTimeMillis()) / 1000).coerceAtLeast(0)
        codeHint.text = "New code in ${left / 60}:${"%02d".format(left % 60)}"
    }

    private fun editDevice(id: String, name: String, current: Mode) {
        val modes = Mode.entries
        AlertDialog.Builder(this)
            .setTitle(name)
            .setSingleChoiceItems(modes.map { it.label }.toTypedArray(), modes.indexOf(current)) { dlg, which ->
                HubRuntime.devices.setMode(id, modes[which])
                HubRuntime.server?.dropSocketsNotAllowed()
                dlg.dismiss()
            }
            .setNeutralButton("Unpair") { _, _ ->
                HubRuntime.devices.remove(id)
                HubRuntime.server?.dropSocketsNotAllowed()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    // View helpers

    private fun section(title: String) {
        root.addView(text(title.uppercase(), 12f, bold = true, color = MUTED).apply {
            letterSpacing = 0.08f
            setPadding(0, dp(28), 0, dp(8))
        })
    }

    private fun text(s: String, size: Float, bold: Boolean = false, mono: Boolean = false, color: Int = TEXT) =
        TextView(this).apply {
            text = s
            setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
            setTextColor(color)
            typeface = Typeface.create(if (mono) Typeface.MONOSPACE else Typeface.DEFAULT, if (bold) Typeface.BOLD else Typeface.NORMAL)
            setPadding(0, dp(4), 0, dp(4))
        }

    private fun card(vararg children: View) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(16), dp(16), dp(16))
        background = rounded(PANEL)
        children.forEach { addView(it) }
    }

    private fun row(title: String, meta: String, onClick: () -> Unit) = card(
        text(title, 15f).apply { maxLines = 3 },
        text(meta, 12f, color = MUTED),
    ).apply {
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(8) }
        setOnClickListener { onClick() }
    }

    private fun check(label: String, ok: Boolean) =
        text((if (ok) "✓  " else "✗  ") + label, 15f, color = if (ok) GREEN else BAD)

    private fun switch(label: String, value: Boolean, onChange: (Boolean) -> Unit) = Switch(this).apply {
        text = label
        isChecked = value
        setTextColor(TEXT)
        setPadding(0, dp(10), 0, dp(10))
        setOnCheckedChangeListener { _, v -> onChange(v) }
    }

    private fun button(label: String, primary: Boolean = false, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        setTextColor(if (primary) ACCENT_INK else TEXT)
        background = rounded(if (primary) ACCENT else BUTTON)
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) }
        setOnClickListener { onClick() }
    }

    private fun rounded(color: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(14).toFloat()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    companion object {
        private const val TEXT = 0xFFF2F2F0.toInt()
        private const val MUTED = 0xFF8D8D93.toInt()
        private const val PANEL = 0xFF151517.toInt()
        private const val BUTTON = 0xFF232327.toInt()
        private const val ACCENT = 0xFFFF7A1A.toInt()
        private const val ACCENT_INK = 0xFF1A0D02.toInt()
        private const val GREEN = 0xFF4ADE80.toInt()
        private const val BAD = 0xFFF87171.toInt()
        const val ADB_GRANT = "adb shell pm grant ai.chalkesahil.cliphub android.permission.READ_LOGS"
    }
}
