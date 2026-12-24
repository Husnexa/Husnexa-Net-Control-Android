package com.husnexa.netcontrol.ui

import android.app.Activity
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy

private var secureUsers = 0

/** While a password is readable the screen is left out of screenshots, recordings and the recent-apps preview. */
@Composable
fun SecureWhile(visible: Boolean) {
    val window = (LocalContext.current as? Activity)?.window ?: return
    DisposableEffect(visible, window) {
        if (visible && ++secureUsers == 1) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { if (visible && --secureUsers == 0) window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }
}

/** The same for a dialog, which has its own window. */
fun secureDialog(visible: Boolean) = DialogProperties(securePolicy = if (visible) SecureFlagPolicy.SecureOn else SecureFlagPolicy.Inherit)
