package com.winlator.cmod.steam.ui

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.winlator.cmod.steam.SteamLibrary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Glide/Coil-обёртка для URL-арта (аватары, скриншоты, баннеры загрузок). */
@Composable
fun SteamArt(url: String, modifier: Modifier) {
    if (url.isBlank()) {
        Box(modifier.background(BpColors.Card))
        return
    }
    AsyncImage(
        model = url,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        placeholder = ColorPainter(BpColors.Card),
        error = ColorPainter(BpColors.Card),
        modifier = modifier,
    )
}

/** Размер кеша обложек: восьмая часть кучи, чтобы не выбить игру из памяти. */
private val artCache = object : LruCache<String, ImageBitmap>((Runtime.getRuntime().maxMemory() / 8).toInt()) {
    override fun sizeOf(key: String, value: ImageBitmap): Int = value.width * value.height * 4
}

private fun decodeSampled(file: File, maxDimension: Int): ImageBitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (bounds.outWidth / (sample * 2) >= maxDimension && bounds.outHeight / (sample * 2) >= maxDimension) sample *= 2
    val options = BitmapFactory.Options().apply { inSampleSize = sample }
    return runCatching { BitmapFactory.decodeFile(file.path, options)?.asImageBitmap() }.getOrNull()
}

/**
 * Битмап из кеша steam-art (kind: cover / banner / hero).
 * requestArtwork докачивает в фоне и бампает artworkVersion — эффект перечитает файл.
 */
@Composable
fun rememberSteamArtBitmap(id: Int, kind: String): ImageBitmap? {
    val context = LocalContext.current
    val revision = SteamLibrary.artworkVersion
    val bitmap by produceState<ImageBitmap?>(null, id, kind, revision) {
        value = withContext(Dispatchers.IO) {
            if (id <= 0) return@withContext null
            SteamLibrary.requestArtwork(context, "steam://$id", kind)
            val file = File(context.cacheDir, "steam-art/$id-$kind.jpg")
            if (!file.isFile) return@withContext null
            val key = "${file.path}:${file.lastModified()}:${file.length()}:$kind"
            artCache.get(key)?.let { return@withContext it }
            val max = if (kind == "hero") 1280 else 512
            decodeSampled(file, max)?.also { artCache.put(key, it) }
        }
    }
    return bitmap
}

/**
 * Фон экрана Big Picture: размытый hero-art + затемняющий градиент.
 */
@Composable
fun SteamBackdrop(hero: ImageBitmap?, modifier: Modifier = Modifier) {
    Crossfade(targetState = hero, animationSpec = tween(350), label = "steam-hero-bg", modifier = modifier) { art ->
        if (art != null) {
            androidx.compose.foundation.Image(
                bitmap = art,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().blur(40.dp),
            )
        } else {
            Box(Modifier.fillMaxSize().background(SteamFallbackGradient()))
        }
    }
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.45f), Color.Black.copy(alpha = 0.86f)))))
}

@Composable
fun SteamFallbackGradient(): Brush {
    val scheme = androidx.compose.material3.MaterialTheme.colorScheme
    return Brush.verticalGradient(listOf(scheme.background, Color(0xFF0B0D12)))
}

/** Нижняя подсказка геймпада в стиле Big Picture: белые кейкапы + подпись. */
@Composable
fun SteamHintBar(hints: List<Pair<String, String>>, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().background(BpColors.BgDeep.copy(alpha = 0.92f)).padding(horizontal = 14.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.End,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        hints.forEachIndexed { index, (key, label) ->
            if (index > 0) Spacer(Modifier.width(14.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                BpKeycap(key)
                Text(label.uppercase(), color = BpColors.Dim, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}
