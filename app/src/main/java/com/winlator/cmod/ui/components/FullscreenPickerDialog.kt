package com.winlator.cmod.ui.components

import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.view.Gravity
import android.view.KeyEvent
import android.view.ViewGroup
import android.view.WindowManager
import androidx.activity.ComponentDialog
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.winlator.cmod.R

/** Неплавающее окно: размеры не ограничиваются layout-обёрткой Compose Dialog. */
@Composable
internal fun FullscreenPickerDialog(
    onDismissRequest: () -> Unit,
    backgroundColor: Color,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val sourceView = LocalView.current
    val parentComposition = rememberCompositionContext()
    val dismiss by rememberUpdatedState(onDismissRequest)
    val currentContent by rememberUpdatedState(content)

    DisposableEffect(context, sourceView, parentComposition, backgroundColor) {
        val dialog = ComponentDialog(context, R.style.BindingPickerFullscreenDialog)
        val window = requireNotNull(dialog.window)
        val composeView = ComposeView(dialog.context).apply {
            setParentCompositionContext(parentComposition)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent { currentContent() }
        }
        dialog.setContentView(
            composeView,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        dialog.setCancelable(true)
        dialog.setCanceledOnTouchOutside(false)
        dialog.setOnCancelListener { dismiss() }
        dialog.setOnKeyListener { _, keyCode, event ->
            if (keyCode == KeyEvent.KEYCODE_ESCAPE) {
                if (event.action == KeyEvent.ACTION_UP) dialog.cancel()
                true
            } else {
                false
            }
        }

        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.setBackgroundDrawable(ColorDrawable(backgroundColor.toArgb()))
        window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        val sourceFlags = (sourceView.rootView.layoutParams as? WindowManager.LayoutParams)?.flags ?: 0
        if (sourceFlags and WindowManager.LayoutParams.FLAG_SECURE != 0) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                } else {
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }
        }
        dialog.show()
        window.decorView.setPadding(0, 0, 0, 0)
        window.setGravity(Gravity.FILL)
        window.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            isAppearanceLightStatusBars = backgroundColor.luminance() > 0.5f
            isAppearanceLightNavigationBars = backgroundColor.luminance() > 0.5f
        }

        onDispose {
            dialog.setOnCancelListener(null)
            dialog.dismiss()
            composeView.disposeComposition()
        }
    }
}
