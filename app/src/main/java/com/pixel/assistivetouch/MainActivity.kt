package com.pixel.assistivetouch

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.button.MaterialButton

class MainActivity : AppCompatActivity() {

    private lateinit var tvServiceStatus: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val rootView = findViewById<View>(R.id.main_root)
        ViewCompat.setOnApplyWindowInsetsListener(rootView) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            insets
        }

        tvServiceStatus = findViewById(R.id.tv_service_status)

        findViewById<MaterialButton>(R.id.btn_open_accessibility_settings).setOnClickListener {
            openAccessibilitySettings()
        }
    }

    override fun onResume() {
        super.onResume()
        updateServiceStatusUi()
    }

    private fun openAccessibilitySettings() {
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, R.string.toast_settings_unavailable, Toast.LENGTH_SHORT).show()
        }
    }

    private fun updateServiceStatusUi() {
        val enabled = isAssistiveServiceEnabled()
        if (enabled) {
            tvServiceStatus.setText(R.string.status_enabled)
            tvServiceStatus.setTextColor(ContextCompat.getColor(this, R.color.status_enabled_text))
            setStatusBadgeBackgroundColor(ContextCompat.getColor(this, R.color.status_enabled_bg))
        } else {
            tvServiceStatus.setText(R.string.status_disabled)
            tvServiceStatus.setTextColor(ContextCompat.getColor(this, R.color.status_disabled_text))
            setStatusBadgeBackgroundColor(ContextCompat.getColor(this, R.color.status_disabled_bg))
        }
    }

    private fun setStatusBadgeBackgroundColor(color: Int) {
        val drawable = tvServiceStatus.background?.mutate()
        if (drawable is GradientDrawable) {
            drawable.setColor(color)
        }
    }

    private fun isAssistiveServiceEnabled(): Boolean {
        val am = getSystemService(ACCESSIBILITY_SERVICE) as? AccessibilityManager ?: return false
        val enabledServices = am.getEnabledAccessibilityServiceList(
            AccessibilityServiceInfo.FEEDBACK_ALL_MASK
        )
        return enabledServices.any { info ->
            val serviceInfo = info.resolveInfo?.serviceInfo ?: return@any false
            serviceInfo.packageName == packageName &&
                serviceInfo.name == AssistiveTouchService::class.java.name
        }
    }
}
