package com.example.voicefun

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private lateinit var engine: VoiceEngine
    private lateinit var micButton: Button
    private lateinit var tipText: TextView
    private val effectButtons = mutableMapOf<Effect, Button>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        engine = VoiceEngine(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(buildUi())
        selectEffect(engine.effect)
        updateTip()
    }

    // ---------- 화면 ----------

    private fun buildUi(): ScrollView {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(20), dp(28), dp(20), dp(28))
            setBackgroundColor(Color.parseColor("#FFF7E6"))
        }

        root.addView(TextView(this).apply {
            text = "🎤 목소리 마법사"
            textSize = 32f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#5B3A00"))
            gravity = Gravity.CENTER
        })

        micButton = Button(this).apply {
            textSize = 26f
            setTextColor(Color.WHITE)
            isAllCaps = false
            setOnClickListener { toggleMic() }
        }
        root.addView(micButton, LinearLayout.LayoutParams(dp(220), dp(220)).apply {
            topMargin = dp(24); bottomMargin = dp(24)
        })
        updateMicButton()

        val grid = GridLayout(this).apply { columnCount = 2 }
        for (e in Effect.values()) {
            val b = Button(this).apply {
                text = e.label
                textSize = 20f
                isAllCaps = false
                setOnClickListener { selectEffect(e) }
            }
            effectButtons[e] = b
            grid.addView(b, GridLayout.LayoutParams().apply {
                width = 0
                height = dp(80)
                columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                setMargins(dp(6), dp(6), dp(6), dp(6))
            })
        }
        root.addView(grid, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        root.addView(TextView(this).apply {
            text = "🔊 소리 크기"
            textSize = 18f
            setTextColor(Color.parseColor("#5B3A00"))
            setPadding(0, dp(24), 0, dp(4))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        root.addView(SeekBar(this).apply {
            max = 300
            progress = (engine.volume * 100).toInt()
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    engine.volume = p / 100f
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)))

        tipText = TextView(this).apply {
            textSize = 15f
            setTextColor(Color.parseColor("#7A5A20"))
            setPadding(0, dp(16), 0, 0)
        }
        root.addView(tipText, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        return ScrollView(this).apply { addView(root) }
    }

    private fun roundBg(color: String, radius: Int) = GradientDrawable().apply {
        setColor(Color.parseColor(color))
        cornerRadius = dp(radius).toFloat()
    }

    private fun updateMicButton() {
        if (engine.isRunning) {
            micButton.text = "⏹\n멈추기"
            micButton.background = roundBg("#E53935", 110)
        } else {
            micButton.text = "🎤\n시작!"
            micButton.background = roundBg("#43A047", 110)
        }
    }

    private fun selectEffect(e: Effect) {
        engine.effect = e
        for ((effect, b) in effectButtons) {
            if (effect == e) {
                b.background = roundBg("#FFB300", 20)
                b.setTextColor(Color.WHITE)
            } else {
                b.background = roundBg("#FFFFFF", 20)
                b.setTextColor(Color.parseColor("#5B3A00"))
            }
        }
    }

    private fun updateTip() {
        tipText.text = if (hasWiredOrUsbHeadset()) {
            "✅ 이어폰/외부 기기가 연결돼 있어요."
        } else {
            "💡 휴대폰 스피커로 크게 틀면 '삐—' 하는 소리(하울링)가 날 수 있어요.\n" +
                "유선 이어폰 마이크를 쓰거나, 소리를 줄이고 휴대폰을 입에서 조금 떨어뜨려 보세요."
        }
    }

    private fun hasWiredOrUsbHeadset(): Boolean {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        return am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
            it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                it.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_USB_DEVICE
        }
    }

    // ---------- 마이크 켜고 끄기 ----------

    private fun toggleMic() {
        if (engine.isRunning) {
            engine.stop()
        } else {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
                return
            }
            startEngine()
        }
        updateMicButton()
    }

    private fun startEngine() {
        updateTip()
        if (!engine.start()) {
            Toast.makeText(this, "마이크를 열 수 없어요. 다른 앱이 마이크를 쓰고 있는지 확인해 주세요.", Toast.LENGTH_LONG).show()
        }
        updateMicButton()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_MIC) {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
                startEngine()
            } else {
                Toast.makeText(this, "마이크 권한이 있어야 목소리를 바꿀 수 있어요.", Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onPause() {
        super.onPause()
        if (engine.isRunning) {
            engine.stop()
            updateMicButton()
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    companion object {
        private const val REQ_MIC = 1
    }
}
