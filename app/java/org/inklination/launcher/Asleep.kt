package org.inklination.launcher

import android.annotation.SuppressLint
import android.app.Activity
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.*
import android.os.BatteryManager
import android.os.Bundle
import android.text.TextPaint
import android.view.*
import java.util.Date

/** Puts [AsleepActivity] in front as the screen goes off, so that it is there when the tablet wakes. */
@SuppressLint("StaticFieldLeak")
object Asleep {
    private var on = false
    /** Android 11 does not let even the home app open a screen once the tablet is off. */
    val works = android.os.Build.VERSION.SDK_INT >= 31
    fun watch(c: Context) {
        if (on || !works) return
        on = true
        // Android only tells receivers that a running app has registered about the screen.
        c.applicationContext.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                if (Prefs.lock == "off" || !Prefs.greet) return
                try { c.startActivity(Intent(c, AsleepActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_NO_USER_ACTION)) }
                catch (e: RuntimeException) { android.util.Log.w("Inklination", "lock screen not shown: ${e.javaClass.simpleName}") }
            }
        }, IntentFilter(Intent.ACTION_SCREEN_OFF))
    }
}

/**
 * A lock screen for those who turn it on: the chosen picture with the time and the battery. It lies over Android's own, which many
 * e-ink tablets draw without the wallpaper. A tap, a swipe or a page button goes on, and asks for the PIN if there is one.
 */
class AsleepActivity : Activity() {
    private lateinit var face: Face
    private val ticks = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) { face.check(); face.invalidate() } }

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        Prefs.init(this); Theme.load(this); Local.ready()
        requestedOrientation = when (Prefs.turn) { "portrait" -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT; "landscape" -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE; else -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
        face = Face(this)
        setContentView(face)
        registerReceiver(ticks, IntentFilter().apply { addAction(Intent.ACTION_TIME_TICK); addAction(Intent.ACTION_TIME_CHANGED); addAction(Intent.ACTION_BATTERY_CHANGED) })
    }
    /** The tablet may have slept past midnight, or been read on elsewhere. */
    override fun onStart() { super.onStart(); face.check() }
    override fun onNewIntent(i: Intent?) { super.onNewIntent(i); face.renew() }
    override fun onDestroy() { if (::face.isInitialized) unregisterReceiver(ticks); super.onDestroy() }
    override fun onWindowFocusChanged(has: Boolean) {
        super.onWindowFocusChanged(has)
        if (has) window.insetsController?.let { it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE; it.hide(WindowInsets.Type.systemBars()) }
    }

    private fun wake() {
        val k = getSystemService(KeyguardManager::class.java)
        if (!k.isKeyguardLocked) return leave()
        k.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
            override fun onDismissSucceeded() = leave()
            override fun onDismissError() = leave()
        })
    }
    @Suppress("DEPRECATION")
    private fun leave() { finishAndRemoveTask(); overridePendingTransition(0, 0) }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onBackPressed() = wake()
    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (e.keyCode !in listOf(KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_SPACE)) return super.dispatchKeyEvent(e)
        if (e.action == KeyEvent.ACTION_UP) wake()
        return true
    }

    private inner class Face(c: Context) : View(c) {
        private var art: Bitmap? = null
        private val p = TextPaint(Paint.ANTI_ALIAS_FLAG)
        init { isClickable = true; isFocusable = true; contentDescription = "Lock screen. Tap to go on."; setOnClickListener { wake() } }
        private var from: PointF? = null
        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            // A swipe ends outside what counts as a tap.
            if (e.actionMasked == MotionEvent.ACTION_DOWN) from = PointF(e.x, e.y)
            else if (e.actionMasked == MotionEvent.ACTION_UP) from?.let { if (Math.hypot((e.x - it.x).toDouble(), (e.y - it.y).toDouble()) > 40 * resources.displayMetrics.density) { from = null; wake(); return true } }
            return super.onTouchEvent(e)
        }
        private var shown = ""
        fun renew() { art = null; invalidate() }
        fun check() { if (art != null && shown != LockArt.stamp()) renew() }
        override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { super.onSizeChanged(w, h, ow, oh); renew() }
        private fun draw(w: Int, h: Int): Bitmap {
            val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val g = Canvas(out); g.drawColor(WHITE)
            shown = LockArt.stamp()
            val b = try { LockArt.whole(Prefs.lock, w, h) } catch (e: RuntimeException) { null }
            if (b != null) g.drawBitmap(b, 0f, 0f, null) else LockArt.scene(g, w.toFloat(), h.toFloat())
            return out
        }
        override fun onDraw(g: Canvas) {
            val w = width; val h = height
            if (w == 0 || h == 0) return
            val u = minOf(w, h) / 100f
            val strip = (u * 19).toInt()
            val a = art ?: draw(w, h - strip).also { art = it }
            g.drawColor(WHITE); g.drawBitmap(a, 0f, 0f, null)
            val top = (h - strip).toFloat()
            p.color = BLACK; g.drawRect(0f, top, w.toFloat(), top + u * .5f, p)
            val now = Date()
            p.typeface = Theme.display; p.textSize = u * 11; p.textAlign = Paint.Align.LEFT
            g.drawText(android.text.format.DateFormat.getTimeFormat(context).format(now), u * 6, top + u * 13.2f, p)
            p.typeface = Theme.sans; p.textSize = u * 4; p.textAlign = Paint.Align.RIGHT
            g.drawText(android.text.format.DateFormat.format(android.text.format.DateFormat.getBestDateTimePattern(resources.configuration.locales[0], "EEEMMMd"), now).toString(), w - u * 6, top + u * 8.6f, p)
            val c = getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            g.drawText(if (c in 0..100) "Battery $c%" else "", w - u * 6, top + u * 14.2f, p)
        }
    }
}
