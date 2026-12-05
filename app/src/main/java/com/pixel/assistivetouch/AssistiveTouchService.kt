package com.pixel.assistivetouch

import android.accessibilityservice.AccessibilityService
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.media.AudioManager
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
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.roundToLong

class AssistiveTouchService : AccessibilityService() {

    private lateinit var windowManager: WindowManager
    private lateinit var audioManager: AudioManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var floatingBallView: View? = null
    private var floatingBallParams: WindowManager.LayoutParams? = null
    private var edgeSnapAnimator: ValueAnimator? = null

    private var menuOverlayView: View? = null
    private var blackStandbyView: View? = null

    private var ballSizePx: Int = 0
    private var edgeMarginPx: Int = 0
    private var touchSlop: Int = 0
    private var lastNonZeroVolume: Int = 0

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
        audioManager = getSystemService(AUDIO_SERVICE) as AudioManager
        ballSizePx = dpToPx(BALL_SIZE_DP)
        edgeMarginPx = dpToPx(EDGE_MARGIN_DP)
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
        snapFloatingBallToEdge()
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
    // 1. 半透明圓形懸浮球（拖曳時可自由移動，放開後滑順吸附至最近螢幕邊緣）
    // -------------------------------------------------------------------------

    @SuppressLint("ClickableViewAccessibility")
    private fun showFloatingBall() {
        if (floatingBallView != null) return

        val ballView = LayoutInflater.from(this).inflate(R.layout.view_floating_ball, null)
        val safeBounds = getSafeEdgeBounds()

        val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        val defaultX = safeBounds.right
        val defaultY = (safeBounds.top + safeBounds.bottom) / 2
        val savedX = prefs.getInt(KEY_BALL_X, defaultX)
        val savedY = prefs.getInt(KEY_BALL_Y, defaultY)
        val (edgeX, edgeY) = projectToScreenEdge(savedX, savedY, safeBounds)

        val params = WindowManager.LayoutParams(
            ballSizePx,
            ballSizePx,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = edgeX
            y = edgeY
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
                    cancelEdgeSnapAnimation()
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
                        // 拖曳期間允許懸浮球自由移動到螢幕內的任何位置
                        val (screenWidth, screenHeight) = getScreenSize()
                        val maxX = (screenWidth - ballSizePx).coerceAtLeast(0)
                        val maxY = (screenHeight - ballSizePx).coerceAtLeast(0)
                        val nextX = (initialX + dx.roundToInt()).coerceIn(0, maxX)
                        val nextY = (initialY + dy.roundToInt()).coerceIn(0, maxY)
                        if (currentParams.x != nextX || currentParams.y != nextY) {
                            currentParams.x = nextX
                            currentParams.y = nextY
                            updateViewLayoutSafely(v, currentParams)
                        }
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    if (isDragging) {
                        animateFloatingBallToEdge()
                    } else {
                        v.performClick()
                        showFloatingMenu()
                    }
                    true
                }

                MotionEvent.ACTION_CANCEL -> {
                    if (isDragging) {
                        animateFloatingBallToEdge()
                    } else {
                        scheduleIdleDim()
                    }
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

    /**
     * 取得懸浮球左上角在螢幕上的安全邊緣矩形（避開狀態列、挖孔與底部導覽列）。
     */
    private fun getSafeEdgeBounds(): Rect {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val metrics = windowManager.currentWindowMetrics
            val bounds = metrics.bounds
            val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
            )
            val minX = insets.left + edgeMarginPx
            val maxX = (bounds.width() - insets.right - ballSizePx - edgeMarginPx).coerceAtLeast(minX)
            val minY = insets.top + edgeMarginPx
            val maxY = (bounds.height() - insets.bottom - ballSizePx - edgeMarginPx).coerceAtLeast(minY)
            Rect(minX, minY, maxX, maxY)
        } else {
            val (screenWidth, screenHeight) = getScreenSize()
            val statusBarHeight = getSystemDimenPx("status_bar_height", dpToPx(24))
            val navBarHeight = getSystemDimenPx("navigation_bar_height", dpToPx(48))
            val minX = edgeMarginPx
            val maxX = (screenWidth - ballSizePx - edgeMarginPx).coerceAtLeast(minX)
            val minY = statusBarHeight + edgeMarginPx
            val maxY = (screenHeight - navBarHeight - ballSizePx - edgeMarginPx).coerceAtLeast(minY)
            Rect(minX, minY, maxX, maxY)
        }
    }

