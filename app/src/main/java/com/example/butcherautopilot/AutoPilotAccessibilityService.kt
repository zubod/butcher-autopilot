package com.example.butcherautopilot

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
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
    private var directionPadView: View? = null
    private var statusText: TextView? = null
    private var baseX = 0f
    private var baseY = 0f
    private var movementRadius = 0f
    private var autoToLower = true
    private var nextAutoSwitchAt = 0L
    private var manualDX: Float? = null
    private var manualDY: Float? = null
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
        showDirectionPad()
        updateStatus()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() { registerInterruption("Служба прервана"); stop(false) }

    override fun onDestroy() {
        handler.removeCallbacks(statusTicker)
        removeControls()
        removeDirectionPad()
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

    // Separate touch overlay: it changes the virtual joystick direction without
    // touching or releasing the game's original joystick anchor.
    private fun showDirectionPad() {
        if (directionPadView != null) return
        val pad = DirectionPad()
        val size = (136f * resources.displayMetrics.density).toInt()
        val params = WindowManager.LayoutParams(
            size, size,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (16f * resources.displayMetrics.density).toInt()
            y = (280f * resources.displayMetrics.density).toInt()
        }
        try {
            windowManager?.addView(pad, params)
            directionPadView = pad
        } catch (_: Exception) {
            Toast.makeText(this, "Не удалось показать мини-джойстик", Toast.LENGTH_LONG).show()
        }
    }

    private fun removeDirectionPad() {
        try {
            directionPadView?.let { windowManager?.removeView(it) }
        } catch (_: Exception) {}
        directionPadView = null
        manualDX = null
        manualDY = null
    }

    private fun setManualDirection(dx: Float?, dy: Float?) {
        manualDX = dx
        manualDY = dy
    }

    private inner class DirectionPad : View(this@AutoPilotAccessibilityService) {
        private val density = resources.displayMetrics.density
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var knobX = 0f
        private var knobY = 0f
        private val deadZone = 0.16f

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width / 2f
            val cy = height / 2f
            val outer = min(cx, cy) - 5f * density
            val knobRadius = 19f * density
            paint.style = Paint.Style.FILL
            paint.color = 0x88303942.toInt()
            canvas.drawCircle(cx, cy, outer, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2f * density
            paint.color = 0xCCFFFFFF.toInt()
            canvas.drawCircle(cx, cy, outer, paint)
            paint.style = Paint.Style.FILL
            paint.color = 0xDDE5E7EB.toInt()
            canvas.drawCircle(cx + knobX, cy + knobY, knobRadius, paint)
            paint.color = 0xAA202830.toInt()
            paint.textAlign = Paint.Align.CENTER
            paint.textSize = 9f * density
            canvas.drawText("РУЧНОЙ", cx, height - 2f * density, paint)
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            val cx = width / 2f
            val cy = height / 2f
            val maxTravel = min(cx, cy) - 27f * density
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                    val rawX = event.x - cx
                    val rawY = event.y - cy
                    val length = kotlin.math.sqrt(rawX * rawX + rawY * rawY)
                    val scale = if (length > maxTravel) maxTravel / length else 1f
                    knobX = rawX * scale
                    knobY = rawY * scale
                    val dx = (knobX / maxTravel).coerceIn(-1f, 1f)
                    val dy = (knobY / maxTravel).coerceIn(-1f, 1f)
                    if (kotlin.math.sqrt(dx * dx + dy * dy) >= deadZone) {
                        setManualDirection(dx, dy)
                    } else {
                        setManualDirection(null, null)
                    }
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    knobX = 0f
                    knobY = 0f
                    setManualDirection(null, null)
                    invalidate()
                    return true
                }
            }
            return true
        }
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
        baseX = centerX
        baseY = centerY
        movementRadius = radius
        x = centerX
        upperY = (centerY - radius).coerceIn(2f, metrics.heightPixels - 2f)
        lowerY = (centerY + radius).coerceIn(2f, metrics.heightPixels - 2f)
        y = upperY
        dwell = p.getInt("dwell", 20).coerceIn(1, 50) * 1000L
        autoToLower = true
        manualDX = null
        manualDY = null
        startedAt = System.currentTimeMillis()
        nextAutoSwitchAt = startedAt + dwell
        lastElapsed = 0L
        running = true
        stopping = false
        handler.removeCallbacks(statusTicker)
        handler.post(statusTicker)
        val path = Path().apply { moveTo(centerX, centerY); lineTo(x, y) }
        send(GestureDescription.StrokeDescription(path, 0, 400, true)) { movementTick() }
        Toast.makeText(this, "Автопилот запущен", Toast.LENGTH_SHORT).show()
    }

    // Update the virtual finger in short slices. This makes the separate
    // mini-joystick responsive while preserving one continuous Accessibility
    // stroke anchored at the original game joystick center.
    private fun movementTick() {
        if (!running) return
        val now = System.currentTimeMillis()
        val dx = manualDX
        val dy = manualDY
        val targetX: Float
        val targetY: Float
        if (dx != null && dy != null) {
            targetX = (baseX + dx * movementRadius).coerceIn(2f, resources.displayMetrics.widthPixels - 2f)
            targetY = (baseY + dy * movementRadius).coerceIn(2f, resources.displayMetrics.heightPixels - 2f)
        } else {
            if (now >= nextAutoSwitchAt) {
                autoToLower = !autoToLower
                nextAutoSwitchAt = now + dwell
            }
            targetX = baseX
            targetY = if (autoToLower) lowerY else upperY
        }

        val path = Path().apply {
            moveTo(x, y)
            if (abs(targetX - x) < 0.5f && abs(targetY - y) < 0.5f) {
                lineTo(x + 1f, y)
                lineTo(x, y)
            } else {
                lineTo(targetX, targetY)
            }
        }
        x = targetX
        y = targetY
        continuePath(path, 120L, true) { movementTick() }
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
