package hu.nexaforge.kotlinapp

import android.os.Bundle
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val tv = TextView(this).apply {
            text = "NexaForge Kotlin modul aktív"
            textSize = 20f
            setPadding(32, 64, 32, 32)
        }
        setContentView(tv)
    }
}