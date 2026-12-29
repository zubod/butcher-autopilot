package com.example.butcherautopilot

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.widget.Toast
import kotlin.math.min

class AutoPilotAccessibilityService : AccessibilityService() {
    private val handler=Handler(Looper.getMainLooper())
    private var running=false
    private var stopping=false
    private var inFlight=false
    private var stroke:GestureDescription.StrokeDescription?=null
    private var x=0f
    private var y=0f
    private var upperY=0f
    private var lowerY=0f
    private var dwell=20_000L

    override fun onAccessibilityEvent(event:AccessibilityEvent?) {}
    override fun onInterrupt() { stop(false) }

    override fun onKeyEvent(event:KeyEvent):Boolean {
        val vol=event.keyCode==KeyEvent.KEYCODE_VOLUME_DOWN || event.keyCode==KeyEvent.KEYCODE_VOLUME_UP
        if(!vol) return super.onKeyEvent(event)
        if(event.action==KeyEvent.ACTION_DOWN && event.repeatCount==0) {
            if(event.keyCode==KeyEvent.KEYCODE_VOLUME_DOWN && !running && !stopping) start()
            if(event.keyCode==KeyEvent.KEYCODE_VOLUME_UP && running) stop(true)
        }
        return true
    }

    private fun start() {
        val p=getSharedPreferences("autopilot",MODE_PRIVATE)
        val m=DisplayMetrics()
        @Suppress("DEPRECATION") (getSystemService(WINDOW_SERVICE) as android.view.WindowManager).defaultDisplay.getRealMetrics(m)
        val centerX=m.widthPixels*p.getFloat("x",18f)/100f
        val centerY=m.heightPixels*p.getFloat("y",82f)/100f
        val radius=min(m.widthPixels,m.heightPixels)*p.getFloat("radius",10f)/100f
        x=centerX; upperY=(centerY-radius).coerceIn(2f,m.heightPixels-2f); lowerY=(centerY+radius).coerceIn(2f,m.heightPixels-2f); y=upperY
        dwell=p.getInt("dwell",20).coerceIn(1,50)*1000L
        running=true; stopping=false
        val path=Path().apply { moveTo(centerX,centerY); lineTo(x,y) }
        send(GestureDescription.StrokeDescription(path,0,400,true)) { pause() }
        Toast.makeText(this,"Автопилот запущен",Toast.LENGTH_SHORT).show()
    }

    private fun pause() {
        if(!running) return
        val path=Path().apply { moveTo(x,y); lineTo(x+0.1f,y) }
        continuePath(path,dwell,true) { moveSide() }
    }

    private fun moveSide() {
        if(!running) return
        val target=if(kotlin.math.abs(y-upperY)<1f) lowerY else upperY
        val path=Path().apply { moveTo(x,y); lineTo(x,target) }
        y=target
        continuePath(path,400,true) { pause() }
    }

    private fun continuePath(path:Path,duration:Long,keep:Boolean,done:()->Unit) {
        val prev=stroke ?: run { stop(false); return }
        val next=try { prev.continueStroke(path,0,duration.coerceAtLeast(1),keep) } catch(_:Exception) { stop(false); return }
        send(next,done)
    }

    private fun send(next:GestureDescription.StrokeDescription,done:()->Unit) {
        inFlight=true
        val accepted=dispatchGesture(GestureDescription.Builder().addStroke(next).build(),object:GestureResultCallback() {
            override fun onCompleted(gestureDescription:GestureDescription?) {
                inFlight=false; stroke=next
                if(stopping) release() else if(running) done()
            }
            override fun onCancelled(gestureDescription:GestureDescription?) {
                inFlight=false; stroke=null; running=false; stopping=false
                Toast.makeText(this@AutoPilotAccessibilityService,"Жест прерван Android или игрой",Toast.LENGTH_LONG).show()
            }
        },handler)
        if(!accepted) { inFlight=false; stroke=null; running=false; stopping=false; Toast.makeText(this,"Android отклонил касание",Toast.LENGTH_LONG).show() }
    }

    private fun stop(show:Boolean) {
        if(!running && !stopping) return
        running=false; stopping=true
        if(show) Toast.makeText(this,"Останавливаю…",Toast.LENGTH_SHORT).show()
        if(!inFlight && stroke!=null) release()
    }

    private fun release() {
        val prev=stroke ?: run { stopping=false; return }
        val path=Path().apply { moveTo(x,y); lineTo(x+0.1f,y) }
        val end=try { prev.continueStroke(path,0,40,false) } catch(_:Exception) { stroke=null; stopping=false; return }
        inFlight=true
        val accepted=dispatchGesture(GestureDescription.Builder().addStroke(end).build(),object:GestureResultCallback() {
            override fun onCompleted(gestureDescription:GestureDescription?) { inFlight=false; stroke=null; stopping=false; Toast.makeText(this@AutoPilotAccessibilityService,"Остановлено",Toast.LENGTH_SHORT).show() }
            override fun onCancelled(gestureDescription:GestureDescription?) { inFlight=false; stroke=null; stopping=false }
        },handler)
        if(!accepted) { inFlight=false; stroke=null; stopping=false }
    }
}
