package com.winlator.cmod.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import com.winlator.cmod.ui.components.GlassRoundIconButton
import com.winlator.cmod.ui.components.GlassSurface
import androidx.compose.foundation.shape.CircleShape
import com.winlator.cmod.ui.components.GlassTokens
import com.winlator.cmod.ui.components.glassAccent
import com.winlator.cmod.ui.components.glassCardFill
import com.winlator.cmod.ui.components.glassSheetFill
import com.winlator.cmod.ui.components.glassDescColor
import com.winlator.cmod.ui.components.glassDividerColor
import com.winlator.cmod.ui.components.glassTitleColor
import android.app.Activity
import android.content.Intent
import android.os.Environment
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import kotlin.math.roundToInt
import com.winlator.cmod.FileManagerActivity
import com.winlator.cmod.R
import com.winlator.cmod.XServerDisplayActivity
import com.winlator.cmod.XrActivity
import com.winlator.cmod.container.Container
import com.winlator.cmod.container.ContainerManager
import com.winlator.cmod.core.AppUtils
import com.winlator.cmod.core.DefaultVersion
import com.winlator.cmod.core.LaunchDebugConfig
import com.winlator.cmod.core.StringUtils
import com.winlator.cmod.core.WineInfo
import com.winlator.cmod.contentdialog.DXVKConfigDialog
import com.winlator.cmod.contentdialog.GraphicsDriverConfigDialog
import com.winlator.cmod.contents.AdrenotoolsManager
import com.winlator.cmod.contents.ContentsManager
import com.winlator.cmod.ui.components.GlassSolidPill
import com.winlator.cmod.xenvironment.ImageFs
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.winlator.cmod.ui.calculateDirectorySize
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ContainersScreen(
    containerManager: ContainerManager?,
    refreshKey: Int = 0,
    onCreateContainer: () -> Unit = {},
    onEditContainer: (Int) -> Unit = {},
    onOpenFileBrowser: (Int) -> Unit = {},
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var manager by remember(ctx) { mutableStateOf(containerManager) }
    LaunchedEffect(containerManager) {
        if (containerManager != null) {
            manager = containerManager
        } else if (manager == null) {
            manager = withContext(Dispatchers.IO) { ContainerManager(ctx) }
        }
    }
    // Профили Wine для чипа Wine и установленные adrenotools-драйверы (Turnip).
    val contentsManager = remember(ctx) { ContentsManager(ctx) }
    val adrenotoolsManager = remember(ctx) { AdrenotoolsManager(ctx) }
    var containers by remember { mutableStateOf(manager?.containers?.toList() ?: emptyList()) }
    var showPreloader by remember { mutableStateOf(false) }
    var preloaderText by remember { mutableStateOf("") }
    var confirmAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    var confirmTitle by remember { mutableStateOf("") }
    var showStorageInfoContainer by remember { mutableStateOf<Container?>(null) }
    var reportContainerId by remember { mutableStateOf<Int?>(null) }

    fun reload() {
        val m = manager ?: return
        scope.launch {
            withContext(Dispatchers.IO) { m.reload() }
            containers = m.containers?.toList() ?: emptyList()
        }
    }

    LaunchedEffect(refreshKey, manager) { if (manager != null) reload() }

    Scaffold(
        containerColor = Color.Transparent,
        // Внешний Scaffold (WinlatorApp) уже даёт отступы от системных баров —
        // здесь убираем, чтобы не было двойного отступа снизу и «подскока» списка
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {},
        floatingActionButton = {
            FloatingActionButton(
                onClick = { if (ImageFs.find(ctx).isValid()) onCreateContainer() },
                // FAB без shape берёт shapes.large (26dp) — был квадратом
                shape = CircleShape,
                containerColor = MaterialTheme.colorScheme.primary,
                // Поднять над плавающей нижней панелью.
                modifier = Modifier.padding(bottom = 82.dp),
            ) { Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.add), tint = MaterialTheme.colorScheme.onPrimary) }
        },
    ) { padding ->
        if (containers.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.containers), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyVerticalGrid(
                // Широкая карточка на всю ширину — по одной в ряд.
                columns = GridCells.Fixed(1),
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 176.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(containers, key = { it.id }) { container ->
                    ContainerCard(
                        container = container,
                        contentsManager = contentsManager,
                        adrenotoolsManager = adrenotoolsManager,
                        onRun = { runContainer(ctx, container) },
                        onDebugRun = { runContainer(ctx, container, debugMode = true) },
                        onLaunchReport = { reportContainerId = container.id },
                        onEdit = { onEditContainer(container.id) },
                        onDuplicate = {
                            confirmTitle = ctx.getString(R.string.do_you_want_to_duplicate_this_container)
                            confirmAction = {
                                val m = manager
                                if (m != null) {
                                    showPreloader = true; preloaderText = ctx.getString(R.string.duplicating_container)
                                    m.duplicateContainerAsync(container) {
                                        (ctx as? Activity)?.runOnUiThread { showPreloader = false; reload() }
                                    }
                                }
                            }
                        },
                        onRemove = {
                            confirmTitle = ctx.getString(R.string.do_you_want_to_remove_this_container)
                            confirmAction = {
                                val m = manager
                                if (m != null) {
                                    showPreloader = true; preloaderText = ctx.getString(R.string.removing_container)
                                    scope.launch {
                                        val shortcuts = withContext(Dispatchers.IO) { m.loadShortcuts() }
                                        for (shortcut in shortcuts) {
                                            if (shortcut.container == container) {
                                                com.winlator.cmod.ShortcutsFragment.disableShortcutOnScreen(ctx, shortcut)
                                            }
                                        }
                                        m.removeContainerAsync(container) {
                                            (ctx as? Activity)?.runOnUiThread { showPreloader = false; reload() }
                                        }
                                    }
                                }
                            }
                        },
                        onStorageInfo = { showStorageInfoContainer = container },
                        onFileManager = {
                            if (container.rootDir == null || !container.rootDir.isDirectory) {
                                AppUtils.showToast(ctx, R.string.container_file_manager_unavailable)
                            } else {
                                onOpenFileBrowser(container.id)
                            }
                        },
                        onReconfigure = {
                            confirmTitle = ctx.getString(R.string.do_you_want_to_reconfigure_wine)
                            confirmAction = { File(container.rootDir, ".wine/.update-timestamp").delete() }
                        },
                        onExport = {
                            val m = manager
                            if (m != null) {
                                showPreloader = true; preloaderText = ctx.getString(R.string.exporting_container)
                                m.exportContainer(container) {
                                    (ctx as? Activity)?.runOnUiThread {
                                        showPreloader = false
                                        val backupDir = File(
                                            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                                            "Winlator/Backups/Containers"
                                        )
                                        AppUtils.showToast(ctx, "Container exported successfully to ${backupDir.path}")
                                    }
                                }
                            }
                        }
                    )
                }
            }
        }
    }

    if (confirmAction != null) {
        AlertDialog(
            onDismissRequest = { confirmAction = null },
            title = { Text(confirmTitle) },
            confirmButton = { TextButton(onClick = { val a = confirmAction; confirmAction = null; a?.invoke() }) { Text(stringResource(R.string.ok)) } },
            dismissButton = { TextButton(onClick = { confirmAction = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }

    if (showPreloader) {
        AlertDialog(
            onDismissRequest = {}, confirmButton = {},
            title = { Text(preloaderText) },
            text = { Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { CircularProgressIndicator() } },
        )
    }

    if (showStorageInfoContainer != null) {
        StorageInfoDialogCompose(
            context = ctx,
            container = showStorageInfoContainer!!,
            onDismiss = { showStorageInfoContainer = null }
        )
    }
    reportContainerId?.let { id ->
        LaunchReportDialog(onDismiss = { reportContainerId = null }, containerId = id)
    }
}

private fun runContainer(ctx: android.content.Context, container: Container, debugMode: Boolean = false) {
    if (!XrActivity.isEnabled(ctx)) {
        val intent = Intent(ctx, XServerDisplayActivity::class.java)
        intent.putExtra("container_id", container.id)
        intent.putExtra(LaunchDebugConfig.EXTRA_DEBUG_MODE, debugMode)
        ctx.startActivity(intent)
    } else {
        XrActivity.openIntent(ctx as Activity, container.id, null, debugMode)
    }
}

/** Данные чипов карточки контейнера (считаются в фоне). */
private data class ContainerCardInfo(
    val signature: String = "",
    val wineText: String = "…",
    val dxvkText: String = "…",
    val turnipText: String = "…",
    val emulatorLabel: String = "Box64",
    val emulatorText: String = "…",
)

// Кеши переживают уход с экрана (WinlatorApp выкидывает ContainersScreen из
// композиции): чипы — по версионной сигнатуре, размер — по id контейнера.
// Без них при каждом возврате карточка мигала «…».
// Размер сознательно ОТДЕЛЁН от чипов: обход папок долгий (большие контейнеры),
// раньше он задерживал чипы, а отмена эффекта при уходе с экрана оставляла
// карточку с «…» навсегда.
private val containerCardInfoCache = java.util.concurrent.ConcurrentHashMap<Int, ContainerCardInfo>()
private val containerCardSizeCache = java.util.concurrent.ConcurrentHashMap<Int, String>()

// Сигнатура версий: чипы пересчитываются только если она изменилась.
// Размер в неё не входит — файлы контейнера могли измениться без правки версий.
private fun containerChipSignature(c: Container): String = listOf(
    c.name, c.wineVersion ?: "", c.dxWrapper ?: "", c.dxWrapperConfig ?: "",
    c.graphicsDriverConfig ?: "", c.emulator ?: "", c.box64Version ?: "",
    c.getFEXCoreVersion() ?: "", c.getCross86Version() ?: "",
).joinToString("|")

/** Чипы (Wine/DXVK/Turnip/Box64-FEX) — вызывать из Dispatchers.IO. */
private fun computeContainerChips(
    ctx: android.content.Context,
    contentsManager: ContentsManager,
    adrenotoolsManager: AdrenotoolsManager,
    container: Container,
    signature: String,
): ContainerCardInfo {
    val wineInfo = WineInfo.fromIdentifier(ctx, contentsManager, container.wineVersion ?: "")
    val dxw = (container.dxWrapper ?: "").lowercase()
    val dxConfig = DXVKConfigDialog.parseConfig(
        container.dxWrapperConfig ?: Container.DEFAULT_DXWRAPPERCONFIG
    )
    val dxvkText = when {
        dxw.contains("vkd3d") -> dxConfig.get("vkd3dVersion").ifBlank { "VKD3D" }
        dxw.contains("dxvk") -> dxConfig.get("version").ifBlank { "DXVK" }
        else -> container.dxWrapper ?: "-"
    }
    // Графический драйвер: "System" (встроенный) или id adrenotools-драйвера,
    // точная версия лежит в его meta.json. meta.json может отсутствовать
    // (драйвер удалён) — FileUtils.read вернёт null и getDriverVersion кинет
    // NPE (ловит только JSONException), поэтому оборачиваем.
    val driverId = GraphicsDriverConfigDialog.getVersion(container.graphicsDriverConfig ?: "")
    val turnipText = if (driverId.isNullOrEmpty() || driverId == DefaultVersion.WRAPPER) {
        DefaultVersion.WRAPPER
    } else {
        try {
            adrenotoolsManager.getDriverVersion(driverId).ifBlank { driverId }
        } catch (e: Exception) {
            driverId
        }
    }
    // Дефолт этого форка — FEXCore: вместо Box64 показываем FEX.
    val isFex = (container.emulator ?: "").lowercase().contains("fex")
    val isCross = (container.emulator ?: "").lowercase().contains("cross")
    return ContainerCardInfo(
        signature = signature,
        wineText = "${wineInfo.fullVersion()} ${wineInfo.arch ?: ""}".trim(),
        dxvkText = dxvkText,
        turnipText = turnipText,
        emulatorLabel = if (isCross) "Cross86" else if (isFex) "FEX" else "Box64",
        emulatorText = if (isCross) {
            container.getCross86Version()?.ifBlank { DefaultVersion.CROSS86 } ?: DefaultVersion.CROSS86
        } else if (isFex) {
            container.getFEXCoreVersion()?.ifBlank { DefaultVersion.FEXCORE } ?: DefaultVersion.FEXCORE
        } else {
            container.box64Version?.ifBlank { "-" } ?: "-"
        },
    )
}

@Composable
fun ContainerCard(
    container: Container,
    contentsManager: ContentsManager,
    adrenotoolsManager: AdrenotoolsManager,
    onRun: () -> Unit,
    onDebugRun: () -> Unit,
    onLaunchReport: () -> Unit,
    onEdit: () -> Unit,
    onDuplicate: () -> Unit,
    onRemove: () -> Unit,
    onStorageInfo: () -> Unit,
    onFileManager: () -> Unit,
    onReconfigure: () -> Unit,
    onExport: () -> Unit,
) {
    val ctx = LocalContext.current
    var menuOpen by remember { mutableStateOf(false) }
    var characteristicsExpanded by rememberSaveable(container.id) { mutableStateOf(false) }
    val characteristicsRotation by animateFloatAsState(
        targetValue = if (characteristicsExpanded) 180f else 0f,
        animationSpec = tween(180),
        label = "containerCharacteristicsChevron",
    )
    val characteristicsState = stringResource(
        if (characteristicsExpanded) R.string.container_characteristics_expanded
        else R.string.container_characteristics_collapsed,
    )
    // Инициализация из кеша: при возврате на экран данные показываются сразу.
    var chips by remember(container.id) {
        mutableStateOf(containerCardInfoCache[container.id] ?: ContainerCardInfo())
    }
    var sizeText by remember(container.id) {
        mutableStateOf(containerCardSizeCache[container.id] ?: "")
    }

    // КЛЮЧЕВОЕ: ключи эффектов — id (+сигнатура версий), НЕ объект Container.
    // reload() на входе пересоздаёт Container-объекты → эффект с ключом-объектом
    // отменялся посреди вычисления, catch ловил CancellationException и писал в
    // общий кеш ПЛЕЙСХОЛДЕР с сигнатурой → карточка навсегда показывала «…»
    // (у кого успел досчитать — показывало, отсюда «работает только у одного»).
    val signature = containerChipSignature(container)

    // Чипы: дешёвые, пересчитываются только при изменении версионной сигнатуры
    // (правки в редакторе). В кеш пишется только УСПЕШНЫЙ результат.
    LaunchedEffect(container.id, signature) {
        val cached = containerCardInfoCache[container.id]
        if (cached != null && cached.signature == signature) {
            chips = cached
        } else {
            try {
                val computed = withContext(Dispatchers.IO) {
                    computeContainerChips(ctx, contentsManager, adrenotoolsManager, container, signature)
                }
                containerCardInfoCache[container.id] = computed
                chips = computed
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e // отмена — не ошибка данных; кеш не трогаем
            } catch (e: Exception) {
                android.util.Log.e("ContainerCard", "chips failed for container ${container.id}", e)
                chips = cached ?: ContainerCardInfo() // «…» на экране, кеш чистый
            }
        }
    }

    // Размер: долгий обход папок — отдельным эффектом, чтобы не задерживал чипы.
    LaunchedEffect(container.id) {
        try {
            val text = withContext(Dispatchers.IO) {
                container.rootDir?.let { StringUtils.formatBytes(calculateDirectorySize(it)) } ?: ""
            }
            containerCardSizeCache[container.id] = text
            sizeText = text
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.e("ContainerCard", "size failed for container ${container.id}", e)
        }
    }

    GlassSurface(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
        ) {
            // Версия Wine остаётся видна, остальные параметры раскрываются ниже.
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .background(glassAccent().copy(alpha = 0.18f), RoundedCornerShape(GlassTokens.InnerRadius)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = painterResource(R.drawable.icon_container),
                        contentDescription = null,
                        modifier = Modifier.size(30.dp),
                        tint = glassAccent(),
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = container.name,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Bold,
                        color = glassTitleColor(),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = stringResource(R.string.container_wine_summary, chips.wineText),
                        fontSize = 13.sp,
                        color = glassDescColor(),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                // Анкор для меню — кнопка ⋮; меню выпадает справа, прижато к правому краю экрана
                Box {
                    IconButton(onClick = { menuOpen = true }, modifier = Modifier.size(48.dp)) {
                        Icon(
                            imageVector = Icons.Filled.MoreVert,
                            contentDescription = stringResource(R.string.options),
                            tint = glassTitleColor(),
                        )
                    }

                    if (menuOpen) {
                        val density = LocalDensity.current
                        Popup(
                            alignment = Alignment.TopEnd,
                            offset = with(density) { IntOffset(0, 52.dp.roundToPx()) },
                            properties = PopupProperties(focusable = true),
                            onDismissRequest = { menuOpen = false }
                        ) {
                            Surface(
                                shape = RoundedCornerShape(GlassTokens.InnerRadius),
                                color = glassSheetFill(), contentColor = glassTitleColor(),
                                modifier = Modifier
                                    .padding(end = 8.dp)
                                    .border(
                                        width = 1.dp,
                                        color = glassDividerColor(),
                                        shape = RoundedCornerShape(GlassTokens.InnerRadius)
                                    )
                            ) {
                                Column(Modifier.width(IntrinsicSize.Max).heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
                                    DropdownMenuItem(
                                        leadingIcon = { Icon(Icons.Filled.BugReport, null, tint = MaterialTheme.colorScheme.primary) },
                                        text = { Text(stringResource(R.string.launch_debug_mode)) },
                                        onClick = { menuOpen = false; onDebugRun() }
                                    )
                                    DropdownMenuItem(
                                        leadingIcon = { Icon(Icons.Filled.Description, null, tint = MaterialTheme.colorScheme.primary) },
                                        text = { Text(stringResource(R.string.launch_report_menu)) },
                                        onClick = { menuOpen = false; onLaunchReport() }
                                    )
                                    DropdownMenuItem(
                                        leadingIcon = { Icon(Icons.Filled.Folder, null, tint = MaterialTheme.colorScheme.primary) },
                                        text = { Text(stringResource(R.string.container_file_manager)) },
                                        onClick = { menuOpen = false; onFileManager() }
                                    )
                                    DropdownMenuItem(
                                        leadingIcon = { Icon(Icons.Filled.Edit, null, tint = MaterialTheme.colorScheme.primary) },
                                        text = { Text(stringResource(R.string.edit)) },
                                        onClick = { menuOpen = false; onEdit() }
                                    )
                                    DropdownMenuItem(
                                        leadingIcon = { Icon(Icons.Filled.ContentCopy, null, tint = MaterialTheme.colorScheme.primary) },
                                        text = { Text(stringResource(R.string.duplicate)) },
                                        onClick = { menuOpen = false; onDuplicate() }
                                    )
                                    DropdownMenuItem(
                                        leadingIcon = { Icon(Icons.Filled.Delete, null, tint = MaterialTheme.colorScheme.error) },
                                        text = { Text(stringResource(R.string.remove)) },
                                        onClick = { menuOpen = false; onRemove() }
                                    )
                                    DropdownMenuItem(
                                        leadingIcon = { Icon(Icons.Filled.Info, null, tint = MaterialTheme.colorScheme.primary) },
                                        text = { Text(stringResource(R.string.storage_info)) },
                                        onClick = { menuOpen = false; onStorageInfo() }
                                    )
                                    DropdownMenuItem(
                                        leadingIcon = { Icon(Icons.Filled.Refresh, null, tint = MaterialTheme.colorScheme.primary) },
                                        text = { Text(stringResource(R.string.reconfigure)) },
                                        onClick = { menuOpen = false; onReconfigure() }
                                    )
                                    DropdownMenuItem(
                                        leadingIcon = { Icon(Icons.Filled.Download, null, tint = MaterialTheme.colorScheme.primary) },
                                        text = { Text(stringResource(R.string.export_container)) },
                                        onClick = { menuOpen = false; onExport() }
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .semantics { stateDescription = characteristicsState }
                    .clickable(role = Role.Button) {
                        characteristicsExpanded = !characteristicsExpanded
                    }
                    .padding(horizontal = 2.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.container_characteristics),
                    fontSize = 13.sp,
                    color = glassDescColor(),
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = Icons.Filled.ExpandMore,
                    contentDescription = null,
                    tint = glassDescColor(),
                    modifier = Modifier.size(20.dp).rotate(characteristicsRotation),
                )
            }

            AnimatedVisibility(
                visible = characteristicsExpanded,
                enter = expandVertically(tween(180), expandFrom = Alignment.Top) + fadeIn(tween(180)),
                exit = shrinkVertically(tween(180), shrinkTowards = Alignment.Top) + fadeOut(tween(180)),
            ) {
                Column(
                    modifier = Modifier.padding(top = 2.dp, bottom = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        ContainerInfoChip("DXVK", chips.dxvkText, Modifier.weight(1f))
                        ContainerInfoChip("Turnip", chips.turnipText, Modifier.weight(1f))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        ContainerInfoChip(chips.emulatorLabel, chips.emulatorText, Modifier.weight(1f))
                        ContainerInfoChip(
                            stringResource(R.string.screen_size),
                            (container.screenSize ?: Container.DEFAULT_SCREEN_SIZE).replace("x", " × "),
                            Modifier.weight(1f),
                        )
                    }
                    ContainerInfoChip(
                        stringResource(R.string.container_size),
                        sizeText.ifEmpty { "…" },
                        Modifier.fillMaxWidth(),
                    )
                }
            }
            Spacer(Modifier.height(4.dp))

            // Запуск + настройки контейнера (шестерёнка открывает редактор).
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GlassSolidPill(onClick = onRun, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(22.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.run),
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
                GlassRoundIconButton(
                    icon = Icons.Filled.Settings,
                    description = stringResource(R.string.edit),
                    onClick = onEdit,
                    size = 46.dp,
                )
            }
        }
    }
}

/** Чип с версией: подпись сверху, значение снизу. */
@Composable
private fun ContainerInfoChip(label: String, value: String, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(GlassTokens.InnerRadius),
        color = glassCardFill(),
        contentColor = glassTitleColor(),
        border = BorderStroke(1.dp, glassDividerColor()),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            Text(
                text = label,
                fontSize = 12.sp,
                color = glassDescColor(),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = value,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StorageInfoDialogCompose(
    context: android.content.Context,
    container: Container,
    onDismiss: () -> Unit
) {
    val coroutineScope = rememberCoroutineScope()
    var driveCSize by remember { mutableLongStateOf(0L) }
    var cacheSize by remember { mutableLongStateOf(0L) }
    var totalSize by remember { mutableLongStateOf(0L) }
    var isLoading by remember { mutableStateOf(true) }

    val internalStorageSize = remember { com.winlator.cmod.core.FileUtils.getInternalStorageSize() }
    val rootDir = container.rootDir
    val driveCDir = remember(rootDir) { File(rootDir, ".wine/drive_c") }
    val cacheDir = remember(rootDir) { File(rootDir, ".cache") }

    LaunchedEffect(container) {
        isLoading = true
        withContext(Dispatchers.IO) {
            val dCSize = calculateDirectorySize(driveCDir)
            val cSize = calculateDirectorySize(cacheDir)
            withContext(Dispatchers.Main) {
                driveCSize = dCSize
                cacheSize = cSize
                totalSize = dCSize + cSize
                isLoading = false
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    painter = painterResource(R.drawable.icon_info),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(24.dp)
                )
                Text(stringResource(R.string.storage_info), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            }
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                if (isLoading) {
                    CircularProgressIndicator(modifier = Modifier.padding(24.dp))
                    Text(stringResource(R.string.loading), style = MaterialTheme.typography.bodyMedium)
                } else {
                    val progress = if (internalStorageSize > 0) totalSize.toFloat() / internalStorageSize else 0f
                    val percentage = (progress * 100).toInt()

                    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(100.dp)) {
                        CircularProgressIndicator(
                            progress = { progress.coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxSize(),
                            strokeWidth = 8.dp,
                            color = MaterialTheme.colorScheme.primary,
                            trackColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f)
                        )
                        Text(
                            text = "$percentage%",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }

                    Text(
                        text = stringResource(R.string.estimated_used_space),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Spacer(Modifier.height(4.dp))

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f), RoundedCornerShape(12.dp))
                            .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        DetailRow(label = "Drive C:", value = com.winlator.cmod.core.StringUtils.formatBytes(driveCSize))
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))
                        DetailRow(label = "Cache:", value = com.winlator.cmod.core.StringUtils.formatBytes(cacheSize))
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))
                        DetailRow(label = "Total Size:", value = com.winlator.cmod.core.StringUtils.formatBytes(totalSize))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    coroutineScope.launch {
                        isLoading = true
                        withContext(Dispatchers.IO) {
                            com.winlator.cmod.core.FileUtils.clear(cacheDir)
                            container.putExtra("desktopTheme", null)
                            container.saveData()
                            val dCSize = calculateDirectorySize(driveCDir)
                            withContext(Dispatchers.Main) {
                                driveCSize = dCSize
                                cacheSize = 0L
                                totalSize = dCSize
                                isLoading = false
                            }
                        }
                    }
                },
                enabled = !isLoading
            ) {
                Text(stringResource(R.string.clear_cache))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.close))
            }
        }
    )
}

@Composable
private fun DetailRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
    }
}