    /**
     * 將任意 (targetX, targetY) 投影至安全邊緣矩形的四條邊之一（取距離最近的邊），
     * 確保懸浮球任何時候都不會停留在螢幕中央。
     */
    private fun projectToScreenEdge(
        targetX: Int,
        targetY: Int,
        bounds: Rect = getSafeEdgeBounds()
    ): Pair<Int, Int> {
        val cx = targetX.coerceIn(bounds.left, bounds.right)
        val cy = targetY.coerceIn(bounds.top, bounds.bottom)

        val distLeft = cx - bounds.left
        val distRight = bounds.right - cx
        val distTop = cy - bounds.top
        val distBottom = bounds.bottom - cy

        return when (minOf(distLeft, distRight, distTop, distBottom)) {
            distLeft -> bounds.left to cy
            distRight -> bounds.right to cy
            distTop -> cx to bounds.top
            else -> cx to bounds.bottom
        }
    }

    /**
     * 放開懸浮球後，依移動距離動態計算時長，透過減速緩動曲線滑順滑行至最近的螢幕邊緣。
     */
    private fun animateFloatingBallToEdge() {
        val view = floatingBallView ?: return
        val params = floatingBallParams ?: return

        cancelEdgeSnapAnimation()

        val startX = params.x
        val startY = params.y
        val (targetX, targetY) = projectToScreenEdge(startX, startY)
        val distancePx = hypot((targetX - startX).toDouble(), (targetY - startY).toDouble())

        if (distancePx < 1.0) {
            params.x = targetX
            params.y = targetY
            updateViewLayoutSafely(view, params)
            saveBallPosition(targetX, targetY)
            scheduleIdleDim()
            return
        }

        val density = resources.displayMetrics.density.coerceAtLeast(1f)
        val distanceDp = distancePx / density
        val durationMs = (SNAP_BASE_DURATION_MS + distanceDp * SNAP_MS_PER_DP)
            .roundToLong()
            .coerceIn(SNAP_MIN_DURATION_MS, SNAP_MAX_DURATION_MS)

        var wasCanceled = false
        edgeSnapAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs
            interpolator = EDGE_SNAP_INTERPOLATOR
            addUpdateListener { animator ->
                val currentView = floatingBallView ?: return@addUpdateListener
                val currentParams = floatingBallParams ?: return@addUpdateListener
                val fraction = animator.animatedValue as Float
                val nextX = (startX + (targetX - startX) * fraction).roundToInt()
                val nextY = (startY + (targetY - startY) * fraction).roundToInt()
                if (currentParams.x != nextX || currentParams.y != nextY) {
                    currentParams.x = nextX
                    currentParams.y = nextY
                    updateViewLayoutSafely(currentView, currentParams)
                }
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationCancel(animation: Animator) {
                    wasCanceled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    if (edgeSnapAnimator === animation) {
                        edgeSnapAnimator = null
                    }
                    if (!wasCanceled) {
                        val currentView = floatingBallView
                        val currentParams = floatingBallParams
                        if (currentView != null && currentParams != null) {
                            currentParams.x = targetX
                            currentParams.y = targetY
                            updateViewLayoutSafely(currentView, currentParams)
                        }
                        saveBallPosition(targetX, targetY)
                        scheduleIdleDim()
                    }
                }
            })
            start()
        }
    }

    private fun cancelEdgeSnapAnimation() {
        edgeSnapAnimator?.cancel()
        edgeSnapAnimator = null
    }

    private fun snapFloatingBallToEdge() {
        cancelEdgeSnapAnimation()
        val view = floatingBallView ?: return
        val params = floatingBallParams ?: return
        val (snappedX, snappedY) = projectToScreenEdge(params.x, params.y)
        params.x = snappedX
        params.y = snappedY
        updateViewLayoutSafely(view, params)
        saveBallPosition(snappedX, snappedY)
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
    // 2. 展開懸浮選單（純黑待機 / 進入休眠 / 媒體音量調整）
    // -------------------------------------------------------------------------

    private fun showFloatingMenu() {
        if (menuOverlayView != null || blackStandbyView != null) return

        cancelIdleDim()
        floatingBallView?.visibility = View.GONE
        snapFloatingBallToEdge()

        var syncVolumeUiCallback: (() -> Unit)? = null

        // 透明全螢幕遮罩容器：點擊選單外部或按返回鍵即可收合選單
        val scrim = object : FrameLayout(this) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                    dismissFloatingMenu(restoreBall = true)
                    return true
                }
                if (event.keyCode == KeyEvent.KEYCODE_VOLUME_UP ||
                    event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN
                ) {
                    mainHandler.post { syncVolumeUiCallback?.invoke() }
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

        // 音量調整控制元件（媒體音量）
        val btnVolumeMute = menuPanel.findViewById<ImageView>(R.id.btn_volume_mute)
        val tvVolumePercent = menuPanel.findViewById<TextView>(R.id.tv_volume_percent)
        val btnVolumeDown = menuPanel.findViewById<View>(R.id.btn_volume_down)
        val btnVolumeUp = menuPanel.findViewById<View>(R.id.btn_volume_up)
        val seekVolume = menuPanel.findViewById<SeekBar>(R.id.seek_volume)

        fun syncVolumeUi() {
            val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            val current = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC).coerceIn(0, max)
            if (current > 0) {
                lastNonZeroVolume = current
            }
            seekVolume.max = max
            seekVolume.progress = current
            tvVolumePercent.text = getString(
                R.string.volume_percent_format,
                ((current * 100f) / max).roundToInt()
            )
            btnVolumeMute.setImageResource(
                if (current == 0) R.drawable.ic_volume_off else R.drawable.ic_volume_up
            )
        }

        syncVolumeUiCallback = ::syncVolumeUi
        syncVolumeUi()

        btnVolumeDown.setOnClickListener {
            adjustMediaVolume(AudioManager.ADJUST_LOWER)
            syncVolumeUi()
        }

        btnVolumeUp.setOnClickListener {
            adjustMediaVolume(AudioManager.ADJUST_RAISE)
            syncVolumeUi()
        }

        btnVolumeMute.setOnClickListener {
            val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            val current = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
            if (current > 0) {
                lastNonZeroVolume = current
                setMediaVolume(0, showSystemUi = true)
            } else {
                val restoreTarget = if (lastNonZeroVolume in 1..max) {
                    lastNonZeroVolume
                } else {
                    (max / 3).coerceAtLeast(1)
                }
                setMediaVolume(restoreTarget, showSystemUi = true)
            }
            syncVolumeUi()
        }

        seekVolume.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                setMediaVolume(progress, showSystemUi = false)
                val max = (seekBar?.max ?: 1).coerceAtLeast(1)
                if (progress > 0) {
                    lastNonZeroVolume = progress
                }
                tvVolumePercent.text = getString(
                    R.string.volume_percent_format,
                    ((progress * 100f) / max).roundToInt()
                )
                btnVolumeMute.setImageResource(
                    if (progress == 0) R.drawable.ic_volume_off else R.drawable.ic_volume_up
                )
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit

            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })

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

    private fun adjustMediaVolume(direction: Int) {
        try {
            audioManager.adjustStreamVolume(
                AudioManager.STREAM_MUSIC,
                direction,
                AudioManager.FLAG_SHOW_UI
            )
        } catch (_: SecurityException) {
            // 忽略特定裝置政策限制
        }
    }

    private fun setMediaVolume(level: Int, showSystemUi: Boolean) {
        try {
            val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            val flags = if (showSystemUi) AudioManager.FLAG_SHOW_UI else 0
            audioManager.setStreamVolume(
                AudioManager.STREAM_MUSIC,
                level.coerceIn(0, max),
                flags
            )
        } catch (_: SecurityException) {
            // 忽略特定裝置政策限制
        }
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
        snapFloatingBallToEdge()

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
        cancelEdgeSnapAnimation()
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

    @SuppressLint("DiscouragedApi", "InternalInsetResource")
    private fun getSystemDimenPx(name: String, fallbackPx: Int): Int {
        val resId = resources.getIdentifier(name, "dimen", "android")
        return if (resId > 0) resources.getDimensionPixelSize(resId) else fallbackPx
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
        private const val EDGE_MARGIN_DP = 4
        private const val BALL_ACTIVE_ALPHA = 0.95f
        private const val BALL_IDLE_ALPHA = 0.45f
        private const val IDLE_DIM_DELAY_MS = 2500L
        private const val DIM_ANIMATION_MS = 300L

        private const val SNAP_BASE_DURATION_MS = 140.0
        private const val SNAP_MS_PER_DP = 0.6
        private const val SNAP_MIN_DURATION_MS = 180L
        private const val SNAP_MAX_DURATION_MS = 360L
        private val EDGE_SNAP_INTERPOLATOR = PathInterpolator(0.22f, 1f, 0.36f, 1f)

        private const val MENU_SCRIM_COLOR = 0x33000000
        private const val HINT_VISIBLE_DURATION_MS = 1400L
        private const val HINT_FADE_DURATION_MS = 400L
    }
}
