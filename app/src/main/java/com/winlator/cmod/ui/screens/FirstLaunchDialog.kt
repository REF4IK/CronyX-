package com.winlator.cmod.ui.screens

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.winlator.cmod.core.LsfgNative
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.winlator.cmod.ui.components.GlassSolidPill
import com.winlator.cmod.ui.components.glassCardFill
import com.winlator.cmod.ui.components.glassSheetFill
import com.winlator.cmod.ui.components.glassTitleColor
import com.winlator.cmod.ui.components.GlassTokens
import com.winlator.cmod.ui.components.glassCardBorder
import com.winlator.cmod.ui.theme.ThemePrefs
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.res.stringResource
import com.winlator.cmod.core.MmkvPreferences
import com.winlator.cmod.R
import com.winlator.cmod.ui.theme.getColorSchemeFor

@Composable
fun FirstLaunchDialog(
    isDarkMode: Boolean,
    onThemeSelected: (Boolean) -> Unit,
    onFinish: (Boolean) -> Unit,
) {
    // Берём настройки темы один раз — диалог только для первого запуска
    var importing by remember { mutableStateOf(false) }
    val prefs = remember { MmkvPreferences() }
    val currentThemeId = prefs.getString(ThemePrefs.THEME_ID, ThemePrefs.DEFAULT_THEME_ID) ?: ThemePrefs.DEFAULT_THEME_ID
    val currentCustomColor = prefs.getInt("custom_theme_color", 0xFF1A6C59.toInt())

    val lightScheme = remember(currentThemeId, currentCustomColor) {
        getColorSchemeFor(currentThemeId, false, currentCustomColor)
    }
    val darkScheme = remember(currentThemeId, currentCustomColor) {
        getColorSchemeFor(currentThemeId, true, currentCustomColor)
    }
    Dialog(
        onDismissRequest = {},
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = false,
            dismissOnClickOutside = false,
        ),
    ) {
        Card(
            modifier = Modifier
                .widthIn(max = 540.dp)
                .fillMaxWidth()
                .padding(12.dp),
            shape = RoundedCornerShape(24.dp),
            elevation = CardDefaults.cardElevation(defaultElevation = 8.dp),
            // Диалог перекрывает экран: почти непрозрачное стекло,
            // иначе сквозь панель просвечивает текст и кнопки под ним
            colors = CardDefaults.cardColors(containerColor = glassSheetFill(), contentColor = glassTitleColor()),
            border = glassCardBorder(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // Заголовок
                Text(
                    text = stringResource(R.string.welcome_title),
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                )

                Spacer(modifier = Modifier.height(8.dp))

                Text(stringResource(R.string.setup_intro), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                Spacer(Modifier.height(16.dp))
                SetupActions(importing) { importing = it }
                Spacer(Modifier.height(16.dp))

                // Выбор темы: Светлая / Тёмная
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 120.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    // Карточка светлой темы
                    ThemeOptionCard(
                        title = stringResource(R.string.theme_light),
                        emoji = "\u2600\uFE0F", // ☀️
                        description = stringResource(R.string.theme_light_desc),
                        isSelected = !isDarkMode,
                        colors = ThemeOptionColors(
                            background = lightScheme.background,
                            cardBackground = lightScheme.surface,
                            primary = lightScheme.primary,
                            text = lightScheme.onSurface,
                            textSecondary = lightScheme.onSurfaceVariant,
                            border = lightScheme.primary,
                        ),
                        onClick = { onThemeSelected(false) },
                        modifier = Modifier.weight(1f),
                    )

                    // Карточка тёмной темы
                    ThemeOptionCard(
                        title = stringResource(R.string.theme_dark),
                        emoji = "\uD83C\uDF19", // 🌙
                        description = stringResource(R.string.theme_dark_desc),
                        isSelected = isDarkMode,
                        colors = ThemeOptionColors(
                            background = darkScheme.background,
                            cardBackground = darkScheme.surface,
                            primary = darkScheme.primary,
                            text = darkScheme.onSurface,
                            textSecondary = darkScheme.onSurfaceVariant,
                            border = darkScheme.primary,
                        ),
                        onClick = { onThemeSelected(true) },
                        modifier = Modifier.weight(1f),
                    )
                }

            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { onFinish(false) }, enabled = !importing, modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.skip))
                }
                GlassSolidPill(onClick = { onFinish(true) }, enabled = !importing, modifier = Modifier.weight(1.2f)) {
                    Text(stringResource(R.string.setup_continue))
                }
            }
        }
    }
}

private val storagePermissions = arrayOf(
    Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE
)

private fun hasFileAccess(context: Context): Boolean =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Environment.isExternalStorageManager()
    else storagePermissions.all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }

@Composable
private fun SetupActions(importing: Boolean, onBusy: (Boolean) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val notifications = remember(context) { NotificationManagerCompat.from(context) }
    var filesReady by remember { mutableStateOf(hasFileAccess(context)) }
    var notificationsReady by remember { mutableStateOf(notifications.areNotificationsEnabled()) }
    var dllReady by remember { mutableStateOf(LsfgNative.globalDllPath(context) != null) }
    var storageRequested by rememberSaveable { mutableStateOf(false) }
    val settings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        filesReady = hasFileAccess(context)
        notificationsReady = notifications.areNotificationsEnabled()
    }
    val storage = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        filesReady = hasFileAccess(context)
    }
    val document = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            onBusy(true)
            scope.launch {
                try {
                    dllReady = withContext(Dispatchers.IO) {
                        LsfgNative.importGlobalLosslessDll(context, uri, true)
                    }
                    if (dllReady) {
                        val app = context.applicationContext
                        Thread({ LsfgNative.ensureCache(app, false) }, "lsfg-native-cache").start()
                    } else {
                        Toast.makeText(context, R.string.lsfg_lossless_dll_import_failed, Toast.LENGTH_LONG).show()
                    }
                } finally {
                    onBusy(false)
                }
            }
        }
    }
    val packageUri = Uri.fromParts("package", context.packageName, null)
    fun openSettings(intent: Intent, fallback: Intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri)) {
        if (runCatching { settings.launch(intent) }.isFailure && runCatching { settings.launch(fallback) }.isFailure) {
            Toast.makeText(context, R.string.setup_settings_error, Toast.LENGTH_SHORT).show()
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SetupRow(Icons.Default.Folder, R.string.setup_files, R.string.setup_files_hint,
            R.string.setup_allow, filesReady) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                openSettings(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, packageUri),
                    Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            } else if (!storageRequested) {
                storageRequested = true
                storage.launch(storagePermissions)
            } else {
                openSettings(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri))
            }
        }
        SetupRow(Icons.Default.Notifications, R.string.setup_notifications, R.string.setup_notifications_hint,
            R.string.setup_allow, notificationsReady) {
            // For targetSdk 28 Android controls when the runtime notification prompt appears.
            openSettings(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
        }
        SetupRow(Icons.Default.Bolt, R.string.lsfg_lossless_dll, R.string.setup_dll_hint,
            R.string.setup_choose, dllReady, importing) {
            try {
                document.launch(arrayOf("*/*"))
            } catch (_: android.content.ActivityNotFoundException) {
                Toast.makeText(context, R.string.lsfg_lossless_dll_import_failed, Toast.LENGTH_LONG).show()
            }
        }
    }
}

@Composable
private fun SetupRow(
    icon: ImageVector, title: Int, hint: Int, action: Int,
    ready: Boolean, busy: Boolean = false, onClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(GlassTokens.CardRadius))
            .background(glassCardFill()).clickable(enabled = !ready && !busy, onClick = onClick)
            .animateContentSize().padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        Column(Modifier.weight(1f)) {
            Text(stringResource(title), style = MaterialTheme.typography.titleSmall)
            Text(stringResource(hint), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        when {
            busy -> CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
            ready -> Icon(Icons.Default.CheckCircle, stringResource(R.string.setup_done), tint = Color(0xFF28B76B))
            else -> Text(stringResource(action), style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary)
        }
    }
}

private data class ThemeOptionColors(
    val background: Color,
    val cardBackground: Color,
    val primary: Color,
    val text: Color,
    val textSecondary: Color,
    val border: Color,
)

/**
 * Карточка выбора темы с предпросмотром цветов.
 */
@Composable
private fun ThemeOptionCard(
    title: String,
    emoji: String,
    description: String,
    isSelected: Boolean,
    colors: ThemeOptionColors,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier
            .clickable(onClick = onClick)
            .border(
                width = if (isSelected) 2.dp else 1.dp,
                color = if (isSelected) colors.border else MaterialTheme.colorScheme.outlineVariant,
                shape = RoundedCornerShape(16.dp),
            ),
        shape = RoundedCornerShape(GlassTokens.CardRadius),
        elevation = CardDefaults.cardElevation(
            defaultElevation = if (isSelected) 4.dp else 1.dp,
        ),
        colors = CardDefaults.cardColors(
            containerColor = colors.cardBackground,
        ),
        border = glassCardBorder(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.background, RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp))
                .padding(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // Emoji-превью
            Text(
                text = emoji,
                fontSize = 32.sp,
            )

            Spacer(modifier = Modifier.height(4.dp))

            // Название темы
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = colors.text,
            )

            Spacer(modifier = Modifier.height(8.dp))

            // Мини-предпросмотр: блоки цветов
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Primary color
                Box(
                    modifier = Modifier
                        .size(20.dp)
                        .clip(CircleShape)
                        .background(colors.primary),
                )
                // Surface card
                Box(
                    modifier = Modifier
                        .size(20.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(colors.cardBackground)
                        .border(1.dp, colors.textSecondary.copy(alpha = 0.3f), RoundedCornerShape(4.dp)),
                )
                // Text color sample
                Box(
                    modifier = Modifier
                        .size(20.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(colors.text),
                )
            }
        }

        // Описание
        Text(
            text = description,
            style = MaterialTheme.typography.bodySmall,
            color = colors.textSecondary,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.cardBackground)
                .padding(horizontal = 8.dp, vertical = 10.dp),
        )
    }
}
