package com.pixel.assistivetouch

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.util.TypedValue
import android.view.GestureDetector
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import kotlin.math.hypot
import kotlin.math.roundToInt

class AssistiveTouchService : AccessibilityService() {

    private lateinit var windowManager: WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var floatingBallView: View? = null
    private var floatingBallParams: WindowManager.LayoutParams? = null

    private var menuOverlayView: View? = null
    private var blackStandbyView: View? = null

    private var ballSizePx: Int = 0
    private var touchSlop: Int = 0

    private val dimBallRunnable = Runnable {
        floatingBallView?.animate()
            ?.alpha(BALL_IDLE_ALPHA)
            ?.setDuration(DIM_ANIMATION_MS)
            ?.start()
    }

    /**
     * 若使用者在純黑待機期間手動按電源鍵關閉螢幕，自動退出純黑遮罩，
     * 避免下次喚醒時遮擋鎖定畫面與指紋／人臉解鎖介面。
     */
    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                exitBlackStandby()
                dismissFloatingMenu(restoreBall = true)
            }
        }
    }
    private var isScreenOffReceiverRegistered = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        ballSizePx = dpToPx(BALL_SIZE_DP)
        touchSlop = ViewConfiguration.get(this).scaledTouchSlop

        registerScreenOffReceiver()
        showFloatingBall()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // 本服務僅提供懸浮球與全域鎖屏指令，不需要讀取任何螢幕事件或內容
    }

    override fun onInterrupt() {
        // 無障礙中斷回呼
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        clampFloatingBallToScreen()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        cleanupAllOverlays()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        cleanupAllOverlays()
        unregisterScreenOffReceiver()
        super.onDestroy()
    }

    // -------------------------------------------------------------------------
    // 1. 半透明圓形懸浮球（可自由拖曳）
    // -------------------------------------------------------------------------

    @SuppressLint("ClickableViewAccessibility")
    private fun showFloatingBall() {
        if (floatingBallView != null) return

        val ballView = LayoutInflater.from(this).inflate(R.layout.view_floating_ball, null)
        val (screenWidth, screenHeight) = getScreenSize()

        val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        val defaultX = (screenWidth - ballSizePx - dpToPx(16)).coerceAtLeast(0)
        val defaultY = ((screenHeight - ballSizePx) / 2).coerceAtLeast(0)
        val savedX = prefs.getInt(KEY_BALL_X, defaultX)
            .coerceIn(0, (screenWidth - ballSizePx).coerceAtLeast(0))
        val savedY = prefs.getInt(KEY_BALL_Y, defaultY)
            .coerceIn(0, (screenHeight - ballSizePx).coerceAtLeast(0))

        val params = WindowManager.LayoutParams(
            ballSizePx,
            ballSizePx,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = savedX
            y = savedY
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }

        var downRawX = 0f
        var downRawY = 0f
        var initialX = 0
        var initialY = 0
        var isDragging = false

        ballView.setOnTouchListener { v, event ->
            val currentParams = floatingBallParams ?: return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    cancelIdleDim()
                    v.animate().cancel()
                    v.alpha = BALL_ACTIVE_ALPHA

                    downRawX = event.rawX
                    downRawY = event.rawY
                    initialX = currentParams.x
                    initialY = currentParams.y
                    isDragging = false
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!isDragging && hypot(dx.toDouble(), dy.toDouble()) > touchSlop) {
                        isDragging = true
                    }
                    if (isDragging) {
                        val (w, h) = getScreenSize()
                        val maxX = (w - ballSizePx).coerceAtLeast(0)
                        val maxY = (h - ballSizePx).coerceAtLeast(0)
                        currentParams.x = (initialX + dx.roundToInt()).coerceIn(0, maxX)
                        currentParams.y = (initialY + dy.roundToInt()).coerceIn(0, maxY)
                        updateViewLayoutSafely(v, currentParams)
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    if (isDragging) {
                        saveBallPosition(currentParams.x, currentParams.y)
                        scheduleIdleDim()
                    } else {
                        v.performClick()
                        showFloatingMenu()
                    }
                    true
                }

                MotionEvent.ACTION_CANCEL -> {
                    scheduleIdleDim()
                    true
                }

                else -> false
            }
        }

        floatingBallView = ballView
        floatingBallParams = params
        ballView.alpha = BALL_ACTIVE_ALPHA
        addViewSafely(ballView, params)
        scheduleIdleDim()
    }

    private fun clampFloatingBallToScreen() {
        val view = floatingBallView ?: return
        val params = floatingBallParams ?: return
        val (screenWidth, screenHeight) = getScreenSize()
        val maxX = (screenWidth - ballSizePx).coerceAtLeast(0)
        val maxY = (screenHeight - ballSizePx).coerceAtLeast(0)
        params.x = params.x.coerceIn(0, maxX)
        params.y = params.y.coerceIn(0, maxY)
        updateViewLayoutSafely(view, params)
    }

    private fun saveBallPosition(x: Int, y: Int) {
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
            .edit()
            .putInt(KEY_BALL_X, x)
            .putInt(KEY_BALL_Y, y)
            .apply()
    }

    private fun scheduleIdleDim() {
        cancelIdleDim()
        mainHandler.postDelayed(dimBallRunnable, IDLE_DIM_DELAY_MS)
    }

    private fun cancelIdleDim() {
        mainHandler.removeCallbacks(dimBallRunnable)
    }

    // -------------------------------------------------------------------------
    // 2. 展開懸浮選單（純黑待機 / 進入休眠）
    // -------------------------------------------------------------------------

    private fun showFloatingMenu() {
        if (menuOverlayView != null || blackStandbyView != null) return

        cancelIdleDim()
        floatingBallView?.visibility = View.GONE

        // 透明全螢幕遮罩容器：點擊選單外部或按返回鍵即可收合選單
        val scrim = object : FrameLayout(this) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                    dismissFloatingMenu(restoreBall = true)
                    return true
                }
                return super.dispatchKeyEvent(event)
            }
        }.apply {
            setBackgroundColor(MENU_SCRIM_COLOR)
            isClickable = true
            isFocusable = true
            isFocusableInTouchMode = true
            setOnClickListener {
                dismissFloatingMenu(restoreBall = true)
            }
        }

        val menuPanel = LayoutInflater.from(this).inflate(R.layout.view_floating_menu, scrim, false)
        val panelLayoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER
        )
        scrim.addView(menuPanel, panelLayoutParams)

        menuPanel.findViewById<View>(R.id.btn_black_standby).setOnClickListener {
            dismissFloatingMenu(restoreBall = false)
            enterBlackStandby()
        }

        menuPanel.findViewById<View>(R.id.btn_lock_screen).setOnClickListener {
            dismissFloatingMenu(restoreBall = true)
            lockScreen()
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                fitInsetsTypes = 0
            }
        }

        menuOverlayView = scrim
        addViewSafely(scrim, params)

        menuPanel.alpha = 0f
        menuPanel.scaleX = 0.92f
        menuPanel.scaleY = 0.92f
        menuPanel.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(150L)
            .start()
    }

    private fun dismissFloatingMenu(restoreBall: Boolean) {
        menuOverlayView?.let { removeViewSafely(it) }
        menuOverlayView = null

        if (restoreBall && blackStandbyView == null) {
            floatingBallView?.let { ball ->
                ball.visibility = View.VISIBLE
                ball.alpha = BALL_ACTIVE_ALPHA
                scheduleIdleDim()
            }
        }
    }

    // -------------------------------------------------------------------------
    // 3. 純黑待機模式（全螢幕純黑、保持亮屏、涵蓋挖孔與狀態列、攔截觸控、雙擊退出）
    // -------------------------------------------------------------------------

    @SuppressLint("ClickableViewAccessibility")
    private fun enterBlackStandby() {
        if (blackStandbyView != null) return

        cancelIdleDim()
        floatingBallView?.visibility = View.GONE

        val gestureDetector = GestureDetector(
            this,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent): Boolean = true

                override fun onDoubleTap(e: MotionEvent): Boolean {
                    exitBlackStandby()
                    return true
                }
            }
        )

        val blackOverlay = object : FrameLayout(this) {
            override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
                gestureDetector.onTouchEvent(ev)
                // 攔截所有觸控事件，避免任何點擊或滑動透傳到底層 App
                return true
            }

            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                // 攔截返回鍵／側滑返回，避免待機期間誤觸離開底層 App；音量鍵與電源鍵維持正常
                if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                    return true
                }
                return super.dispatchKeyEvent(event)
            }
        }.apply {
            setBackgroundColor(Color.BLACK)
            isClickable = true
            isFocusable = true
            isFocusableInTouchMode = true
            keepScreenOn = true
        }

        // 進入時短暫顯示微弱提示，隨後淡出為 100% 純黑（#000000）
        val hintText = TextView(this).apply {
            text = getString(R.string.black_standby_exit_hint)
            setTextColor(ContextCompat.getColor(this@AssistiveTouchService, R.color.black_standby_hint))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            gravity = Gravity.CENTER
        }
        blackOverlay.addView(
            hintText,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        )

        blackOverlay.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                applyFullImmersiveSystemUi(v)
                hintText.animate()
                    .alpha(0f)
                    .setStartDelay(HINT_VISIBLE_DURATION_MS)
                    .setDuration(HINT_FADE_DURATION_MS)
                    .withEndAction { hintText.visibility = View.GONE }
                    .start()
            }

            override fun onViewDetachedFromWindow(v: View) {
                hintText.animate().cancel()
            }
        })

        @Suppress("DEPRECATION")
        val flags = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_FULLSCREEN

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            flags,
            PixelFormat.OPAQUE
        ).apply {
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                fitInsetsTypes = 0
            }
        }

        blackStandbyView = blackOverlay
        addViewSafely(blackOverlay, params)
    }

    private fun applyFullImmersiveSystemUi(view: View) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            view.windowInsetsController?.let { controller ->
                controller.hide(
                    WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars()
                )
                controller.systemBarsBehavior =
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            view.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_FULLSCREEN
                )
        }
    }

    private fun exitBlackStandby() {
        blackStandbyView?.let { removeViewSafely(it) }
        blackStandbyView = null

        floatingBallView?.let { ball ->
            ball.visibility = View.VISIBLE
            ball.alpha = BALL_ACTIVE_ALPHA
            scheduleIdleDim()
        }
    }

    // -------------------------------------------------------------------------
    // 4. 進入休眠（鎖定螢幕，不影響指紋／人臉解鎖）
    // -------------------------------------------------------------------------

    private fun lockScreen() {
        // 延遲一小幀待選單視窗移除後再鎖屏，避免鎖屏瞬間殘影
        mainHandler.post {
            performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
        }
    }

    // -------------------------------------------------------------------------
    // 工具函式與生命週期清理
    // -------------------------------------------------------------------------

    private fun cleanupAllOverlays() {
        cancelIdleDim()
        blackStandbyView?.let { removeViewSafely(it) }
        blackStandbyView = null

        menuOverlayView?.let { removeViewSafely(it) }
        menuOverlayView = null

        floatingBallView?.let { removeViewSafely(it) }
        floatingBallView = null
        floatingBallParams = null
    }

    private fun addViewSafely(view: View, params: WindowManager.LayoutParams) {
        try {
            windowManager.addView(view, params)
        } catch (_: Exception) {
            // 忽略服務剛停止時可能出現的 BadTokenException
        }
    }

    private fun updateViewLayoutSafely(view: View, params: WindowManager.LayoutParams) {
        try {
            if (view.isAttachedToWindow) {
                windowManager.updateViewLayout(view, params)
            }
        } catch (_: Exception) {
            // 忽略視窗已分離時的例外
        }
    }

    private fun removeViewSafely(view: View) {
        try {
            if (view.isAttachedToWindow) {
                windowManager.removeViewImmediate(view)
            }
        } catch (_: Exception) {
            // 忽略視窗已移除時的例外
        }
    }

    private fun getScreenSize(): Pair<Int, Int> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.currentWindowMetrics.bounds
            bounds.width() to bounds.height()
        } else {
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getRealMetrics(metrics)
            metrics.widthPixels to metrics.heightPixels
        }
    }

    private fun dpToPx(dp: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            dp.toFloat(),
            resources.displayMetrics
        ).roundToInt()
    }

    private fun registerScreenOffReceiver() {
        if (isScreenOffReceiverRegistered) return
        val filter = IntentFilter(Intent.ACTION_SCREEN_OFF)
        ContextCompat.registerReceiver(
            this,
            screenOffReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        isScreenOffReceiverRegistered = true
    }

    private fun unregisterScreenOffReceiver() {
        if (!isScreenOffReceiverRegistered) return
        try {
            unregisterReceiver(screenOffReceiver)
        } catch (_: IllegalArgumentException) {
            // 忽略重複反註冊
        }
        isScreenOffReceiverRegistered = false
    }

    companion object {
        private const val PREFS_NAME = "assistive_touch_prefs"
        private const val KEY_BALL_X = "ball_x"
        private const val KEY_BALL_Y = "ball_y"

        private const val BALL_SIZE_DP = 54
        private const val BALL_ACTIVE_ALPHA = 0.95f
        private const val BALL_IDLE_ALPHA = 0.45f
        private const val IDLE_DIM_DELAY_MS = 2500L
        private const val DIM_ANIMATION_MS = 300L

        private const val MENU_SCRIM_COLOR = 0x33000000
        private const val HINT_VISIBLE_DURATION_MS = 1400L
        private const val HINT_FADE_DURATION_MS = 400L
    }
}
