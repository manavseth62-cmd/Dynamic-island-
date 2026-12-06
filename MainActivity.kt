package com.dynamic.island

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private fun dp(v: Int) = (v * resources.displayMetrics.density + 0.5f).toInt()
    private fun pkgUri() = Uri.parse("package:$packageName")
    private fun go(i: Intent) {
        try { startActivity(i) } catch (e: Exception) { Toast.makeText(this, "Open nahi ho paya", Toast.LENGTH_SHORT).show() }
    }

    override fun onResume() { super.onResume(); setContentView(buildUi()) }

    private fun runtimePerms(): List<String> {
        val l = mutableListOf(Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.ANSWER_PHONE_CALLS, Manifest.permission.READ_CONTACTS, Manifest.permission.CAMERA)
        if (Build.VERSION.SDK_INT >= 26) l += Manifest.permission.READ_PHONE_NUMBERS
        if (Build.VERSION.SDK_INT >= 31) l += Manifest.permission.BLUETOOTH_CONNECT
        if (Build.VERSION.SDK_INT >= 33) l += Manifest.permission.POST_NOTIFICATIONS
        return l
    }

    private fun label(t: String, sp: Float = 14f, color: Int = Color.LTGRAY, bold: Boolean = false) = TextView(this).apply {
        text = t; textSize = sp; setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
        setPadding(0, dp(6), 0, dp(2))
    }

    private fun button(t: String, onClick: () -> Unit) = Button(this).apply {
        text = t; isAllCaps = false; setOnClickListener { onClick() }
    }

    private fun sw(col: LinearLayout, text: String, key: String, def: Boolean = true) {
        col.addView(Switch(this).apply {
            this.text = text; textSize = 15f
            isChecked = Prefs.get(this@MainActivity, key, def)
            setPadding(0, dp(6), 0, dp(6))
            setOnCheckedChangeListener { _, v -> Prefs.set(this@MainActivity, key, v); Bus.refresh() }
        })
    }

    private fun seek(col: LinearLayout, text: String, key: String, lo: Int, hi: Int, def: Int) {
        val t = label("$text: ${Prefs.int(this, key, def)}")
        col.addView(t)
        col.addView(SeekBar(this).apply {
            max = hi - lo
            progress = Prefs.int(this@MainActivity, key, def) - lo
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) {
                    val v = p + lo
                    Prefs.setInt(this@MainActivity, key, v); t.text = "$text: $v"; Bus.refresh()
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        })
    }

    private fun perm(col: LinearLayout, name: String, ok: Boolean, onClick: () -> Unit) {
        col.addView(button((if (ok) "✅  " else "❌  ") + name, onClick))
    }

    private fun buildUi(): View {
        val sv = ScrollView(this)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(36), dp(18), dp(48)) }
        sv.addView(col)

        col.addView(label("🏝️ Dynamic Island", 28f, Color.WHITE, true))
        col.addView(label("Kisi bhi Android phone par iPhone jaisa Dynamic Island"))

        val on = IslandAccessibility.inst != null
        col.addView(label(if (on) "✅ Island chalu hai" else "❌ Island band hai. Neeche Accessibility allow karo", 15f,
            if (on) Color.GREEN else Color.rgb(255, 130, 110), true))
        sw(col, "Island ON / OFF", "on")
        col.addView(label("Is app ko 'Display over other apps' permission ki zarurat NAHI hai. Island Accessibility ke through chalta hai.", 12f))
        col.addView(button("📞  Test incoming-call design (demo)") {
            val demo = { Toast.makeText(this, "Ye sirf demo hai. Real call controls asli incoming call par kaam karenge.", Toast.LENGTH_SHORT).show() }
            Bus.post(IslandEvent("test_call", "📞", "Demo caller", "Incoming call preview", kind = "call_in",
                actions = listOf(Action("decline", demo), Action("answer", demo)), sticky = true, priority = 10))
        })
        col.addView(button("🎙  Test recording (6 sec)") {
            Bus.post(IslandEvent("test_rec", "🎙", "Recording", kind = "rec", startMs = System.currentTimeMillis(),
                durationMs = 6000, priority = 4, haptic = false))
        })
        col.addView(button("🎉  Test event dikhao") {
            Bus.post(IslandEvent("test", "🏝", "Dynamic Island", "Sab kuch kaam kar raha hai! Tap karke expand karo.",
                actions = listOf(Action("👍 Mast") {}), durationMs = 6000, priority = 2))
        })

        col.addView(label("Permissions (tap karke allow karo)", 18f, Color.WHITE, true))
        val nm = getSystemService(NotificationManager::class.java)
        val pm = getSystemService(PowerManager::class.java)
        col.addView(button("🔓  Restricted settings allow karo (Android 13)") {
            go(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri())) })
        col.addView(label("Android 13 me sideload app ka Accessibility / Notification access grey ho to: yahan App info > upar teen dot (⋮) > 'Allow restricted settings' dabao, phir wapas Accessibility me jao.", 12f))
        perm(col, "Notification access (notifications + music)",
            Settings.Secure.getString(contentResolver, "enabled_notification_listeners")?.contains(packageName) == true) {
            go(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
        perm(col, "Accessibility (shade, screenshot, lock)", IslandAccessibility.inst != null) {
            go(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        perm(col, "Calls, contacts, flashlight, Bluetooth, notifications", runtimePerms().all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) {
            requestPermissions(runtimePerms().toTypedArray(), 1) }
        perm(col, "Write settings (brightness)", Settings.System.canWrite(this)) {
            go(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, pkgUri())) }
        perm(col, "Do Not Disturb access", nm.isNotificationPolicyAccessGranted) {
            go(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)) }
        perm(col, "Battery optimization off (background me chalta rahe)", pm.isIgnoringBatteryOptimizations(packageName)) {
            go(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkgUri())) }

        col.addView(label("Features", 18f, Color.WHITE, true))
        sw(col, "🔔 Notifications", "f_notif")
        sw(col, "🎵 Music controls + album art", "f_media")
        sw(col, "📞 Calls (answer / decline)", "f_call")
        sw(col, "⚡ Charging + low battery", "f_charge")
        sw(col, "🎧 Bluetooth / headphones", "f_bt")
        sw(col, "🔔 Ring / Silent / Vibrate", "f_ringer")
        sw(col, "🔊 Volume", "f_volume")
        sw(col, "✈️ Airplane mode", "f_air")
        sw(col, "🔓 Unlock animation", "f_lock")
        sw(col, "🎙 Recording indicator", "f_rec")
        sw(col, "📳 Haptic vibration", "f_haptic")
        sw(col, "Hamesha chhota pill dikhao (idle)", "f_idle")
        sw(col, "Landscape me chhupao", "f_hide_land")
        col.addView(label("Auto-start: Accessibility service ON rehne par Android reboot ke baad ise khud reconnect karta hai. Iske liye alag toggle ki zarurat nahi.", 12f))

        col.addView(label("Look", 18f, Color.WHITE, true))
        seek(col, "Size %", "scale", 70, 140, 100)
        seek(col, "Upar se doori (dp)", "offset", 0, 60, 10)

        col.addView(label("Tip: Notch/camera ke upar island set karne ke liye 'Upar se doori' adjust karo.", 12f))
        return sv
    }
}
