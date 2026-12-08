package com.winlator.cmod.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.BrokenImage
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.SubcomposeAsyncImage
import com.winlator.cmod.R
import com.winlator.cmod.container.Shortcut
import com.winlator.cmod.core.ShortcutCoverFetcher
import com.winlator.cmod.core.ShortcutCoverFetcher.CoverCatalog
import com.winlator.cmod.core.ShortcutCoverFetcher.CoverOption
import com.winlator.cmod.core.ShortcutCoverFetcher.CoverSource
import com.winlator.cmod.ui.components.FullscreenPickerDialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ShortcutCoverPickerDialog(
    shortcut: Shortcut,
    onDismiss: () -> Unit,
    onApplied: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var catalog by remember(shortcut) { mutableStateOf<CoverCatalog?>(null) }
    var selected by remember(shortcut) { mutableStateOf<CoverOption?>(null) }
    var loading by remember(shortcut) { mutableStateOf(true) }
    var loadFailed by remember(shortcut) { mutableStateOf(false) }
    var applying by remember(shortcut) { mutableStateOf(false) }
    var applyFailed by remember(shortcut) { mutableStateOf(false) }
    var retry by remember(shortcut) { mutableIntStateOf(0) }

    LaunchedEffect(shortcut, retry) {
        loading = true
        loadFailed = false
        selected = null
        try {
            catalog = ShortcutCoverFetcher.findCoverOptions(context, shortcut)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            catalog = null
            loadFailed = true
        } finally {
            loading = false
        }
    }

    FullscreenPickerDialog(
        onDismissRequest = onDismiss,
        backgroundColor = MaterialTheme.colorScheme.surface,
    ) {
        Surface(modifier = Modifier.fillMaxSize()) {
            Scaffold(
                modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing),
                contentWindowInsets = WindowInsets(0, 0, 0, 0),
                topBar = {
                    TopAppBar(
                        title = {
                            Column {
                                Text(stringResource(R.string.shortcut_cover_title))
                                Text(
                                    shortcut.name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        },
                        navigationIcon = {
                            IconButton(onClick = onDismiss) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
                            }
                        },
                        windowInsets = WindowInsets(0, 0, 0, 0),
                    )
                },
                bottomBar = {
                    Surface(tonalElevation = 3.dp) {
                        Column(Modifier.fillMaxWidth().padding(16.dp)) {
                            if (applyFailed) {
                                Text(
                                    stringResource(R.string.shortcut_cover_apply_failed),
                                    color = MaterialTheme.colorScheme.error,
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.padding(bottom = 12.dp),
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
                                Button(
                                    enabled = selected != null && !applying && !loading,
                                    onClick = {
                                        val option = selected ?: return@Button
                                        applying = true
                                        applyFailed = false
                                        scope.launch {
                                            try {
                                                ShortcutCoverFetcher.applyCoverOption(shortcut, option)
                                                onApplied()
                                            } catch (e: CancellationException) {
                                                throw e
                                            } catch (_: Exception) {
                                                applyFailed = true
                                            } finally {
                                                applying = false
                                            }
                                        }
                                    },
                                ) {
                                    if (applying) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(18.dp),
                                            color = MaterialTheme.colorScheme.onPrimary,
                                            strokeWidth = 2.dp,
                                        )
                                        Spacer(Modifier.width(8.dp))
                                    }
                                    Text(stringResource(if (applying) R.string.shortcut_cover_applying else R.string.apply))
                                }
                            }
                        }
                    }
                },
            ) { padding ->
                Column(Modifier.fillMaxSize().padding(padding)) {
                    val covers = catalog?.covers.orEmpty()
                    when {
                        loading -> CoverPickerMessage(stringResource(R.string.shortcut_cover_loading), loading = true)
                        covers.isEmpty() -> {
                            CoverPickerMessage(
                                stringResource(
                                    if (loadFailed || catalog?.alternativesUnavailable == true) R.string.shortcut_cover_load_failed
                                    else R.string.shortcut_cover_empty,
                                ),
                                onRetry = { retry++ },
                            )
                        }
                        else -> {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    stringResource(
                                        if (catalog?.alternativesUnavailable == true) R.string.shortcut_cover_partial
                                        else R.string.shortcut_cover_select_hint,
                                    ),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.weight(1f),
                                )
                                if (catalog?.alternativesUnavailable == true) {
                                    TextButton(onClick = { retry++ }, enabled = !applying) {
                                        Text(stringResource(R.string.shortcut_cover_retry))
                                    }
                                }
                            }
                            LazyVerticalGrid(
                                columns = GridCells.Adaptive(128.dp),
                                contentPadding = PaddingValues(16.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                items(covers, key = { it.id }) { option ->
                                    CoverOptionCard(
                                        option = option,
                                        selected = selected?.id == option.id,
                                        enabled = !applying,
                                        onSelect = { selected = option; applyFailed = false },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ColumnScope.CoverPickerMessage(text: String, loading: Boolean = false, onRetry: (() -> Unit)? = null) {
    Column(
        modifier = Modifier.fillMaxWidth().weight(1f).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        if (loading) {
            CircularProgressIndicator()
            Spacer(Modifier.height(16.dp))
        }
        Text(text, style = MaterialTheme.typography.bodyLarge)
        onRetry?.let {
            Spacer(Modifier.height(12.dp))
            TextButton(onClick = it) { Text(stringResource(R.string.shortcut_cover_retry)) }
        }
    }
}

@Composable
private fun CoverOptionCard(option: CoverOption, selected: Boolean, enabled: Boolean, onSelect: () -> Unit) {
    val previews = remember(option) { (listOf(option.previewUrl) + option.urls).distinct() }
    var previewIndex by remember(option) { mutableIntStateOf(0) }
    Surface(
        modifier = Modifier.fillMaxWidth().selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(
            if (selected) 3.dp else 1.dp,
            if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
        ),
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column {
            Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f)) {
                SubcomposeAsyncImage(
                    model = previews[previewIndex],
                    contentDescription = if (option.source == CoverSource.STEAM) "Steam" else "SteamGridDB",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                    onError = { if (previewIndex < previews.lastIndex) previewIndex++ },
                    loading = {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                        }
                    },
                    error = {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Icon(Icons.Filled.BrokenImage, stringResource(R.string.shortcut_cover_preview_failed))
                        }
                    },
                )
                if (selected) {
                    Surface(
                        modifier = Modifier.align(Alignment.TopEnd).padding(8.dp),
                        shape = RoundedCornerShape(50),
                        color = MaterialTheme.colorScheme.primary,
                    ) {
                        Icon(Icons.Filled.CheckCircle, null, modifier = Modifier.padding(4.dp).size(24.dp))
                    }
                }
            }
            Text(
                text = if (option.source == CoverSource.STEAM) "Steam" else option.author?.let { "SteamGridDB · $it" } ?: "SteamGridDB",
                modifier = Modifier.padding(10.dp),
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
