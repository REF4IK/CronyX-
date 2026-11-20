package com.winlator.cmod.steam.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.ThumbUp
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.winlator.cmod.R
import com.winlator.cmod.ui.components.glassBorder
import com.winlator.cmod.ui.components.glassFillBrush
import com.winlator.cmod.ui.components.glassSheetFill
import com.winlator.cmod.ui.uiStr
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Цвета и примитивы в стиле Steam Big Picture (по референсам photooo/).
 * Тёмный сине-серый фон, карточки #1F2730, белая выбранная пилюля, синий акцент Valve.
 */
object BpColors {
    val Bg = Color(0xFF0B0B0D)
    val BgDeep = Color(0xFF08080A)
    val TopBar = Color(0xFF0E0E11)
    val Card = Color(0xCC14161D)
    val CardLight = Color(0xCC1D202A)
    val News = Color(0xB312151D)
    val Button = Color(0xB31B1E27)
    val Text = Color(0xFFF2F2F4)
    val Dim = Color(0xFF9A9AA0)
    val Blue = Color(0xFF2E9BF0)
    val BlueText = Color(0xFF7FC7FF)
    val Accent = Color(0xFF2E9BF0)
    val AccentSoft = Color(0xFF7FC7FF)
    val AccentContainer = Color(0x332E9BF0)
    val OnAccent = Color(0xFF04121F)
    val PillSelected = AccentContainer
    val PillSelectedText = Color(0xFFEAF5FF)
    val Calendar = Color(0xB3101219)
    val CalendarHeader = Color(0xCC1A1D26)
    val Red = Color(0xFFFF6B6B)
    val Badge = Color(0xFF2E9BF0)
}

/** Фоновый слой CronyX: тёмный градиент + мягкие синие свечения под стеклом. */
@Composable
fun BpBackdrop(modifier: Modifier = Modifier) {
    Box(
        modifier.fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xFF08090D), Color(0xFF0D1017), Color(0xFF07080C)),
                ),
            )
            .drawBehind {
                drawCircle(
                    color = Color(0x3D2E9BF0),
                    radius = size.minDimension * 0.95f,
                    center = Offset(size.width * 0.88f, size.height * 0.04f),
                )
                drawCircle(
                    color = Color(0x242E9BF0),
                    radius = size.minDimension * 0.75f,
                    center = Offset(size.width * 0.06f, size.height * 0.92f),
                )
                drawCircle(
                    color = Color(0x14FFFFFF),
                    radius = size.minDimension * 0.5f,
                    center = Offset(size.width * 0.45f, size.height * 0.55f),
                )
            },
    )
}

/**
 * Стеклянная карточка CronyX: тёмная полупрозрачная база, градиентная грань,
 * тонкая рамка и тень. Всё содержимое — обычный Column.
 */
@Composable
fun BpGlassPanel(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(26.dp),
    tint: Color = Color.Transparent,
    hazeState: HazeState? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val border = glassBorder()
    val blur = if (hazeState != null) {
        Modifier.hazeEffect(
            hazeState,
            HazeStyle(
                backgroundColor = Color(0xD90B0D12),
                tints = listOf(HazeTint(Color.White.copy(alpha = 0.03f))),
                blurRadius = 24.dp,
                noiseFactor = 0f,
            ),
        )
    } else Modifier
    Column(
        modifier
            .shadow(14.dp, shape, clip = false, ambientColor = Color.Black.copy(alpha = 0.35f), spotColor = Color.Black.copy(alpha = 0.35f))
            .clip(shape)
            .then(blur)
            .then(if (hazeState == null) Modifier.background(Color(0xCC13151C)).background(glassFillBrush()) else Modifier)
            .then(if (tint != Color.Transparent) Modifier.background(tint) else Modifier)
            .border(border, shape),
        content = content,
    )
}


