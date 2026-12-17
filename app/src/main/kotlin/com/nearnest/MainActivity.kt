// FILE GUIDE: Owns app startup, authentication entry points, screen transitions, and Android system back dispatch.
// Change this file for the behavior described above; see workbook.md for its symbol map.

package com.nearnest

import android.app.Activity
import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Movie
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Animatable2
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Build
import android.os.SystemClock
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import com.nearnest.data.remote.ApiClientProvider
import com.nearnest.data.remote.ApiException
import com.nearnest.data.remote.ApiUser
import com.nearnest.data.remote.AuthRepository
import com.nearnest.ui.auth.AuthScreen
import com.nearnest.ui.auth.SignupScreen
import com.nearnest.ui.auth.SignupOtpScreen
import com.nearnest.ui.home.HomeScreen
import com.nearnest.notifications.HereBuyPush
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Coordinates app startup, authentication, lifecycle, and navigation back handling. */

class MainActivity : Activity() {
    private val mainScope: CoroutineScope = MainScope()
    private var homeScreen: HomeScreen? = null
    private var startupOverlay: View? = null
    private var startupAnimationStarted = CompletableDeferred<Long>()
    private var startupAnimationFinished = CompletableDeferred<Unit>()
    private var hasStarted = false
    private var hasResumed = false
    private var pendingSavedState: Bundle? = null
    private var authBackAction: (() -> Unit)? = null
    private var pendingChatConversationId: String? = null
    private val platformBackCallback = OnBackInvokedCallback {
        if (!handleAppBack()) finish()
    }

