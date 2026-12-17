package com.example.voicefun

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private lateinit var engine: VoiceEngine
    private lateinit var micButton: Button
    private lateinit var routeText: TextView
    private lateinit var tipText: TextView
    private val effectButtons = mutableMapOf<Effect, Button>()
    private var lastHowlToast = 0L

    private val brown = Color.parseColor("#5B3A00")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        engine = VoiceEngine(this)
        engine.onRouteInfo = { input, output, isSpeaker ->
            routeText.text = "🎙️ 듣는 곳: $input\n🔊 소리 나는 곳: $output"
            if (engine.forceSpeaker && !isSpeaker && !engine.callMode) {
                routeText.append("\n⚠️ 스피커로 안 나오면 아래 '통화 모드'를 켜 보세요.")
            }
        }
        engine.onHowlDetected = {
            val now = System.currentTimeMillis()
            if (now - lastHowlToast > 5000) {
                lastHowlToast = now
                Toast.makeText(this, "삐— 소리가 나서 잠깐 소리를 줄였어요.\n휴대폰을 입에서 멀리 해 보세요.", Toast.LENGTH_SHORT).show()
            }
        }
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
        val full = { LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT) }

        root.addView(TextView(this).apply {
            text = "🎤 목소리 마법사"
            textSize = 32f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(brown)
            gravity = Gravity.CENTER
        })

        micButton = Button(this).apply {
            textSize = 26f
            setTextColor(Color.WHITE)
            isAllCaps = false
            setOnClickListener { toggleMic() }
        }
        root.addView(micButton, LinearLayout.LayoutParams(dp(200), dp(200)).apply {
            topMargin = dp(20); bottomMargin = dp(20)
        })
        updateMicButton()

        val grid = GridLayout(this).apply { columnCount = 2 }
        for (e in Effect.values()) {
            val b = Button(this).apply {
                text = e.label
                textSize = 19f
                isAllCaps = false
                setOnClickListener { selectEffect(e) }
            }
            effectButtons[e] = b
            grid.addView(b, GridLayout.LayoutParams().apply {
                width = 0
                height = dp(76)
                columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                setMargins(dp(6), dp(6), dp(6), dp(6))
            })
        }
        root.addView(grid, full())

        root.addView(TextView(this).apply {
            text = "🔊 소리 크기"
            textSize = 18f
            setTextColor(brown)
            setPadding(0, dp(20), 0, dp(4))
        }, full())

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

        root.addView(makeSwitch("📢 휴대폰 스피커로 소리 내기", engine.forceSpeaker) {
            engine.forceSpeaker = it
            restartIfRunning()
        }, full())

        root.addView(makeSwitch("📞 통화 모드 (스피커로 안 나오거나 삐— 소리가 계속 날 때)", engine.callMode) {
            engine.callMode = it
            restartIfRunning()
        }, full())

        routeText = TextView(this).apply {
            textSize = 15f
            setTextColor(brown)
            setPadding(0, dp(12), 0, 0)
        }
        root.addView(routeText, full())

        tipText = TextView(this).apply {
            textSize = 14f
            setTextColor(Color.parseColor("#7A5A20"))
            setPadding(0, dp(12), 0, 0)
        }
        root.addView(tipText, full())

        return ScrollView(this).apply { addView(root) }
    }

    private fun makeSwitch(label: String, checked: Boolean, onChange: (Boolean) -> Unit) =
        Switch(this).apply {
            text = label
            textSize = 16f
            setTextColor(brown)
            isChecked = checked
            setPadding(0, dp(10), 0, dp(10))
            setOnCheckedChangeListener { _, on -> onChange(on) }
        }

    private fun roundBg(color: String, radius: Int) = GradientDrawable().apply {
        setColor(Color.parseColor(color))
        cornerRadius = dp(radius).toFloat()
    }

    private fun updateMicButton() {
        if (engine.isRunning) {
            micButton.text = "⏹\n멈추기"
            micButton.background = roundBg("#E53935", 100)
        } else {
            micButton.text = "🎤\n시작!"
            micButton.background = roundBg("#43A047", 100)
        }
    }

    private fun selectEffect(e: Effect) {
        engine.effect = e
        for ((effect, b) in effectButtons) {
            if (effect == e) {
                b.background = roundBg(if (effect == Effect.SANTA) "#D32F2F" else "#FFB300", 20)
                b.setTextColor(Color.WHITE)
            } else {
                b.background = roundBg("#FFFFFF", 20)
                b.setTextColor(brown)
            }
        }
    }

    private fun updateTip() {
        tipText.text = if (engine.headsetMic() != null) {
            "✅ 이어폰 마이크가 연결돼 있어요. 마이크를 입 가까이, 휴대폰은 1m 이상 떨어뜨리면 삐— 소리가 거의 안 나요."
        } else {
            "💡 휴대폰 마이크와 스피커를 같이 쓰면 삐— 소리가 나기 쉬워요.\n" +
                "이어폰 마이크를 꽂고 '휴대폰 스피커로 소리 내기'를 켜 두세요."
        }
    }

    // ---------- 마이크 켜고 끄기 ----------

    private fun toggleMic() {
        if (engine.isRunning) {
            engine.stop()
            routeText.text = ""
        } else {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
                return
            }
            startEngine()
        }
        updateMicButton()
    }

    private fun restartIfRunning() {
        if (engine.isRunning) {
            engine.stop()
            startEngine()
        }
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
