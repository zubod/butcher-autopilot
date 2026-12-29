package com.example.butcherautopilot

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.*

class MainActivity : Activity() {
    private val prefs by lazy { getSharedPreferences("autopilot", MODE_PRIVATE) }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.TOP; setPadding(32,28,32,28) }
        root.addView(TextView(this).apply { text="BUTCHER AUTOPILOT"; textSize=24f; setTextColor(0xFF1F5E43.toInt()) })
        root.addView(TextView(this).apply { text="Тестовая версия для Android 12. Укажи точку, где игра создаёт динамический джойстик."; textSize=14f })
        fun field(title:String,key:String,default:Float,min:Float,max:Float) {
            root.addView(TextView(this).apply { text=title; setPadding(0,14,0,2) })
            val e=EditText(this).apply { setSingleLine(); inputType=8194; setText(prefs.getFloat(key,default).toString()) }
            root.addView(e)
            e.setOnFocusChangeListener { _,focus -> if(!focus) { val v=e.text.toString().toFloatOrNull(); if(v!=null && v in min..max) prefs.edit().putFloat(key,v).apply() } }
        }
        field("Точка касания X (% ширины)","x",18f,0f,100f)
        field("Точка касания Y (% высоты)","y",82f,0f,100f)
        field("Отклонение (% короткой стороны)","radius",10f,1f,30f)
        root.addView(TextView(this).apply { text="Время в каждом направлении (сек.)"; setPadding(0,14,0,2) })
        val dwell=EditText(this).apply { setSingleLine(); inputType=2; setText(prefs.getInt("dwell",20).toString()) }
        root.addView(dwell)
        root.addView(Button(this).apply { text="СОХРАНИТЬ"; setOnClickListener {
            val x=(root.getChildAt(3) as EditText).text.toString().toFloatOrNull()
            val y=(root.getChildAt(5) as EditText).text.toString().toFloatOrNull()
            val r=(root.getChildAt(7) as EditText).text.toString().toFloatOrNull()
            val d=dwell.text.toString().toIntOrNull()
            if(x==null || y==null || r==null || d==null || x !in 0f..100f || y !in 0f..100f || r !in 1f..30f || d !in 1..300) Toast.makeText(this@MainActivity,"Проверь значения",Toast.LENGTH_SHORT).show()
            else { prefs.edit().putFloat("x",x).putFloat("y",y).putFloat("radius",r).putInt("dwell",d).apply(); Toast.makeText(this@MainActivity,"Настройки сохранены",Toast.LENGTH_SHORT).show() }
        }})
        root.addView(Button(this).apply { text="ВКЛЮЧИТЬ СЛУЖБУ"; setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) } })
        root.addView(TextView(this).apply { text="В игре: Громкость − запускает, Громкость + останавливает. Разреши службу вручную. Сначала проверь в безопасном месте."; setPadding(0,20,0,0); textSize=14f })
        setContentView(ScrollView(this).apply { addView(root) })
    }
}
