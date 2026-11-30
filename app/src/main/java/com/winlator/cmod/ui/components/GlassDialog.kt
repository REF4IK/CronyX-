package com.winlator.cmod.ui.components

import android.app.Activity
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.View
import android.view.Window
import android.view.WindowManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.window.Dialog as ComposeDialog

/** Стандартное окно Dialog с локальной стеклянной подложкой исходного окна. */
@Composable
fun GlassDialog(
    onDismissRequest: () -> Unit,
    properties: DialogProperties = DialogProperties(),
    captureUnderlay: Boolean = true,
    content: @Composable () -> Unit,
) {
    // LocalView внутри ComposeDialog уже относится к новому окну.
    val sourceView = LocalView.current
    val sourceWindow = if (captureUnderlay) sourceView.findGlassSourceWindow() else null
    ComposeDialog(onDismissRequest = onDismissRequest, properties = properties) {
        GlassDialogBackdrop(sourceView, sourceWindow, captureUnderlay, content)
    }
}

/** Можно использовать внутри GlassAlertDialog, передав исходное окно снаружи Dialog. */
@Composable
internal fun GlassDialogBackdrop(
    sourceView: View,
    sourceWindow: Window?,
    captureUnderlay: Boolean = true,
    content: @Composable () -> Unit,
) {
    GlassBackdropHost(
        // Размер окна по-прежнему определяется только содержимым диалога.
        modifier = Modifier,
        captureContent = false,
        showBackdrop = false,
        backdrop = {
            if (captureUnderlay) {
                WindowSnapshotLayer(sourceView, sourceWindow)
            } else {
                // Стекло диалога не должно повторять строки и кнопки редактора под ним.
                val background = MaterialTheme.colorScheme.background.copy(alpha = 1f)
                Canvas(Modifier.fillMaxSize()) { drawRect(background) }
            }
        },
        content = content,
    )
}

@Composable
private fun WindowSnapshotLayer(sourceView: View, sourceWindow: Window?) {
    val destinationView = LocalView.current
    val sourceDecor = sourceWindow?.peekDecorView()
    val fallbackColor = MaterialTheme.colorScheme.background.copy(alpha = 1f)
    var sourceSize by remember(sourceDecor) {
        mutableStateOf(sourceDecor?.let { IntSize(it.width, it.height) } ?: IntSize.Zero)
    }
    var snapshot by remember(sourceView, sourceWindow, sourceDecor, destinationView, sourceSize) {
        mutableStateOf<ImageBitmap?>(null)
    }
    var destinationCoordinates by remember(destinationView) { mutableStateOf<LayoutCoordinates?>(null) }
    val sourcePosition = remember(sourceDecor) { IntArray(2) }
    val destinationScreen = remember(destinationView) { IntArray(2) }
    val destinationWindow = remember(destinationView) { IntArray(2) }

    DisposableEffect(sourceDecor) {
        val listener = View.OnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
            sourceSize = IntSize(view.width, view.height)
        }
        sourceDecor?.addOnLayoutChangeListener(listener)
        onDispose { sourceDecor?.removeOnLayoutChangeListener(listener) }
    }

    // Один запрос на окно и размер. Рекомпозиция и новые кадры видео его не повторяют.
    DisposableEffect(sourceView, sourceWindow, sourceDecor, destinationView, sourceSize) {
        var alive = true
        val copySize = sourceSize
        val copy = Runnable {
            if (alive && sourceWindow != null && sourceDecor != null &&
                !sourceWindow.hasGlassSecureFlag() && sourceDecor.isAttachedToWindow &&
                copySize.width > 0 && copySize.height > 0 &&
                sourceDecor.width == copySize.width && sourceDecor.height == copySize.height
            ) {
                try {
                    val bitmap = Bitmap.createBitmap(copySize.width, copySize.height, Bitmap.Config.ARGB_8888)
                    PixelCopy.request(
                        sourceWindow,
                        Rect(0, 0, copySize.width, copySize.height),
                        bitmap,
                        { result ->
                            if (alive) {
                                snapshot = if (result == PixelCopy.SUCCESS &&
                                    !sourceWindow.hasGlassSecureFlag() && sourceDecor.isAttachedToWindow &&
                                    sourceDecor.width == copySize.width && sourceDecor.height == copySize.height
                                ) bitmap.asImageBitmap() else null
                            }
                            // Bitmap не recycle: PixelCopy и отложенная отрисовка владеют ссылками.
                        },
                        Handler(Looper.getMainLooper()),
                    )
                } catch (_: Exception) {
                    if (alive) snapshot = null
                } catch (_: OutOfMemoryError) {
                    if (alive) snapshot = null
                }
            }
        }
        // После текущего layout; PixelCopy берёт буфер только исходного окна.
        sourceDecor?.post(copy)
        onDispose {
            alive = false
            sourceDecor?.removeCallbacks(copy)
        }
    }

    // Host помещает backdrop в matchParentSize: Canvas не влияет на размер диалога.
    Canvas(
        modifier = Modifier
            .fillMaxSize()
            .clipToBounds()
            .onGloballyPositioned { destinationCoordinates = it },
    ) {
        drawRect(fallbackColor)
        val image = snapshot ?: return@Canvas
        val coordinates = destinationCoordinates
        if (coordinates?.isAttached != true || sourceWindow == null ||
            sourceWindow.hasGlassSecureFlag() || sourceDecor?.isAttachedToWindow != true
        ) return@Canvas
        val inWindow = coordinates.positionInWindow()
        if (!inWindow.x.isFinite() || !inWindow.y.isFinite()) return@Canvas
        destinationView.getLocationOnScreen(destinationScreen)
        destinationView.getLocationInWindow(destinationWindow)
        val destinationPosition = inWindow + Offset(
            (destinationScreen[0] - destinationWindow[0]).toFloat(),
            (destinationScreen[1] - destinationWindow[1]).toFloat(),
        )
        sourceDecor.getLocationOnScreen(sourcePosition)
        drawImage(
            image = image,
            topLeft = Offset(sourcePosition[0].toFloat(), sourcePosition[1].toFloat()) - destinationPosition,
        )
    }
}

private fun Window.hasGlassSecureFlag(): Boolean =
    attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0

private fun View.findGlassSourceWindow(): Window? {
    (this as? DialogWindowProvider)?.let { return it.window }
    var ancestor = parent
    while (ancestor != null) {
        (ancestor as? DialogWindowProvider)?.let { return it.window }
        ancestor = ancestor.parent
    }

    var currentContext = context
    while (true) {
        when (val candidate = currentContext) {
            is Activity -> return candidate.window
            is ContextWrapper -> {
                val base = candidate.baseContext
                if (base === candidate) return null
                currentContext = base
            }
            else -> return null
        }
    }
}
