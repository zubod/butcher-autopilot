package com.example.butcherautopilot

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import kotlin.math.abs
import kotlin.math.min

class AutoPilotAccessibilityService : AccessibilityService() {
    private val handler = Handler(Looper.getMainLooper())
    private var running = false
    private var stopping = false
    private var inFlight = false
    private var stroke: GestureDescription.StrokeDescription? = null
    private var x = 0f
    private var y = 0f
    private var upperY = 0f
    private var lowerY = 0f
    private var dwell = 20_000L
    private var windowManager: WindowManager? = null
    private var controlPanel: View? = null
    private var statusText: TextView? = null
    private var startedAt = 0L
    private var lastElapsed = 0L
    private var interruptionCount = 0

    private val statusTicker = object : Runnable {
        override fun run() {
            updateStatus()
            if (running || stopping) handler.postDelayed(this, 1000)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        showControls()
        updateStatus()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() { registerInterruption("Служба прервана"); stop(false) }

    override fun onDestroy() {
        handler.removeCallbacks(statusTicker)
        removeControls()
        super.onDestroy()
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            if (event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN && !running && !stopping) {
                start()
                return true
            }
            if (event.keyCode == KeyEvent.KEYCODE_VOLUME_UP && (running || stopping)) {
                stop(true)
                return true
            }
        }
        return super.onKeyEvent(event)
    }

    private fun showControls() {
        if (controlPanel != null) return
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(5, 3, 5, 3)
            setBackgroundColor(0xE6202820.toInt())
            gravity = Gravity.CENTER_VERTICAL
        }
        val startButton = Button(this).apply {
            text = "СТАРТ"
            isAllCaps = false
            setOnClickListener { start() }
        }
        val stopButton = Button(this).apply {
            text = "СТОП"
            isAllCaps = false
            setOnClickListener { stop(true) }
        }
        val stats = TextView(this).apply {
            text = "Удержание: 00:00\nПрерывания: 0"
            textSize = 11f
            setTextColor(0xFFFFFFFF.toInt())
            setPadding(8, 0, 8, 0)
            minWidth = 112
        }
        statusText = stats
        panel.addView(startButton, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        panel.addView(stopButton, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        panel.addView(stats, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = 8
            y = 145
        }
        try {
            windowManager?.addView(panel, params)
            controlPanel = panel
        } catch (_: Exception) {
            Toast.makeText(this, "Не удалось показать кнопки управления", Toast.LENGTH_LONG).show()
        }
    }

    private fun removeControls() {
        try {
            controlPanel?.let { windowManager?.removeView(it) }
        } catch (_: Exception) {}
        controlPanel = null
        statusText = null
    }

    private fun elapsedMs(): Long {
        return if (running || stopping) (System.currentTimeMillis() - startedAt).coerceAtLeast(0) else lastElapsed
    }

    private fun updateStatus() {
        val totalSeconds = elapsedMs() / 1000
        val hours = totalSeconds / 3600
        val minutes = (totalSeconds % 3600) / 60
        val seconds = totalSeconds % 60
        val time = if (hours > 0) "%02d:%02d:%02d".format(hours, minutes, seconds)
                   else "%02d:%02d".format(minutes, seconds)
        statusText?.text = "Удержание: $time\nПрерывания: $interruptionCount"
    }

    private fun registerInterruption(message: String) {
        interruptionCount++
        updateStatus()
        Toast.makeText(this, "$message (#$interruptionCount)", Toast.LENGTH_LONG).show()
    }

    private fun start() {
        if (running || stopping) return
        val p = getSharedPreferences("autopilot", MODE_PRIVATE)
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        (getSystemService(WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(metrics)
        val centerX = metrics.widthPixels * p.getFloat("x", 18f) / 100f
        val centerY = metrics.heightPixels * p.getFloat("y", 82f) / 100f
        val radius = min(metrics.widthPixels, metrics.heightPixels) * p.getFloat("radius", 10f) / 100f
        x = centerX
        upperY = (centerY - radius).coerceIn(2f, metrics.heightPixels - 2f)
        lowerY = (centerY + radius).coerceIn(2f, metrics.heightPixels - 2f)
        y = upperY
        dwell = p.getInt("dwell", 20).coerceIn(1, 50) * 1000L
        startedAt = System.currentTimeMillis()
        lastElapsed = 0L
        running = true
        stopping = false
        handler.removeCallbacks(statusTicker)
        handler.post(statusTicker)
        val path = Path().apply { moveTo(centerX, centerY); lineTo(x, y) }
        send(GestureDescription.StrokeDescription(path, 0, 400, true)) { pause() }
        Toast.makeText(this, "Автопилот запущен", Toast.LENGTH_SHORT).show()
    }

    private fun pause() {
        if (!running) return
        // Keep the stroke endpoint exactly at (x, y). The old implementation
        // ended at x + 0.1 px but the next segment restarted at x, which can
        // make continueStroke fail or leave the stick stuck in one direction.
        // A tiny out-and-back path keeps a non-zero path length and returns
        // the virtual finger to the exact same joystick coordinate.
        val path = Path().apply {
            moveTo(x, y)
            lineTo(x + 1f, y)
            lineTo(x, y)
        }
        continuePath(path, dwell, true) { moveSide() }
    }

    private fun moveSide() {
        if (!running) return
        val target = if (abs(y - upperY) < 1f) lowerY else upperY
        val path = Path().apply { moveTo(x, y); lineTo(x, target) }
        y = target
        continuePath(path, 400, true) { pause() }
    }

    private fun continuePath(path: Path, duration: Long, keep: Boolean, done: () -> Unit) {
        val previous = stroke ?: run { stop(false); return }
        val next = try {
            previous.continueStroke(path, 0, duration.coerceAtLeast(1), keep)
        } catch (_: Exception) {
            registerInterruption("Не удалось продолжить касание")
            stop(false)
            return
        }
        send(next, done)
    }

    private fun send(next: GestureDescription.StrokeDescription, done: () -> Unit) {
        inFlight = true
        val accepted = dispatchGesture(GestureDescription.Builder().addStroke(next).build(), object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                inFlight = false
                stroke = next
                if (stopping) release() else if (running) done()
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                inFlight = false
                stroke = null
                if (running) registerInterruption("Касание прервано Android или игрой")
                running = false
                stopping = false
                lastElapsed = (System.currentTimeMillis() - startedAt).coerceAtLeast(0)
                handler.removeCallbacks(statusTicker)
                updateStatus()
            }
        }, handler)
        if (!accepted) {
            inFlight = false
            stroke = null
            if (running) registerInterruption("Android отклонил касание")
            running = false
            stopping = false
            lastElapsed = (System.currentTimeMillis() - startedAt).coerceAtLeast(0)
            handler.removeCallbacks(statusTicker)
            updateStatus()
        }
    }

    private fun stop(show: Boolean) {
        if (!running && !stopping) return
        running = false
        stopping = true
        lastElapsed = (System.currentTimeMillis() - startedAt).coerceAtLeast(0)
        handler.removeCallbacks(statusTicker)
        updateStatus()
        if (show) Toast.makeText(this, "Останавливаю…", Toast.LENGTH_SHORT).show()
        if (!inFlight && stroke != null) release()
    }

    private fun release() {
        val previous = stroke ?: run { stopping = false; updateStatus(); return }
        val path = Path().apply { moveTo(x, y); lineTo(x + 0.1f, y) }
        val end = try {
            previous.continueStroke(path, 0, 40, false)
        } catch (_: Exception) {
            stroke = null
            stopping = false
            updateStatus()
            return
        }
        inFlight = true
        val accepted = dispatchGesture(GestureDescription.Builder().addStroke(end).build(), object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                inFlight = false
                stroke = null
                stopping = false
                updateStatus()
                Toast.makeText(this@AutoPilotAccessibilityService, "Остановлено", Toast.LENGTH_SHORT).show()
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                inFlight = false
                stroke = null
                stopping = false
                updateStatus()
            }
        }, handler)
        if (!accepted) {
            inFlight = false
            stroke = null
            stopping = false
            updateStatus()
        }
    }

    private companion object {
        const val WRAP_CONTENT = WindowManager.LayoutParams.WRAP_CONTENT
    }
}
