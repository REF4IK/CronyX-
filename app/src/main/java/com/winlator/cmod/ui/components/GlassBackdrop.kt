package com.winlator.cmod.ui.components

import android.app.Activity
import android.content.ContextWrapper
import android.view.View
import android.view.Window
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import io.github.itshedimisawi.vitro.Glass
import io.github.itshedimisawi.vitro.GlassAppearance
import io.github.itshedimisawi.vitro.GlassBackdrop
import io.github.itshedimisawi.vitro.glassBackdrop
import io.github.itshedimisawi.vitro.glassEffect
import io.github.itshedimisawi.vitro.rememberGlassBackdrop
import io.github.itshedimisawi.vitro.rememberGlassEffectState
import com.winlator.cmod.core.MmkvPreferences
import com.winlator.cmod.ui.screens.WallpaperLayer
import com.winlator.cmod.ui.screens.wallpaperOffsetXKey
import com.winlator.cmod.ui.screens.wallpaperOffsetYKey
import com.winlator.cmod.ui.screens.wallpaperScaleKey
import com.winlator.cmod.ui.theme.ThemePrefs
import com.winlator.cmod.ui.theme.observeFloat
import com.winlator.cmod.ui.theme.observeInt
import com.winlator.cmod.ui.theme.observeString

/** A — только фон; B — фон вместе с экраном. Панель никогда не читает сама себя. */
private class GlassLayers(
    val background: GlassBackdrop,
    val scene: GlassBackdrop,
    val backgroundLayer: GraphicsLayer,
    val view: View,
) {
    var backgroundCoordinates: LayoutCoordinates? = null
    var sceneReady by mutableStateOf(false)
}

private val LocalGlassLayers = staticCompositionLocalOf<GlassLayers?> { null }
private val LocalGlassSceneCapture = staticCompositionLocalOf<View?> { null }

/** M3-листы создают своё окно; им нужен локальный источник, как обычному Dialog. */
@Composable
internal fun GlassWindowBackdrop(content: @Composable () -> Unit) {
    val layers = LocalGlassLayers.current
    val view = LocalView.current
    if (layers != null && layers.view !== view) {
        val sourceWindow = remember(layers.view) { glassSourceWindow(layers.view) }
        GlassDialogBackdrop(layers.view, sourceWindow, content = content)
    } else {
        content()
    }
}

private fun glassSourceWindow(view: View): Window? {
    var parent = view.parent
    while (parent != null) {
        if (parent is DialogWindowProvider) return parent.window
        parent = parent.parent
    }
    var context = view.context
    while (context is ContextWrapper) {
        if (context is Activity) return context.window
        val base = context.baseContext
        if (base === context) break
        context = base
    }
    return (context as? Activity)?.window
}

/** Фон отдельных Compose-активностей с теми же пользовательскими обоями. */
@Composable
fun AppGlassBackdrop(content: @Composable () -> Unit) {
    val prefs = remember { MmkvPreferences() }
    val path by prefs.observeString(ThemePrefs.UI_WALLPAPER, "")
    val blur by prefs.observeInt(ThemePrefs.UI_WALLPAPER_BLUR, 20)
    val darken by prefs.observeInt(ThemePrefs.UI_WALLPAPER_DARKEN, 40)
    val landscape = LocalConfiguration.current.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    val scale by prefs.observeFloat(wallpaperScaleKey(landscape), 1f)
    val offsetX by prefs.observeFloat(wallpaperOffsetXKey(landscape), 0f)
    val offsetY by prefs.observeFloat(wallpaperOffsetYKey(landscape), 0f)
    GlassBackdropHost(
        backdrop = {
            WallpaperLayer(path, blur, darken, scale, offsetX, offsetY, Modifier.fillMaxSize())
        },
        content = content,
    )
}

/**
 * Локальный источник для каждого экрана и Android-окна. Фоновая запись повторно
 * используется сценой на GPU, без второго проигрывателя и снимков на каждый кадр.
 * Явный Modifier без fillMaxSize сохраняет wrap-content у окон Dialog.
 */
