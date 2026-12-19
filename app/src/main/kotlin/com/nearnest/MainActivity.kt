// FILE GUIDE: Owns app startup, authentication entry points, screen transitions, and Android system back dispatch.
// Change this file for the behavior described above; see workbook.md for its symbol map.

package com.nearnest

import android.app.Activity
import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.os.Build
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
import kotlinx.coroutines.launch

/** Coordinates app startup, authentication, lifecycle, and navigation back handling. */

class MainActivity : Activity() {
    private val mainScope: CoroutineScope = MainScope()
    private var homeScreen: HomeScreen? = null
    private var startupOverlay: View? = null
    private val startupAnimationFinished = CompletableDeferred<Unit>()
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

        val overlay = StartupVideoView(this) { startupAnimationFinished.complete(Unit) }
        val startupContent = FrameLayout(this).apply {
            addView(overlay, FrameLayout.LayoutParams(-1, -1))
        }
        applyLightSystemBars()
        window.navigationBarColor = getColor(R.color.hb_background)
        startupOverlay = overlay
        setContentView(startupContent)
        mainScope.launch(Dispatchers.Main) {
            val authRepository = AuthRepository(this@MainActivity)
            if (!authRepository.hasSession()) {
                startupAnimationFinished.await()
                showWelcomeScreen()
                return@launch
            }
            try {
                val user = authRepository.fetchCurrentUser()
                showHomeScreen(user, keepStartupLoading = true)
                startupAnimationFinished.await()
                hideStartupLoading()
                prepareProductNotifications()
            } catch (error: Exception) {
                startupAnimationFinished.await()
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

    private fun showWelcomeScreen() {
        val intro = startupOverlay
        val container = intro?.parent as? FrameLayout
        startupOverlay = null
        applyLightSystemBars()
        window.navigationBarColor = getColor(R.color.hb_surface_secondary)
        val welcome = com.nearnest.ui.auth.WelcomeScreen(this, ::showSignupScreen) { showAuthScreen() }
        if (intro != null && container != null && com.nearnest.ui.auth.welcomeMotionEnabled(this)) {
            container.addView(welcome, 0, FrameLayout.LayoutParams(-1, -1))
            intro.animate().alpha(0f).setDuration(190).withEndAction { container.removeView(intro) }.start()
            welcome.reveal()
        } else {
            setContentView(welcome)
        }
    }

    private fun applyLightSystemBars() {
        window.statusBarColor = this@MainActivity.getColor(com.nearnest.R.color.hb_screen_background)
        window.navigationBarColor = this@MainActivity.getColor(com.nearnest.R.color.hb_nav_background)
        var flags = window.decorView.systemUiVisibility or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            flags = flags or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        }
        window.decorView.systemUiVisibility = flags
    }

    /** Reveals the signed-in home screen once playback and startup setup are complete. */
    private fun hideStartupLoading() {
        val overlay = startupOverlay ?: return
        (overlay.parent as? ViewGroup)?.removeView(overlay)
        startupOverlay = null
        applyLightSystemBars()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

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
        val startupContainer = if (keepStartupLoading) startupOverlay?.parent as? FrameLayout else null
        if (startupContainer != null) {
            startupContainer.addView(homeView, 0, FrameLayout.LayoutParams(-1, -1))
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
        if (!keepStartupLoading) prepareProductNotifications()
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
