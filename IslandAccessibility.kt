package com.dynamic.island

import android.accessibilityservice.AccessibilityService
import android.animation.ValueAnimator
import android.app.NotificationManager
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.*
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.PlaybackState
import android.net.Uri
import android.os.*
import android.provider.ContactsContract
import android.provider.Settings
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import android.text.TextUtils
import android.view.*
import android.view.accessibility.AccessibilityEvent
import android.view.animation.OvershootInterpolator
import android.widget.*
import java.text.SimpleDateFormat
import java.util.*

private val GREEN = 0xFF30D158.toInt()
private val ORANGE = 0xFFFF9F0A.toInt()
private val RED = 0xFFFF453A.toInt()
private val DIM = 0xFFAAAAAA.toInt()

/** Animated audio-waveform bars */
private class WaveView(c: Context, val colors: IntArray, val bars: Int = 7) : View(c) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    var active = true
    override fun onDraw(cv: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val gap = w / bars; p.strokeWidth = gap * 0.45f
        val t = SystemClock.uptimeMillis() / 1000.0
        for (i in 0 until bars) {
            val a = if (active) (0.3f + 0.7f * Math.abs(Math.sin(t * 5.0 + i * 1.3) * Math.cos(t * 2.1 + i)).toFloat()) else 0.25f
            p.color = colors[i * colors.size / bars]
            val bh = h * a
            cv.drawLine(gap * (i + .5f), (h - bh) / 2, gap * (i + .5f), (h + bh) / 2, p)
        }
        if (active) postInvalidateOnAnimation()
    }
}

/** Circular progress ring (charging / connected) */
private class RingView(c: Context, val color: Int) : View(c) {
    var pct = 0
    private var shown = 0f
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val rect = RectF()
    override fun onDraw(cv: Canvas) {
        val sw = width * 0.16f; p.strokeWidth = sw
        rect.set(sw / 2, sw / 2, width - sw / 2, height - sw / 2)
        p.color = 0x33FFFFFF; cv.drawArc(rect, 0f, 360f, false, p)
        shown += (pct - shown) * 0.12f
        p.color = color; cv.drawArc(rect, -90f, 360f * shown / 100f, false, p)
        if (Math.abs(pct - shown) > 0.5f) postInvalidateOnAnimation()
    }
}

/**
 * The island lives INSIDE the accessibility service and uses TYPE_ACCESSIBILITY_OVERLAY,
 * so "Display over other apps" permission is NOT needed (works on every Android 7+).
 */
class IslandAccessibility : AccessibilityService() {

    companion object { @Volatile var inst: IslandAccessibility? = null }

    private val h = Handler(Looper.getMainLooper())
    private lateinit var wm: WindowManager
    private lateinit var root: FrameLayout
    private lateinit var lp: WindowManager.LayoutParams
    private var ready = false
    private val bg = GradientDrawable().apply { setColor(Color.BLACK); cornerRadius = 100f }
    private val events = LinkedHashMap<String, IslandEvent>()
    private val clearJobs = HashMap<String, Runnable>()
    private val liveLabels = ArrayList<Pair<TextView, () -> String>>()
    private var progress: ProgressBar? = null
    private var progL: TextView? = null
    private var progR: TextView? = null
    private var anim: ValueAnimator? = null
    private var collapseJob: Runnable? = null
    private var expanded = false
    private var landscape = false
    private var timerEnd = 0L
    private var torchOn = false
    private var recStart = 0L

    // ---------- lifecycle ----------
    override fun onServiceConnected() {
        super.onServiceConnected()
        inst = this; Bus.service = this
        if (ready) { refresh(); return }
        ready = true
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        setupView(); registerReceivers()
        h.postDelayed(tick, 1000)
        render()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}
    override fun onUnbind(intent: Intent?): Boolean { teardown(); return super.onUnbind(intent) }
    override fun onDestroy() { teardown(); super.onDestroy() }

    private fun teardown() {
        if (!ready) return
        ready = false
        h.removeCallbacksAndMessages(null)
        try { unregisterReceiver(rcv) } catch (e: Exception) {}
        try { getSystemService(AudioManager::class.java).unregisterAudioRecordingCallback(recCb) } catch (e: Exception) {}
        try { wm.removeView(root) } catch (e: Exception) {}
        if (inst === this) inst = null
        if (Bus.service === this) Bus.service = null
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        landscape = newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE
        expanded = false
        if (ready) render()
    }