    /** Initializes the screen and restores its saved state. */
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pendingChatConversationId = intent.getStringExtra(CHAT_CONVERSATION_EXTRA)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                platformBackCallback
            )
        }
        pendingSavedState = savedInstanceState

        if (!ApiClientProvider.isConfigured) {
            showMessage("Set API_BASE_URL in local.properties, then rebuild the app.")
            return
        }

        val startupStartedAt = SystemClock.elapsedRealtime()
        showStartupLoading()
        mainScope.launch(Dispatchers.Main) {
            val authRepository = AuthRepository(this@MainActivity)
            if (!authRepository.hasSession()) {
                keepStartupVisible(startupStartedAt)
                showWelcomeScreen()
                return@launch
            }
            try {
                val user = authRepository.fetchCurrentUser()
                showHomeScreen(user, keepStartupLoading = true)
                keepStartupVisible(startupStartedAt)
                hideStartupLoading()
            } catch (error: Exception) {
                keepStartupVisible(startupStartedAt)
                if (error is ApiException && error.statusCode == 401) {
                    authRepository.signOut()
                    showAuthScreen("Your session expired. Please sign in again.")
                } else {
                    android.util.Log.w("HereBuy", "Could not load the signed-in home screen", error)
                    showMessage(
                        "Could not connect to HereBuy. Check your internet connection and try again.",
                        onRetry = { recreate() }
                    )
                }
            }
        }
    }

    /** Lets the two-second startup animation finish before transitioning. */
    private suspend fun keepStartupVisible(startedAt: Long) {
        val animationStartedAt = withTimeoutOrNull(20_000L) { startupAnimationStarted.await() } ?: startedAt
        val remaining = 2_000L - (SystemClock.elapsedRealtime() - animationStartedAt)
        if (remaining > 0) delay(remaining)
        withTimeoutOrNull(1_000L) { startupAnimationFinished.await() }
    }

    /** Shows the Blender-rendered HereBuy animation on the dark brand gradient. */
    private fun showStartupLoading() {
        applyDarkSystemBars()
        startupAnimationStarted = CompletableDeferred()
        startupAnimationFinished = CompletableDeferred()
        val animation = StartupAnimationView(
            activity = this,
            onAnimationStarted = { animationStartedAt ->
                startupAnimationStarted.complete(animationStartedAt)
            },
            onAnimationFinished = { startupAnimationFinished.complete(Unit) }
        )
        val overlay = FrameLayout(this).apply {
            background = WelcomeBackgroundDrawable(resources)
            addView(animation, FrameLayout.LayoutParams(-1, -1))
        }
        startupOverlay = overlay
        setContentView(overlay)
    }

    /** Holds the finished brand animation and presents the welcome actions. */
    private fun showWelcomeScreen() {
        startupOverlay = null
        applyDarkSystemBars()

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(4), dp(24), dp(24))
        }
        content.addView(android.widget.ImageView(this).apply {
            setImageResource(R.drawable.startup_poster)
            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            contentDescription = "HereBuy house logo"
        }, LinearLayout.LayoutParams(-1, 0, 5f))
        content.addView(TextView(this).apply {
            text = "Neighbourhood\nMarketplace"
            textSize = 21f
            setTextColor(Color.WHITE)
            typeface = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.BOLD)
            this.gravity = Gravity.CENTER
            includeFontPadding = false
            setLineSpacing(0f, 1.02f)
        }, LinearLayout.LayoutParams(-1, -2))
        content.addView(TextView(this).apply {
            text = "Buy • Sell • Connect\nNearby"
            textSize = 13f
            setTextColor(this@MainActivity.getColor(com.nearnest.R.color.hb_header_secondary))
            this.gravity = Gravity.CENTER
            includeFontPadding = false
            setLineSpacing(dp(2).toFloat(), 1f)
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        content.addView(View(this), LinearLayout.LayoutParams(-1, 0, 1.5f))

        content.addView(welcomeButton("Get Started", this@MainActivity.getColor(com.nearnest.R.color.hb_deep_emerald)) {
            showSignupScreen()
        }, LinearLayout.LayoutParams(-1, dp(50)))
        content.addView(welcomeButton("Sign In", this@MainActivity.getColor(com.nearnest.R.color.hb_primary_emerald)) {
            showAuthScreen()
        }, LinearLayout.LayoutParams(-1, dp(50)).apply { topMargin = dp(10) })

        val root = FrameLayout(this).apply {
            background = WelcomeBackgroundDrawable(resources)
            addView(content, FrameLayout.LayoutParams(-1, -1))
            addWelcomeSparkle("✦", Gravity.TOP or Gravity.START, dp(20), dp(150))
            addWelcomeSparkle("✦", Gravity.TOP or Gravity.END, dp(22), dp(205))
            addWelcomeSparkle("✧", Gravity.TOP or Gravity.END, dp(28), dp(142))
        }
        setContentView(root)
    }

    private fun FrameLayout.addWelcomeSparkle(symbol: String, gravity: Int, marginX: Int, marginY: Int) {
        addView(TextView(this@MainActivity).apply {
            text = symbol
            textSize = 18f
            setTextColor(this@MainActivity.getColor(com.nearnest.R.color.hb_deep_emerald))
            alpha = 0.52f
            this.gravity = Gravity.CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, FrameLayout.LayoutParams(dp(28), dp(28), gravity).apply {
            if (gravity and Gravity.RELATIVE_HORIZONTAL_GRAVITY_MASK == Gravity.END) {
                rightMargin = marginX
            } else {
                leftMargin = marginX
            }
            topMargin = marginY
        })
    }

    private fun welcomeButton(label: String, color: Int, onClick: () -> Unit) =
        android.widget.Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 14f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                setColor(color)
                cornerRadius = dp(24).toFloat()
            }
            stateListAnimator = null
            setOnClickListener { onClick() }
        }

    private fun applyDarkSystemBars() {
        window.statusBarColor = this@MainActivity.getColor(com.nearnest.R.color.hb_primary_emerald)
        window.navigationBarColor = this@MainActivity.getColor(com.nearnest.R.color.hb_primary_emerald)
        var flags = window.decorView.systemUiVisibility
        flags = flags and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            flags = flags and View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR.inv()
        }
        window.decorView.systemUiVisibility = flags
    }

    private fun applyLightSystemBars() {
        window.statusBarColor = this@MainActivity.getColor(com.nearnest.R.color.hb_screen_background)
        window.navigationBarColor = this@MainActivity.getColor(com.nearnest.R.color.hb_screen_background)
        var flags = window.decorView.systemUiVisibility or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            flags = flags or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        }
        window.decorView.systemUiVisibility = flags
    }

    /** Muted emerald welcome surface. */
    private class WelcomeBackgroundDrawable(private val paletteResources: android.content.res.Resources) : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        override fun draw(canvas: Canvas) {
            val bounds = bounds
            if (bounds.isEmpty) return
            paint.shader = LinearGradient(
                0f, bounds.top.toFloat(), 0f, bounds.bottom.toFloat(),
                intArrayOf(paletteResources.getColor(com.nearnest.R.color.hb_primary_emerald, null), paletteResources.getColor(com.nearnest.R.color.hb_primary_emerald, null), paletteResources.getColor(com.nearnest.R.color.hb_primary_emerald, null)),
                floatArrayOf(0f, 0.56f, 1f), Shader.TileMode.CLAMP
            )
            canvas.drawRect(bounds, paint)
            paint.shader = RadialGradient(
                bounds.left + bounds.width() * 0.51f,
                bounds.top + bounds.height() * 0.37f,
                bounds.width() * 0.92f,
                intArrayOf(paletteResources.getColor(com.nearnest.R.color.hb_welcome_glow, null), paletteResources.getColor(com.nearnest.R.color.hb_welcome_glow_fade, null), Color.TRANSPARENT),
                floatArrayOf(0f, 0.48f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(bounds, paint)
            paint.shader = null
        }

        override fun setAlpha(alpha: Int) { paint.alpha = alpha }
        override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) { paint.colorFilter = colorFilter }
        @Deprecated("Deprecated in Android")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    /** Removes the startup layer after the initial API and home-screen setup have had time to run. */
    private fun hideStartupLoading() {
        val overlay = startupOverlay ?: return
        (overlay.parent as? ViewGroup)?.removeView(overlay)
        startupOverlay = null
        applyLightSystemBars()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    /** Loads the full-resolution animation away from the UI thread and draws it edge-to-edge. */
    private class StartupAnimationView(
        activity: Activity,
        private val onAnimationStarted: (Long) -> Unit,
        private val onAnimationFinished: () -> Unit
    ) : View(activity) {
        private val mainHandler = Handler(Looper.getMainLooper())
        @Volatile private var animatedImage: AnimatedImageDrawable? = null
        @Volatile private var fallbackMovie: Movie? = null
        private var movieStartedAt = 0L
        private var movieFinishedNotified = false

        init {
            Thread({
                val animated = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    runCatching {
                        ImageDecoder.decodeDrawable(
                            ImageDecoder.createSource(activity.resources, R.raw.startup_animation_hd)
                        ) as? AnimatedImageDrawable
                    }.getOrNull()
                } else null

                if (animated != null) {
                    mainHandler.post {
                        animated.repeatCount = 0
                        animated.callback = this
                        animated.registerAnimationCallback(object : Animatable2.AnimationCallback() {
                            override fun onAnimationEnd(drawable: Drawable) {
                                onAnimationFinished()
                            }
                        })
                        animatedImage = animated
                        animated.start()
                        onAnimationStarted(SystemClock.elapsedRealtime())
                        invalidate()
                    }
                } else {
                    val movie = runCatching {
                        activity.resources.openRawResource(R.raw.startup_animation).use {
                            Movie.decodeStream(it)
                        }
                    }.getOrNull()
                    mainHandler.post {
                        fallbackMovie = movie
                        movieStartedAt = SystemClock.uptimeMillis()
                        onAnimationStarted(SystemClock.elapsedRealtime())
                        if (movie == null) onAnimationFinished()
                        invalidate()
                    }
                }
            }, "HereBuy-startup-image-decoder").apply {
                isDaemon = true
                start()
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val animated = animatedImage
            if (animated != null) {
                drawFit(canvas, animated.intrinsicWidth, animated.intrinsicHeight) { animated.draw(canvas) }
                return
            }

            val movie = fallbackMovie ?: return
            val duration = movie.duration().coerceAtLeast(1)
            val elapsed = (SystemClock.uptimeMillis() - movieStartedAt).coerceAtLeast(0)
            movie.setTime(elapsed.coerceAtMost((duration - 1).toLong()).toInt())
            drawFit(canvas, movie.width(), movie.height()) { movie.draw(canvas, 0f, 0f) }
            if (elapsed < duration) {
                postInvalidateOnAnimation()
            } else if (!movieFinishedNotified) {
                movieFinishedNotified = true
                onAnimationFinished()
            }
        }

        private inline fun drawFit(canvas: Canvas, imageWidth: Int, imageHeight: Int, draw: () -> Unit) {
            if (imageWidth <= 0 || imageHeight <= 0 || width <= 0 || height <= 0) return
            val scale = minOf(width.toFloat() / imageWidth, height.toFloat() / imageHeight)
            val left = (width - imageWidth * scale) / 2f
            val top = (height - imageHeight * scale) / 2f
            canvas.save()
            canvas.clipRect(0f, 0f, width.toFloat(), height.toFloat())
            canvas.translate(left, top)
            canvas.scale(scale, scale)
            draw()
            canvas.restore()
        }

        override fun invalidateDrawable(drawable: Drawable) {
            invalidate()
        }
    }

    /** Displays the sign-in screen and optional authentication message. */
    private fun showAuthScreen(message: String? = null) {
        applyLightSystemBars()
        startupOverlay = null
        authBackAction = null
        val authRepository = AuthRepository(this)
        val authScreen = AuthScreen(this, onCreateAccount = { showSignupScreen() }) { identifier, password, onResult ->
            mainScope.launch(Dispatchers.Main) {
                try {
                    showHomeScreen(authRepository.signIn(identifier, password))
                } catch (error: Exception) {
                    onResult(error.localizedMessage ?: "Sign-in failed. Please try again.", true)
                }
            }
        }
        setContentView(authScreen.createView())
        message?.let { authScreen.showMessage(it, isError = true) }
    }

    /** Displays account creation and wires its API actions. */
    private fun showSignupScreen() {
        applyLightSystemBars()
        authBackAction = { showAuthScreen() }
        val repository = AuthRepository(this)
        val screen = SignupScreen(
            activity = this,
            onBackToSignIn = { showAuthScreen() },
            onOtpSent = { challengeId, email -> showSignupOtpScreen(challengeId, email) },
            onStartSignup = { username, email, password, onResult ->
                mainScope.launch(Dispatchers.Main) {
                    try {
                        val response = repository.beginSignup(username, email, password)
                        onResult(response, response.message, false)
                    } catch (error: Exception) {
                        onResult(null, error.localizedMessage ?: "Could not start signup. Please try again.", true)
                    }
                }
            }
        )
        setContentView(screen.createView())
    }

    /** Displays email verification for the active signup challenge. */
    private fun showSignupOtpScreen(challengeId: String, email: String) {
        applyLightSystemBars()
        authBackAction = { showSignupScreen() }
        val repository = AuthRepository(this)
        val screen = SignupOtpScreen(
            activity = this,
            email = email,
            onBack = { showSignupScreen() },
            onVerify = { code, onResult ->
                mainScope.launch(Dispatchers.Main) {
                    try {
                        val user = repository.verifySignup(challengeId, code)
                        showHomeScreen(user)
                        onResult(user, "", false)
                    } catch (error: Exception) {
                        onResult(null, error.localizedMessage ?: "Code verification failed. Please try again.", true)
                    }
                }
            },
            onResend = { onResult ->
                mainScope.launch(Dispatchers.Main) {
                    try {
                        val response = repository.resendSignupCode(challengeId)
                        onResult(response, response.message, false)
                    } catch (error: Exception) {
                        onResult(null, error.localizedMessage ?: "Could not resend the code.", true)
                    }
                }
            }
        )
        setContentView(screen.createView())
    }

    /** Creates and displays the authenticated home screen. */
    private fun showHomeScreen(currentUser: ApiUser, keepStartupLoading: Boolean = false) {
        if (!keepStartupLoading) applyLightSystemBars()
        authBackAction = null
        val screen = HomeScreen(this, currentUser, onSignOut = {
            mainScope.launch(Dispatchers.Main) {
                AuthRepository(this@MainActivity).signOut()
                homeScreen?.let { previous ->
                    if (hasResumed) previous.onPause()
                    if (hasStarted) previous.onStop()
                    previous.onDestroy()
                }
                homeScreen = null
                showAuthScreen()
            }
        })
        homeScreen = screen
        val homeView = screen.createView(pendingSavedState)
        if (keepStartupLoading) {
            val container = FrameLayout(this)
            container.addView(homeView, FrameLayout.LayoutParams(-1, -1))
            startupOverlay?.let { overlay ->
                (overlay.parent as? ViewGroup)?.removeView(overlay)
                container.addView(overlay, FrameLayout.LayoutParams(-1, -1))
            }
            setContentView(container)
        } else {
            startupOverlay = null
            setContentView(homeView)
        }
        pendingSavedState = null
        pendingChatConversationId?.let { conversationId ->
            screen.openChatConversation(conversationId)
            pendingChatConversationId = null
        }
        if (hasStarted) screen.onStart()
        if (hasResumed) screen.onResume()
        prepareProductNotifications()
    }

    /** Routes notification taps to the referenced chat, including while the app is already open. */
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        pendingChatConversationId = intent.getStringExtra(CHAT_CONVERSATION_EXTRA)
        pendingChatConversationId?.let { conversationId ->
            homeScreen?.openChatConversation(conversationId)
            if (homeScreen != null) pendingChatConversationId = null
        }
    }

    /** Requests notification access once and retrieves/registers this installation's Firebase token. */
    private fun prepareProductNotifications() {
        val firebaseConfigured = HereBuyPush.initialize(this)
        if (!firebaseConfigured) HereBuyPush.createChannel(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            val preferences = getSharedPreferences("herebuy_push", MODE_PRIVATE)
            if (preferences.getBoolean("permission_prompted", false)) return
            android.app.AlertDialog.Builder(this)
                .setTitle("HereBuy notifications")
                .setMessage("Allow alerts for new encrypted messages and nearby products, even when HereBuy is closed.")
                .setNegativeButton("Not now") { _, _ -> preferences.edit().putBoolean("permission_prompted", true).apply() }
                .setPositiveButton("Continue") { _, _ ->
                    preferences.edit().putBoolean("permission_prompted", true).apply()
                    requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_NOTIFICATIONS)
                }
                .show()
            return
        }
        if (firebaseConfigured) fetchPushToken()
    }

    /** Saves the refreshed token and gives it to the active home screen for backend registration. */
    private fun fetchPushToken() {
        runCatching { FirebaseMessaging.getInstance().token }
            .onSuccess { task ->
                task.addOnSuccessListener { token ->
                    HereBuyPush.saveToken(this, token)
                    homeScreen?.setPushToken(token)
                }
                task.addOnFailureListener { error ->
                    android.util.Log.w("HereBuy", "Could not get product notification token", error)
                }
            }
            .onFailure { error -> android.util.Log.w("HereBuy", "Firebase push is unavailable", error) }
    }

    /** Displays a user-facing status or form validation message. */
    private fun showMessage(message: String, onRetry: (() -> Unit)? = null) {
        applyLightSystemBars()
        startupOverlay = null
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(28), dp(24), dp(28), dp(24))
            setBackgroundColor(this@MainActivity.getColor(com.nearnest.R.color.hb_screen_background))
        }
        content.addView(TextView(this).apply {
            text = message
            textSize = 15f
            setTextColor(this@MainActivity.getColor(com.nearnest.R.color.hb_text_primary))
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(-1, -2))
        onRetry?.let { retry ->
            content.addView(android.widget.Button(this).apply {
                text = "Try again"
                setOnClickListener { retry() }
            }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(14) })
        }
        setContentView(FrameLayout(this).apply {
            addView(content, FrameLayout.LayoutParams(-1, -1))
        })
    }

    /** Marks the activity started and starts the active home screen. */
    override fun onStart() {
        super.onStart()
        hasStarted = true
        homeScreen?.onStart()
    }

    /** Marks the activity resumed and resumes the active home screen. */
    override fun onResume() {
        super.onResume()
        hasResumed = true
        homeScreen?.onResume()
    }

    /** Pauses the active home screen before the activity leaves the foreground. */
    override fun onPause() {
        hasResumed = false
        homeScreen?.onPause()
        super.onPause()
    }

    /** Stops the active home screen when the activity is no longer visible. */
    override fun onStop() {
        hasStarted = false
        homeScreen?.onStop()
        super.onStop()
    }

    /** Forwards Android low-memory notification to the map view. */
    override fun onLowMemory() {
        super.onLowMemory()
        homeScreen?.onLowMemory()
    }

    /** Releases resources and cancels work owned by this screen. */
    override fun onDestroy() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            onBackInvokedDispatcher.unregisterOnBackInvokedCallback(platformBackCallback)
        }
        homeScreen?.onDestroy()
        mainScope.cancel()
        super.onDestroy()
    }

    /** Saves state needed to restore the current view. */
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        homeScreen?.onSaveInstanceState(outState)
    }

    @Deprecated("Deprecated on Android 13+, retained for system back handling")
    /** Routes Android system Back through the active screen stack before leaving the activity. */
    override fun onBackPressed() {
        if (handleAppBack()) return
        super.onBackPressed()
    }

    /** Routes system Back to the active screen or authentication flow. */
    private fun handleAppBack(): Boolean {
        if (homeScreen?.handleBackPressed() == true) return true
        val backAction = authBackAction ?: return false
        backAction()
        return true
    }

    @Deprecated("Deprecated on Android, retained for runtime permission callback compatibility")
    /** Handles the result of the device location permission prompt. */
    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        homeScreen?.onRequestPermissionsResult(requestCode, grantResults)
        if (requestCode == REQUEST_NOTIFICATIONS && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            fetchPushToken()
        }
    }

    @Deprecated("Used to receive the system camera result")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: android.content.Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        homeScreen?.onActivityResult(requestCode, resultCode, data)
    }

    private companion object {
        const val REQUEST_NOTIFICATIONS = 7_302
        const val CHAT_CONVERSATION_EXTRA = "chat_conversation_id"
    }
}