@Composable
fun GlassBackdropHost(
    modifier: Modifier = Modifier.fillMaxSize(),
    captureContent: Boolean = true,
    showBackdrop: Boolean = true,
    backdrop: @Composable () -> Unit,
    content: @Composable () -> Unit,
) {
    val background = rememberGlassBackdrop(includeSiblingGlass = false)
    val scene = rememberGlassBackdrop(includeSiblingGlass = false)
    val backgroundLayer = rememberGraphicsLayer()
    val hiddenLayer = if (!showBackdrop) rememberGraphicsLayer() else null
    val view = LocalView.current
    val layers = remember(background, scene, backgroundLayer, view) {
        GlassLayers(background, scene, backgroundLayer, view)
    }
    DisposableEffect(layers) {
        onDispose {
            layers.backgroundCoordinates = null
            layers.sceneReady = false
        }
    }
    CompositionLocalProvider(LocalGlassLayers provides layers) {
        Box(modifier) {
            Box(
                Modifier
                    .matchParentSize()
                    .onGloballyPositioned { layers.backgroundCoordinates = it }
                    .then(
                        if (hiddenLayer != null) Modifier.drawWithContent {
                            // Источник диалога записывается, но не рисует светлый
                            // прямоугольник в отступах вокруг закруглённой панели.
                            hiddenLayer.record { this@drawWithContent.drawContent() }
                        } else Modifier,
                    )
                    .glassBackdrop(background)
                    .drawWithContent {
                        backgroundLayer.record { this@drawWithContent.drawContent() }
                        drawLayer(backgroundLayer)
                    },
            ) { backdrop() }
            if (captureContent) {
                GlassSceneContent { content() }
            } else {
                content()
            }
        }
    }
}

/** Захват тела экрана; плавающая навигация и лист «Ещё» остаются снаружи. */
@Composable
fun GlassSceneContent(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val layers = LocalGlassLayers.current
    val view = LocalView.current
    if (layers == null || layers.view !== view) {
        Box(modifier, content = content)
        return
    }
    var coordinates by remember(layers) { mutableStateOf<LayoutCoordinates?>(null) }
    DisposableEffect(layers) {
        onDispose { layers.sceneReady = false }
    }
    CompositionLocalProvider(LocalGlassSceneCapture provides view) {
        Box(
            modifier
                .onGloballyPositioned {
                    coordinates = it
                    layers.sceneReady = true
                }
                .glassBackdrop(layers.scene)
                .drawWithContent {
                    val backgroundCoordinates = layers.backgroundCoordinates
                    val scenePosition = coordinates
                    if (backgroundCoordinates?.isAttached == true && scenePosition?.isAttached == true) {
                        val offset = backgroundCoordinates.positionInWindow() - scenePosition.positionInWindow()
                        if (offset.x.isFinite() && offset.y.isFinite()) {
                            translate(offset.x, offset.y) { drawLayer(layers.backgroundLayer) }
                        }
                    }
                    drawContent()
                },
            content = content,
        )
    }
}

/**
 * Единый материал для панелей, карточек и навигации. Отдельные окна должны
 * создавать свой GlassBackdropHost: LayoutCoordinates разных окон несовместимы.
 */
@Composable
fun Modifier.glassPanel(
    shape: Shape = RoundedCornerShape(GlassTokens.CardRadius),
    elevation: Dp = 0.dp,
    prominent: Boolean = false,
    useScene: Boolean = false,
    tint: Color? = null,
): Modifier {
    val layers = LocalGlassLayers.current
    val view = LocalView.current
    val dark = glassIsDark()
    if (layers == null || layers.view !== view) {
        return this
            .shadow(elevation, shape, clip = false)
            .clip(shape)
            .background(glassSheetFill())
            .then(if (tint != null) Modifier.background(tint) else Modifier)
            .background(glassFillBrush())
            .border(glassBorder(), shape)
    }
    val canReadScene = useScene && layers.sceneReady && LocalGlassSceneCapture.current !== view
    val source = if (canReadScene) layers.scene else layers.background
    val material = remember(dark, elevation, prominent, tint) {
        val base = Glass.Regular.copy(
            appearance = if (dark) GlassAppearance.Dark else GlassAppearance.Light,
            blurRadius = if (prominent) 24.dp else 16.dp,
            shadowRadius = elevation,
            shadowOffset = if (elevation > 0.dp) 2.dp else 0.dp,
            shadowOpacity = if (elevation > 0.dp) 0.18f else 0f,
        )
        if (tint != null) base.tint(tint) else base
    }
    val cornerShape = shape as? CornerBasedShape ?: RoundedCornerShape(GlassTokens.CardRadius)
    val effectState = rememberGlassEffectState()
    return this
        .glassEffect(source, material, cornerShape, state = effectState)
        // Keep text/icons in their own display list: scrolling glass only records
        // its optical surface, while Compose invalidates content when it changes.
        .graphicsLayer()
        .clip(shape)
        .then(if (effectState.isBackdropAvailable) Modifier else Modifier.background(glassSheetFill()))
        .then(if (!effectState.isBackdropAvailable && tint != null) Modifier.background(tint) else Modifier)
        .border(glassBorder(), shape)
}