    // ---------- helpers ----------
    private fun dp(v: Float) = (v * resources.displayMetrics.density + 0.5f).toInt()
    private fun dp(v: Int) = dp(v.toFloat())
    private fun sc() = Prefs.int(this, "scale", 100) / 100f
    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_SHORT).show()
    private fun fmt(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return if (s >= 3600) String.format("%d:%02d:%02d", s / 3600, s % 3600 / 60, s % 60) else String.format("%d:%02d", s / 60, s % 60)
    }

    private fun tv(t: String, sp: Float, color: Int = Color.WHITE, bold: Boolean = false) = TextView(this).apply {
        text = t; textSize = sp; setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun lpm(w: Int, hh: Int, wt: Float = 0f, start: Int = 0) =
        LinearLayout.LayoutParams(w, hh, wt).apply { marginStart = dp(start) }

    private fun circle(t: String, color: Int, size: Int, sp: Float, onClick: (() -> Unit)?): TextView = tv(t, sp).apply {
        gravity = Gravity.CENTER
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color) }
        layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
        if (onClick != null) setOnClickListener { onClick() }
    }

    private fun btn(t: String, onClick: () -> Unit): TextView = tv(t, 15f).apply {
        gravity = Gravity.CENTER
        setPadding(dp(8), dp(10), dp(8), dp(10))
        background = GradientDrawable().apply { setColor(0xFF2A2A2E.toInt()); cornerRadius = dp(16).toFloat() }
        setOnClickListener { onClick() }
    }

    private fun row(vararg v: View): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        v.forEach { addView(it, lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) }) }
    }

    private fun iconView(icon: String, d: Drawable?, sizeDp: Int): View =
        if (d != null) ImageView(this).apply { setImageDrawable(d); layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)) }
        else tv(icon, (sizeDp - 6).toFloat())

    private fun art(b: Bitmap?, size: Int, rad: Int): View {
        val bgd = GradientDrawable().apply { setColor(0xFF3A3A3C.toInt()); cornerRadius = dp(rad).toFloat() }
        if (b == null) return tv("🎵", (size / 2).toFloat()).apply {
            gravity = Gravity.CENTER; background = bgd; layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
        }
        return ImageView(this).apply {
            setImageBitmap(b); scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
            background = bgd; outlineProvider = ViewOutlineProvider.BACKGROUND; clipToOutline = true
        }
    }

    private fun mediaArt(mc: MediaController): Bitmap? {
        val m = mc.metadata ?: return null
        return m.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: m.getBitmap(MediaMetadata.METADATA_KEY_ART)
    }

    private fun live(l: TextView, f: () -> String) { liveLabels.add(l to f) }

    private fun buzz() {
        if (!Prefs.get(this, "f_haptic")) return
        try {
            val v = getSystemService(Vibrator::class.java)
            @Suppress("DEPRECATION")
            if (Build.VERSION.SDK_INT >= 26) v.vibrate(VibrationEffect.createOneShot(25, VibrationEffect.DEFAULT_AMPLITUDE)) else v.vibrate(25)
        } catch (e: Exception) {}
    }

    // ---------- public API ----------
    fun refresh() { h.post { if (ready) render() } }

    fun postEvent(e: IslandEvent) {
        h.post {
            if (!ready) return@post
            events.remove(e.id); events[e.id] = e
            clearJobs.remove(e.id)?.let { h.removeCallbacks(it) }
            if (!e.sticky) {
                val r = Runnable { events.remove(e.id); clearJobs.remove(e.id); render() }
                clearJobs[e.id] = r
                h.postDelayed(r, e.durationMs)
            }
            if (e.haptic) buzz()
            render()
        }
    }

    fun clearEvent(id: String) {
        h.post {
            if (!ready) return@post
            events.remove(id)
            clearJobs.remove(id)?.let { h.removeCallbacks(it) }
            render()
        }
    }

    // ---------- window ----------
    private fun setupView() {
        root = FrameLayout(this)
        root.background = bg
        root.outlineProvider = ViewOutlineProvider.BACKGROUND
        root.clipToOutline = true
        lp = WindowManager.LayoutParams(
            dp(110), dp(30), WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        lp.y = dp(Prefs.int(this, "offset", 10))
        val gd = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true
            override fun onSingleTapUp(e: MotionEvent): Boolean { toggle(!expanded); return true }
            override fun onLongPress(e: MotionEvent) { root.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); shade() }
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                if (Math.abs(vy) > Math.abs(vx)) { toggle(vy > 0); return true }
                return false
            }
        })
        root.setOnTouchListener { _, ev ->
            if (ev.action == MotionEvent.ACTION_OUTSIDE) { if (expanded) toggle(false); false } else gd.onTouchEvent(ev)
        }
        wm.addView(root, lp)
    }

    private fun toggle(v: Boolean) { expanded = v; render() }

    private fun animateTo(w: Int, hh: Int, r: Float) {
        anim?.cancel()
        val w0 = lp.width; val h0 = lp.height; val r0 = bg.cornerRadius
        anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 420
            interpolator = OvershootInterpolator(1.0f)   // spring feel like the real island
            addUpdateListener {
                val f = it.animatedValue as Float
                lp.width = (w0 + (w - w0) * f).toInt().coerceAtLeast(1)
                lp.height = (h0 + (hh - h0) * f).toInt().coerceAtLeast(1)
                bg.cornerRadius = (r0 + (r - r0) * f).coerceAtLeast(0f)
                if (root.isAttachedToWindow) { try { wm.updateViewLayout(root, lp); root.invalidateOutline() } catch (e: Exception) {} }
            }
            start()
        }
    }

    // ---------- rendering ----------
    private fun top(): IslandEvent? = events.values.reversed().maxByOrNull { it.priority }
    private fun isPlaying() = Bus.controller?.playbackState?.state == PlaybackState.STATE_PLAYING

    private fun render() {
        collapseJob?.let { h.removeCallbacks(it) }
        liveLabels.clear(); progress = null; progL = null; progR = null
        if (!Prefs.get(this, "on") || (landscape && Prefs.get(this, "f_hide_land"))) { root.visibility = View.GONE; return }
        val ev = top()
        val callIn = ev?.kind == "call_in"
        val idle = !expanded && !callIn && ev == null && timerEnd == 0L && !isPlaying()
        if (idle && !Prefs.get(this, "f_idle")) { root.visibility = View.GONE; return }
        root.visibility = View.VISIBLE

        val s = sc()
        val screenW = resources.displayMetrics.widthPixels
        lp.y = dp(Prefs.int(this, "offset", 10))
        val c = LinearLayout(this)
        val tw: Int; val th: Int; val r: Float
        var wrap = false

        if (callIn && ev != null) {
            buildCallBig(c, ev)
            tw = minOf(dp(360 * s), screenW - dp(16)); th = dp(84 * s); r = th / 2f
        } else if (expanded) {
            buildExpanded(c); wrap = true
            tw = minOf(dp(350), screenW - dp(16))
            c.measure(View.MeasureSpec.makeMeasureSpec(tw, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            th = c.measuredHeight; r = dp(38).toFloat()
            collapseJob = Runnable { toggle(false) }
            h.postDelayed(collapseJob!!, 12000)
        } else {
            val w = buildCompact(c, ev)
            if (w == 0) { tw = dp(110 * s); th = dp(30 * s) }
            else { tw = minOf(dp(w * s), screenW - dp(24)); th = dp(38 * s) }
            r = th / 2f
        }
        root.removeAllViews()
        root.addView(c, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            if (wrap) ViewGroup.LayoutParams.WRAP_CONTENT else ViewGroup.LayoutParams.MATCH_PARENT))
        c.alpha = 0f; c.scaleX = 0.88f; c.scaleY = 0.88f
        c.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(280).setStartDelay(70).start()
        animateTo(tw, th, r)
        updateProgress()
    }

    private fun closeAnd(block: () -> Unit) { block(); expanded = false; render() }

    /** Small pill states, same as the iPhone live-activity styles */
    private fun buildCompact(c: LinearLayout, ev: IslandEvent?): Int {
        c.orientation = LinearLayout.HORIZONTAL; c.gravity = Gravity.CENTER_VERTICAL
        c.setPadding(dp(14), 0, dp(14), 0)
        fun spacer() { c.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f)) }
        if (ev != null) {
            when (ev.kind) {
                "call_on" -> {   // green phone + timer, waveform right
                    c.addView(circle("📞", GREEN, 24, 12f, null))
                    val l = tv(fmt(System.currentTimeMillis() - ev.startMs), 14f, GREEN, true)
                    live(l) { fmt(System.currentTimeMillis() - ev.startMs) }
                    c.addView(l, lpm(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0f, 8))
                    spacer()
                    c.addView(WaveView(this, intArrayOf(GREEN, GREEN, ORANGE, ORANGE), 8), lpm(dp(44), dp(22)))
                    return 230
                }
                "rec" -> {       // red waveform + red timer
                    c.addView(WaveView(this, intArrayOf(RED), 9), lpm(dp(48), dp(22)))
                    spacer()
                    val l = tv(fmt(System.currentTimeMillis() - ev.startMs), 14f, RED, true)
                    live(l) { fmt(System.currentTimeMillis() - ev.startMs) }
                    c.addView(l)
                    return 230
                }
                "charge", "bt" -> {   // icon left, progress ring right
                    c.addView(tv(ev.icon, 16f))
                    c.addView(tv(ev.title, 13f), lpm(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0f, 8))
                    spacer()
                    c.addView(RingView(this, if (ev.value in 0..20) RED else GREEN).apply { pct = if (ev.value < 0) 100 else ev.value }, lpm(dp(22), dp(22)))
                    return 220
                }
                "unlock" -> { c.gravity = Gravity.CENTER; c.addView(tv(ev.icon, 16f)); return 120 }
            }
            c.addView(iconView(ev.icon, ev.iconDrawable, 20))
            val t = tv(ev.title, 13f).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
            c.addView(t, lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f, 8))
            return 230
        }
        if (timerEnd > 0) {      // live-activity style timer
            c.addView(circle("⏱", ORANGE, 24, 12f, null))
            c.addView(tv("Timer", 13f), lpm(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0f, 8))
            spacer()
            val l = tv(fmt(timerEnd - System.currentTimeMillis()), 14f, ORANGE, true)
            live(l) { fmt(timerEnd - System.currentTimeMillis()) }
            c.addView(l)
            return 230
        }
        val mc = Bus.controller
        if (Prefs.get(this, "f_media") && mc != null && isPlaying()) {   // album thumb left, equalizer right
            c.addView(art(mediaArt(mc), 24, 6))
            spacer()
            c.addView(WaveView(this, intArrayOf(Color.WHITE), 5), lpm(dp(26), dp(20)))
            return 200
        }
        return 0
    }

    /** Big incoming call card: avatar, name, red decline, green answer */
    private fun buildCallBig(c: LinearLayout, ev: IslandEvent) {
        c.orientation = LinearLayout.HORIZONTAL; c.gravity = Gravity.CENTER_VERTICAL
        c.setPadding(dp(16), 0, dp(16), 0)
        val ini = ev.title.firstOrNull { it.isLetter() }?.uppercase() ?: "☎"
        c.addView(circle(ini, 0xFF8E8E93.toInt(), 52, 22f, null))
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(tv(if (ev.sub.isNotEmpty()) ev.sub else "mobile", 12f, DIM))
        col.addView(tv(ev.title, 17f, bold = true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
        c.addView(col, lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f, 12))
        ev.actions.forEachIndexed { i, a ->
            val decline = i == 0
            val b = circle("📞", if (decline) RED else GREEN, 52, 22f) { closeAnd { a.run(); events.remove(ev.id) } }
            if (decline) b.rotation = 135f
            (b.layoutParams as LinearLayout.LayoutParams).marginStart = dp(10)
            c.addView(b)
        }
    }

    private fun buildExpanded(c: LinearLayout) {
        c.orientation = LinearLayout.VERTICAL
        c.setPadding(dp(16), dp(14), dp(16), dp(12))
        val evs = events.values.filter { it.id != "media" && it.kind != "unlock" }.reversed().take(3)
        for (e in evs) {
            val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            head.addView(iconView(e.icon, e.iconDrawable, 28))
            val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            col.addView(tv(e.title, 15f, bold = true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
            if (e.sub.isNotEmpty()) col.addView(tv(e.sub, 13f, DIM).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
            head.addView(col, lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f, 10))
            c.addView(head)
            if (e.actions.isNotEmpty())
                c.addView(row(*e.actions.map { a -> btn(a.label) { closeAnd { a.run(); events.remove(e.id) } } }.toTypedArray()))
            c.addView(View(this), LinearLayout.LayoutParams(1, dp(8)))
        }
        val mc = Bus.controller
        val hasMedia = Prefs.get(this, "f_media") && mc != null && mc.metadata != null
        if (mc != null && hasMedia) buildMusic(c, mc)
        else if (evs.isEmpty()) {
            c.addView(tv(SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date()), 34f, bold = true))
            c.addView(tv(SimpleDateFormat("EEEE, d MMM", Locale.getDefault()).format(Date()), 13f, DIM))
            c.addView(View(this), LinearLayout.LayoutParams(1, dp(8)))
        }
        if (hasMedia) {
            c.addView(row(btn("⏱") { startTimer(5) }, btn("🔦") { torch() }, btn("🔔") { closeAnd { shade() } },
                btn("⚙") { closeAnd { quickSettings() } }, btn("📸") { closeAnd { global(AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT) } }))
            return
        }
        if (timerEnd > 0) {
            val l = tv(fmt(timerEnd - System.currentTimeMillis()), 20f, ORANGE, true).apply { gravity = Gravity.CENTER }
            live(l) { fmt(timerEnd - System.currentTimeMillis()) }
            c.addView(row(l, btn("⏹ Stop timer") { timerEnd = 0; render() }))
        } else {
            c.addView(row(btn("⏱ 1m") { startTimer(1) }, btn("⏱ 5m") { startTimer(5) }, btn("⏱ 10m") { startTimer(10) }))
        }
        c.addView(row(btn("🔦") { torch() }, btn("📶") { closeAnd { openPanel(true) } }, btn("🔊") { closeAnd { openPanel(false) } },
            btn("☀") { brightness() }, btn("🌙") { dnd() }))
        c.addView(row(btn("🔔") { closeAnd { shade() } }, btn("⚙") { closeAnd { quickSettings() } },
            btn("📸") { closeAnd { global(AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT) } },
            btn("🔒") { closeAnd { global(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN) } },
            btn("🏝") { closeAnd { startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }))
    }

    /** Music card: art, title/artist, waveform, progress with times, big controls */
    private fun buildMusic(c: LinearLayout, mc: MediaController) {
        val m = mc.metadata ?: return
        val playing = mc.playbackState?.state == PlaybackState.STATE_PLAYING
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(art(mediaArt(mc), 64, 14))
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(tv(m.getString(MediaMetadata.METADATA_KEY_TITLE) ?: "Unknown", 17f, bold = true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
        col.addView(tv(m.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: "", 15f, DIM).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
        head.addView(col, lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f, 12))
        head.addView(WaveView(this, intArrayOf(Color.WHITE), 5).apply { active = playing }, lpm(dp(28), dp(24)))
        c.addView(head)

        val pr = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        progL = tv("0:00", 11f, DIM); progR = tv("-0:00", 11f, DIM)
        val pb = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            try {
                progressTintList = ColorStateList.valueOf(Color.WHITE)
                progressBackgroundTintList = ColorStateList.valueOf(0x44FFFFFF)
            } catch (e: Exception) {}
        }
        progress = pb
        pr.addView(progL); pr.addView(pb, lpm(0, dp(8), 1f, 8)); pr.addView(progR, lpm(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0f, 8))
        c.addView(pr, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })

        fun ctl(t: String, sp: Float, f: () -> Unit) = tv(t, sp).apply {
            gravity = Gravity.CENTER; setPadding(0, dp(6), 0, dp(6)); setOnClickListener { f() }
        }
        c.addView(row(
            ctl("⏮", 28f) { mc.transportControls.skipToPrevious() },
            ctl(if (playing) "⏸" else "▶", 36f) { if (playing) mc.transportControls.pause() else mc.transportControls.play() },
            ctl("⏭", 28f) { mc.transportControls.skipToNext() },
            ctl("📡", 22f) { closeAnd { openPanel(false) } }
        ))
        c.addView(View(this), LinearLayout.LayoutParams(1, dp(4)))
    }

    private fun updateProgress() {
        val p = progress ?: return
        val mc = Bus.controller ?: return
        val dur = mc.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
        val st = mc.playbackState ?: return
        if (dur <= 0) return
        var pos = st.position
        if (st.state == PlaybackState.STATE_PLAYING)
            pos += ((SystemClock.elapsedRealtime() - st.lastPositionUpdateTime) * st.playbackSpeed).toLong()
        pos = pos.coerceIn(0, dur)
        p.progress = (pos * 1000 / dur).toInt()
        progL?.text = fmt(pos); progR?.text = "-" + fmt(dur - pos)
    }

    private val tick = object : Runnable {
        override fun run() {
            if (timerEnd > 0 && timerEnd - System.currentTimeMillis() <= 0) {
                timerEnd = 0
                postEvent(IslandEvent("timer", "⏰", "Timer khatam!", "", durationMs = 8000, priority = 5))
            }
            liveLabels.forEach { it.first.text = it.second() }
            updateProgress()
            h.postDelayed(this, 1000)
        }
    }

    // ---------- quick actions ----------
    private fun startTimer(min: Int) { timerEnd = System.currentTimeMillis() + min * 60_000L; expanded = false; render() }

    private fun torch() {
        try {
            val cm = getSystemService(CameraManager::class.java)
            val id = cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true } ?: return
            torchOn = !torchOn
            cm.setTorchMode(id, torchOn)
        } catch (e: Exception) { toast("Torch nahi chal paya") }
    }

    private fun brightness() {
        if (!Settings.System.canWrite(this)) { toast("App me 'Write settings' permission do"); return }
        val cur = Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128)
        val next = when { cur < 70 -> 128; cur < 150 -> 255; else -> 30 }
        Settings.System.putInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
        Settings.System.putInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS, next)
        toast("Brightness ${next * 100 / 255}%")
    }

    private fun dnd() {
        val nm = getSystemService(NotificationManager::class.java)
        if (!nm.isNotificationPolicyAccessGranted) { toast("App me DND access permission do"); return }
        val on = nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
        nm.setInterruptionFilter(if (on) NotificationManager.INTERRUPTION_FILTER_ALL else NotificationManager.INTERRUPTION_FILTER_NONE)
        toast(if (on) "DND band" else "DND chalu")
    }

    private fun openPanel(wifi: Boolean) {
        val action = if (Build.VERSION.SDK_INT >= 29)
            (if (wifi) Settings.Panel.ACTION_INTERNET_CONNECTIVITY else Settings.Panel.ACTION_VOLUME)
        else (if (wifi) Settings.ACTION_WIFI_SETTINGS else Settings.ACTION_SOUND_SETTINGS)
        try { startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: Exception) {}
    }

    private fun quickSettings() = global(GLOBAL_ACTION_QUICK_SETTINGS)
    private fun shade() = global(GLOBAL_ACTION_NOTIFICATIONS)
    private fun global(a: Int) { if (!performGlobalAction(a)) toast("Ye is Android version par supported nahi") }

    // ---------- system broadcasts ----------
    private fun battery() = getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)

    private fun contactName(n: String?): String? {
        if (n.isNullOrEmpty()) return null
        if (checkSelfPermission(android.Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return n
        val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(n))
        try {
            contentResolver.query(uri, arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) return it.getString(0)
            }
        } catch (e: Exception) {}
        return n
    }

    @Suppress("DEPRECATION")
    private fun answer() { try { getSystemService(TelecomManager::class.java).acceptRingingCall() } catch (t: Throwable) { toast("Answer permission do") } }

    @Suppress("DEPRECATION")
    private fun decline() { try { getSystemService(TelecomManager::class.java).endCall() } catch (t: Throwable) { toast("Call permission do") } }

    private val recCb = object : AudioManager.AudioRecordingCallback() {
        override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>?) {
            if (!Prefs.get(this@IslandAccessibility, "f_rec")) return
            val rec = !configs.isNullOrEmpty()
            if (rec && recStart == 0L) {
                recStart = System.currentTimeMillis()
                postEvent(IslandEvent("rec", "🎙", "Recording", kind = "rec", startMs = recStart, sticky = true, priority = 4, haptic = false))
            } else if (!rec && recStart != 0L) { recStart = 0; clearEvent("rec") }
        }
    }

    private val rcv = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                Intent.ACTION_POWER_CONNECTED -> if (Prefs.get(c, "f_charge")) { val b = battery()
                    postEvent(IslandEvent("chg", "⚡", "$b%", kind = "charge", value = b)) }
                Intent.ACTION_POWER_DISCONNECTED -> if (Prefs.get(c, "f_charge")) { val b = battery()
                    postEvent(IslandEvent("chg", "🔋", "$b%", kind = "charge", value = b)) }
                Intent.ACTION_BATTERY_LOW -> if (Prefs.get(c, "f_charge")) { val b = battery()
                    postEvent(IslandEvent("low", "🪫", "Battery low", kind = "charge", value = b, priority = 3, durationMs = 6000)) }
                Intent.ACTION_USER_PRESENT -> if (Prefs.get(c, "f_lock")) postEvent(IslandEvent("unlock", "🔓", "", kind = "unlock", durationMs = 1400, haptic = false))
                Intent.ACTION_AIRPLANE_MODE_CHANGED ->
                    if (Prefs.get(c, "f_air")) postEvent(IslandEvent("air", "✈️", "Airplane mode", if (i.getBooleanExtra("state", false)) "On" else "Off"))
                Intent.ACTION_HEADSET_PLUG ->
                    if (Prefs.get(c, "f_bt")) postEvent(IslandEvent("hs", "🎧", "Headphones", kind = "bt", value = 100))
                BluetoothDevice.ACTION_ACL_CONNECTED, BluetoothDevice.ACTION_ACL_DISCONNECTED -> if (Prefs.get(c, "f_bt")) {
                    val d: BluetoothDevice? = if (Build.VERSION.SDK_INT >= 33)
                        i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                    else @Suppress("DEPRECATION") i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                    val name = try { d?.name } catch (e: SecurityException) { null } ?: "Bluetooth"
                    val on = i.action == BluetoothDevice.ACTION_ACL_CONNECTED
                    postEvent(IslandEvent("bt", "🎧", name, kind = "bt", value = if (on) 100 else 0))
                }
                AudioManager.RINGER_MODE_CHANGED_ACTION -> if (Prefs.get(c, "f_ringer")) {
                    val (ic, t) = when (i.getIntExtra(AudioManager.EXTRA_RINGER_MODE, -1)) {
                        AudioManager.RINGER_MODE_SILENT -> "🔕" to "Silent"
                        AudioManager.RINGER_MODE_VIBRATE -> "📳" to "Vibrate"
                        else -> "🔔" to "Ring"
                    }
                    postEvent(IslandEvent("ring", ic, t))
                }
                "android.media.VOLUME_CHANGED_ACTION" -> if (Prefs.get(c, "f_volume") &&
                    i.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1) == AudioManager.STREAM_MUSIC) {
                    val am = getSystemService(AudioManager::class.java)
                    val pct = am.getStreamVolume(AudioManager.STREAM_MUSIC) * 100 / am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                    postEvent(IslandEvent("vol", "🔊", "Volume $pct%", kind = "charge", value = pct, durationMs = 1500, haptic = false))
                }
                "android.intent.action.PHONE_STATE" -> if (Prefs.get(c, "f_call")) {
                    @Suppress("DEPRECATION") val num = i.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER)
                    when (i.getStringExtra(TelephonyManager.EXTRA_STATE)) {
                        TelephonyManager.EXTRA_STATE_RINGING -> postEvent(IslandEvent("call", "📞", contactName(num) ?: "Incoming call", "mobile",
                            kind = "call_in", actions = listOf(Action("decline") { decline() }, Action("answer") { answer() }),
                            sticky = true, priority = 10))
                        TelephonyManager.EXTRA_STATE_OFFHOOK -> postEvent(IslandEvent("call", "📞", "On call", "",
                            kind = "call_on", startMs = System.currentTimeMillis(),
                            actions = listOf(Action("End call") { decline() }), sticky = true, priority = 10))
                        TelephonyManager.EXTRA_STATE_IDLE -> clearEvent("call")
                    }
                }
            }
        }
    }

    private fun registerReceivers() {
        val f = IntentFilter().apply {
            addAction(Intent.ACTION_POWER_CONNECTED); addAction(Intent.ACTION_POWER_DISCONNECTED)
            addAction(Intent.ACTION_BATTERY_LOW); addAction(Intent.ACTION_AIRPLANE_MODE_CHANGED)
            addAction(Intent.ACTION_HEADSET_PLUG); addAction(Intent.ACTION_USER_PRESENT)
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED); addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(AudioManager.RINGER_MODE_CHANGED_ACTION)
            addAction("android.media.VOLUME_CHANGED_ACTION")
            addAction("android.intent.action.PHONE_STATE")
        }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(rcv, f, Context.RECEIVER_EXPORTED) else registerReceiver(rcv, f)
        try { getSystemService(AudioManager::class.java).registerAudioRecordingCallback(recCb, h) } catch (e: Exception) {}
    }
}