@Composable
fun BpPill(text: String, selected: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    val bg = if (selected) BpColors.Accent.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.055f)
    val fg = if (selected) BpColors.PillSelectedText else BpColors.Dim
    Box(
        Modifier
            .shadow(if (selected) 10.dp else 0.dp, shape, ambientColor = BpColors.Accent.copy(alpha = 0.35f), spotColor = BpColors.Accent.copy(alpha = 0.35f))
            .clip(shape)
            .background(glassFillBrush())
            .background(bg)
            .border(1.dp, if (selected) BpColors.Accent.copy(alpha = 0.55f) else Color.White.copy(alpha = 0.10f), shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Text(
            text.uppercase(),
            color = fg, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
            style = TextStyle(letterSpacing = 0.6.sp),
            maxLines = 1,
        )
    }
}

/** Маленький фильтр-чип: тёмная пилюля, выбранная — синий текст. */
@Composable
fun BpChip(text: String, modifier: Modifier = Modifier, selected: Boolean = false, icon: ImageVector? = null, onClick: (() -> Unit)? = null) {
    val shape = RoundedCornerShape(50)
    val fg = if (selected) BpColors.PillSelectedText else BpColors.Dim
    Row(
        modifier
            .clip(shape)
            .background(glassFillBrush())
            .background(if (selected) BpColors.Accent.copy(alpha = 0.20f) else Color.White.copy(alpha = 0.05f))
            .border(1.dp, if (selected) BpColors.Accent.copy(alpha = 0.45f) else Color.White.copy(alpha = 0.09f), shape)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (icon != null) Icon(icon, null, Modifier.size(16.dp), tint = fg)
        Text(text, color = fg, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

/** Стеклянная иконка-кнопка Big Picture (поиск, шестерёнка, папка). */
@Composable
fun BpIconButton(icon: ImageVector, description: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Box(
        modifier
            .size(44.dp)
            .clip(shape)
            .background(glassFillBrush())
            .background(Color.White.copy(alpha = if (enabled) 0.035f else 0.015f))
            .border(1.dp, Color.White.copy(alpha = if (enabled) 0.11f else 0.05f), shape)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, description, Modifier.size(19.dp), tint = if (enabled) BpColors.Text else BpColors.Dim)
    }
}

/** Круглая стеклянная иконка верхней панели. */
@Composable
fun BpFlatIcon(icon: ImageVector, description: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    Box(
        modifier.size(38.dp).clip(shape)
            .background(Color.White.copy(alpha = 0.04f))
            .border(1.dp, Color.White.copy(alpha = 0.07f), shape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, description, Modifier.size(19.dp), tint = BpColors.Text)
    }
}

/** Большая кнопка действия (Играть/Установить): светящийся акцент. */
@Composable
fun BpBigButton(text: String, icon: ImageVector, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    Row(
        modifier
            .heightIn(min = 48.dp)
            .shadow(if (enabled) 14.dp else 0.dp, shape, ambientColor = BpColors.Accent.copy(alpha = 0.45f), spotColor = BpColors.Accent.copy(alpha = 0.45f))
            .clip(shape)
            .background(if (enabled) BpColors.Accent else Color.White.copy(alpha = 0.06f))
            .border(1.dp, if (enabled) Color.White.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.08f), shape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(icon, null, Modifier.size(20.dp), tint = if (enabled) Color.White else BpColors.Dim)
        Text(text, color = if (enabled) Color.White else BpColors.Dim, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Стеклянная кнопка нижнего ряда (магазин, настройки, удаление). */
@Composable
fun BpButton(text: String, modifier: Modifier = Modifier, icon: ImageVector? = null, destructive: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    val fg = when {
        !enabled -> BpColors.Dim.copy(alpha = 0.5f)
        destructive -> BpColors.Red
        else -> BpColors.Text
    }
    Row(
        modifier
            .heightIn(min = 42.dp)
            .clip(shape)
            .background(glassFillBrush())
            .background(if (destructive) BpColors.Red.copy(alpha = 0.10f) else Color.White.copy(alpha = if (enabled) 0.045f else 0.015f))
            .border(1.dp, if (destructive) BpColors.Red.copy(alpha = 0.32f) else Color.White.copy(alpha = 0.10f), shape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (icon != null) Icon(icon, null, Modifier.size(18.dp), tint = fg)
        Text(text, color = fg, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Карточка Big Picture: стеклянная панель CronyX. */
@Composable
fun BpCard(modifier: Modifier = Modifier, color: Color = Color.Transparent, columnContent: @Composable ColumnScope.() -> Unit) {
    BpGlassPanel(modifier = modifier, tint = color, content = columnContent)
}

/** Синий бейдж «Новое у вас» (верхний левый угол плитки). */
@Composable
fun BpBadge(text: String, modifier: Modifier = Modifier, icon: ImageVector? = null) {
    Row(
        modifier
            .clip(RoundedCornerShape(50))
            .background(BpColors.Badge)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (icon != null) Icon(icon, null, Modifier.size(12.dp), tint = Color.White)
        Text(text.uppercase(), color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

/** Клавиша-подсказка (F1, Enter, Esc) — белая плашка с тёмным текстом. */
@Composable
fun BpKeycap(text: String, modifier: Modifier = Modifier) {
    Box(
        modifier
            .clip(RoundedCornerShape(8.dp))
            .background(glassFillBrush())
            .border(glassBorder(), RoundedCornerShape(8.dp))
            .padding(horizontal = 8.dp, vertical = 4.dp),
    ) {
        Text(text, color = BpColors.PillSelectedText, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

/** Нижняя полоса подсказок: слева F1 МЕНЮ, справа Enter ВЫБРАТЬ / Esc НАЗАД. */
@Composable
fun BpBottomHints(
    modifier: Modifier = Modifier,
    left: List<Pair<String, String>> = emptyList(),
    right: List<Pair<String, String>> = listOf("Enter" to "ВЫБРАТЬ", "Esc" to "НАЗАД"),
) {
    Row(
        modifier
            .fillMaxWidth()
            .background(BpColors.BgDeep.copy(alpha = 0.92f))
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        left.forEach { (key, label) ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BpKeycap(key)
                Text(label, color = BpColors.Text, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            }
            Spacer(Modifier.width(16.dp))
        }
        Spacer(Modifier.weight(1f))
        right.forEachIndexed { index, (key, label) ->
            if (index > 0) Spacer(Modifier.width(14.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                BpKeycap(key)
                Text(label, color = BpColors.Text, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            }
        }
    }
}

/**
 * Нижнее меню CronyX: стеклянная капсула как верхняя панель, выбранный
 * пункт — подсвеченная пилюля. Влезает на телефон в портрете (5 пунктов).
 */
@Composable
fun BpBottomNav(
    items: List<Pair<String, ImageVector>>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    hazeState: HazeState? = null,
) {
    val shape = RoundedCornerShape(26.dp)
    val itemShape = RoundedCornerShape(20.dp)
    Box(
        modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 10.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        val blur = if (hazeState != null) {
            Modifier.hazeEffect(
                hazeState,
                HazeStyle(
                    backgroundColor = Color(0x990B0B0D),
                    tints = listOf(HazeTint(Color.White.copy(alpha = 0.05f))),
                    blurRadius = 24.dp,
                    noiseFactor = 0f,
                ),
            )
        } else Modifier
        Row(
            Modifier.widthIn(max = 560.dp).fillMaxWidth()
                .shadow(18.dp, shape, clip = false, ambientColor = Color.Black.copy(alpha = 0.35f), spotColor = Color.Black.copy(alpha = 0.35f))
                .clip(shape)
                .then(blur)
                .background(if (hazeState != null) SolidColor(Color.Transparent) else glassFillBrush())
                .background(Color.Black.copy(alpha = if (hazeState != null) 0.05f else 0.16f))
                .border(1.dp, Color.White.copy(alpha = 0.09f), shape)
                .padding(5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            items.forEachIndexed { index, (label, icon) ->
                val active = selected == index
                Column(
                    Modifier.weight(1f).clip(itemShape)
                        .background(if (active) BpColors.Accent.copy(alpha = 0.20f) else Color.Transparent)
                        .then(if (active) Modifier.border(1.dp, BpColors.Accent.copy(alpha = 0.38f), itemShape) else Modifier)
                        .clickable { onSelect(index) }
                        .padding(horizontal = 2.dp, vertical = 7.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Icon(icon, label, Modifier.size(20.dp), tint = if (active) BpColors.AccentSoft else BpColors.Dim)
                    Text(
                        label.uppercase(), color = if (active) BpColors.Text else BpColors.Dim,
                        fontSize = 9.sp, fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
                        style = TextStyle(letterSpacing = 0.2.sp),
                    )
                }
            }
        }
    }
}

/** Сегменты-табы по центру. Без F6/F7: это наш собственный Big Picture. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun BpTabStrip(labels: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    androidx.compose.foundation.layout.FlowRow(
        modifier.fillMaxWidth().padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        labels.forEachIndexed { index, label ->
            BpPill(text = label, selected = selected == index, onClick = { onSelect(index) })
        }
    }
}

/** Часы в верхней панели: обновляются раз в 30 секунд. */
@Composable
fun rememberClockText(): String {
    var text by remember { mutableStateOf(clockNow()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000)
            text = clockNow()
        }
    }
    return text
}

private fun clockNow(): String = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())

/**
 * Верхняя панель Winlator: свой вордмарк, поиск, язык, часы, аватар.
 * onBack != null — стрелка слева (страница игры/аккаунта).
 */
@Composable
fun BpTopBar(
    clock: String,
    avatarHash: String,
    onSearch: () -> Unit,
    onLanguage: () -> Unit,
    onAvatar: () -> Unit,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    onLibrary: (() -> Unit)? = null,
    language: String? = null,
    brand: String = "CronyX",
) {
    val shape = RoundedCornerShape(22.dp)
    Row(
        modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)
            .clip(shape)
            .background(glassFillBrush())
            .background(Color.Black.copy(alpha = 0.12f))
            .border(1.dp, Color.White.copy(alpha = 0.09f), shape)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            BpFlatIcon(Icons.AutoMirrored.Outlined.ArrowBack, "Back", onClick = onBack)
            Spacer(Modifier.width(2.dp))
        }
        Box(Modifier.width(3.dp).height(18.dp).clip(RoundedCornerShape(2.dp)).background(BpColors.Accent))
        Spacer(Modifier.width(8.dp))
        Text(brand, color = BpColors.Text, fontSize = 14.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp, maxLines = 1)
        Spacer(Modifier.weight(1f))
        if (onLibrary != null) {
            BpFlatIcon(Icons.Outlined.GridView, "Library", onClick = onLibrary)
            Spacer(Modifier.width(4.dp))
        }
        BpFlatIcon(Icons.Outlined.Search, "Search", onClick = onSearch)
        Spacer(Modifier.width(4.dp))
        BpFlatIcon(Icons.Outlined.Public, language ?: "Language", onClick = onLanguage)
        if (LocalConfiguration.current.screenWidthDp >= 480) {
            Spacer(Modifier.width(8.dp))
            Text(clock, color = BpColors.Text, fontSize = 13.sp, maxLines = 1)
        }
        Spacer(Modifier.width(10.dp))
        BpAvatar(hash = avatarHash, onClick = onAvatar, size = 32)
    }
}

/** Плавающие кнопки вместо верхней панели: время, поиск, язык и профиль справа. */
@Composable
fun BpTopControls(
    clock: String,
    avatarHash: String,
    onSearch: () -> Unit,
    onAvatar: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
    ) {
        Text(clock, color = BpColors.Text, fontSize = 13.sp, maxLines = 1, modifier = Modifier.padding(end = 4.dp))
        BpFlatIcon(Icons.Outlined.Search, "Search", onClick = onSearch)
        BpAvatar(hash = avatarHash, onClick = onAvatar, size = 38)
    }
}

/** Аватар с синей стеклянной рамкой в верхней панели CronyX. */
@Composable
fun BpAvatar(hash: String, onClick: () -> Unit, size: Int = 36) {
    val shape = RoundedCornerShape(14.dp)
    Box(
        Modifier
            .size(size.dp)
            .clip(shape)
            .background(glassFillBrush())
            .background(Color.White.copy(alpha = 0.05f))
            .border(1.dp, BpColors.Accent.copy(alpha = 0.55f), shape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (hash.matches(Regex("[a-fA-F0-9]{40}")) && hash.any { it != '0' }) {
            SteamArt("https://avatars.akamai.steamstatic.com/${hash}_medium.jpg", Modifier.fillMaxSize())
        } else {
            Icon(Icons.Outlined.Person, null, Modifier.size((size * 0.55f).dp), tint = BpColors.Dim)
        }
    }
}

/** Поле поиска в стиле Big Picture: тёмная плашка, иконка, прозрачный BasicTextField. */
@Composable
fun BpSearchField(value: String, onValueChange: (String) -> Unit, placeholder: String, modifier: Modifier = Modifier) {
    BasicTextField(
        value = value,
        onValueChange = { onValueChange(it.take(80)) },
        singleLine = true,
        textStyle = TextStyle(color = BpColors.Text, fontSize = 14.sp),
        cursorBrush = SolidColor(BpColors.Blue),
        modifier = modifier,
        decorationBox = { inner ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(glassFillBrush())
                    .background(Color.White.copy(alpha = 0.045f))
                    .border(1.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(18.dp))
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(Icons.Outlined.Search, null, Modifier.size(18.dp), tint = BpColors.Dim)
                Box(Modifier.weight(1f)) {
                    if (value.isEmpty()) Text(placeholder, color = BpColors.Dim, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    inner()
                }
                if (value.isNotEmpty()) {
                    Icon(
                        Icons.Outlined.Close, "Clear", Modifier.size(18.dp).clickable { onValueChange("") }, tint = BpColors.Dim,
                    )
                }
            }
        },
    )
}

/** Заголовок раздела (Активность, Медиафайлы, Заметки). */
@Composable
fun BpSectionTitle(text: String, modifier: Modifier = Modifier, size: Int = 22) {
    Text(text, modifier, color = BpColors.Text, fontSize = size.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
}

/** Тонкая линия-разделитель на тёмном фоне. */
@Composable
fun BpDivider(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(1.dp).background(Color.White.copy(alpha = 0.06f)))
}

/** Меню профиля/аккаунта, общее для всех экранов Steam. */
@Composable
fun BpAvatarMenu(expanded: Boolean, onDismiss: () -> Unit, onAccount: () -> Unit, onLibrary: () -> Unit, onDownloads: () -> Unit, onSettings: () -> Unit, onSignOut: () -> Unit) {
    DropdownMenu(expanded, onDismiss, containerColor = glassSheetFill()) {
        listOf(
            uiStr(R.string.steam_ui_library) to onLibrary,
            uiStr(R.string.steam_ui_downloads) to onDownloads,
            uiStr(R.string.steam_bp_account) to onAccount,
            uiStr(R.string.settings) to onSettings,
        ).forEach { (label, action) ->
            DropdownMenuItem(text = { Text(label, color = BpColors.Text) }, onClick = { onDismiss(); action() })
        }
        DropdownMenuItem(text = { Text(uiStr(R.string.steam_ui_sign_out), color = BpColors.Red) }, onClick = { onDismiss(); onSignOut() })
    }
}

/** Меню языка витрины/новостей. */
@Composable
fun BpLanguageMenu(expanded: Boolean, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    DropdownMenu(expanded, onDismiss, containerColor = glassSheetFill()) {
        DropdownMenuItem(text = { Text("Русский", color = BpColors.Text) }, onClick = { onDismiss(); onPick("russian") })
        DropdownMenuItem(text = { Text("English", color = BpColors.Text) }, onClick = { onDismiss(); onPick("english") })
    }
}
