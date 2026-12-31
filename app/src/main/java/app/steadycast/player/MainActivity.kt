package app.steadycast.player

import android.annotation.SuppressLint
import android.app.UiModeManager
import android.app.PictureInPictureParams
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.util.Rational
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import app.steadycast.player.ui.AppRoot

class MainActivity : ComponentActivity() {
    private val model: AppModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The app is dark whatever the phone's own theme, so the clock and buttons are always light.
        SystemBarStyle.dark(Color.TRANSPARENT).let { enableEdgeToEdge(it, it) }
        val tv = isTv()
        model.openOnGroup(tv)
        setContent { AppRoot(model, tv) }
    }

    private var backHeld = false

    /** Handled here because the screen that had focus may be gone before Back is let go. */
    @SuppressLint("RestrictedApi") // Lint mistakes Activity's own method for a private one of AndroidX.
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode != KeyEvent.KEYCODE_BACK) return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) backHeld = false
        else if (event.action == KeyEvent.ACTION_DOWN && !backHeld) model.holdBack?.let { backHeld = true; it() }
        return backHeld || super.dispatchKeyEvent(event)
    }

    /** Starts picture-in-picture, or null where it isn't available. */
    fun pictureInPicture(): (() -> Unit)? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || !packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return null
        return {
            val shape = PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9)).build()
            // The person can turn this off per app in system settings, and then it throws.
            if (runCatching { enterPictureInPictureMode(shape) }.getOrDefault(false) == false) model.say("Picture-in-picture is turned off for this app.")
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (model.settings.pipOnHome && model.screen == Screen.PLAYER && model.player.playing) pictureInPicture()?.invoke()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        model.inPip = isInPictureInPictureMode
    }

    override fun onStart() {
        super.onStart()
        model.onForeground()
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) model.onBackground()
    }

    private fun isTv(): Boolean {
        val mode = (getSystemService(Context.UI_MODE_SERVICE) as UiModeManager).currentModeType
        return mode == Configuration.UI_MODE_TYPE_TELEVISION ||
            packageManager.hasSystemFeature("android.software.leanback") ||
            packageManager.hasSystemFeature("amazon.hardware.fire_tv")
    }
}
