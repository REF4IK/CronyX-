package com.winlator.cmod.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.winlator.cmod.R
import com.winlator.cmod.ui.components.GlassSheetContent
import com.winlator.cmod.ui.components.GlassTokens
import com.winlator.cmod.ui.components.glassAccent
import com.winlator.cmod.ui.components.glassDividerColor
import com.winlator.cmod.ui.components.glassIsDark
import com.winlator.cmod.ui.components.glassTitleColor
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.first

data class GameMenuAction(
    val icon: ImageVector,
    val label: String,
    val onClick: () -> Unit,
    val iconTint: Color? = null,
)

@Composable
internal fun GameDetailBottomBar(
    isRussian: Boolean,
    onMore: () -> Unit,
    onPlay: () -> Unit,
) {
    val moreLabel = if (isRussian) "Еще меню" else "More menu"
    val accent = storefrontBlue()
    Surface(color = storefrontBackground(), shadowElevation = 4.dp) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                onClick = onMore,
                modifier = Modifier
                    .size(54.dp)
                    .semantics { contentDescription = moreLabel },
                shape = RoundedCornerShape(15.dp),
                color = accent.copy(alpha = .10f),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Column(
                        modifier = Modifier.size(24.dp),
                        verticalArrangement = Arrangement.SpaceBetween,
                    ) {
                        repeat(2) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                repeat(2) {
                                    Box(
                                        Modifier
                                            .size(10.dp)
                                            .border(2.dp, accent, RoundedCornerShape(2.dp)),
                                    )
                                }
                            }
                        }
                    }
                }
            }
            Button(
                onClick = onPlay,
                shape = RoundedCornerShape(15.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0872DF), contentColor = Color.White),
                modifier = Modifier.weight(1f).height(54.dp),
            ) {
                Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(28.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    text = if (isRussian) "Играть" else "Play",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                )
            }
        }
    }
}

/** Лист в окне приложения: сохраняет полноэкранный режим MainActivity. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GameActionsBottomSheet(
    actions: List<GameMenuAction>,
    isRussian: Boolean,
    onDismiss: () -> Unit,
    title: String? = null,
) {
    // Modal-state даёт только Expanded/Hidden, без остановки на половине высоты.
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scaffoldState = rememberBottomSheetScaffoldState(bottomSheetState = sheetState)
    var dismissRequested by remember { mutableStateOf(false) }
    var pendingAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    val sheetTitle = title ?: if (isRussian) "Еще меню" else "More menu"

    fun dismiss(action: (() -> Unit)? = null) {
        if (dismissRequested) return
        pendingAction = action
        dismissRequested = true
    }

    LaunchedEffect(sheetState, dismissRequested) {
        if (dismissRequested) {
            sheetState.hide()
            currentOnDismiss()
            pendingAction?.invoke()
        } else {
            // Ждём измерения листа: без anchors expand() может открыться без анимации.
            snapshotFlow { sheetState.hasExpandedState }.first { it }
            sheetState.expand()
        }
    }
    LaunchedEffect(sheetState) {
        // Пропускаем начальный Hidden; учитываем также свайп во время появления.
        snapshotFlow { sheetState.currentValue to sheetState.targetValue }
            .dropWhile { (current, target) -> current == SheetValue.Hidden && target == SheetValue.Hidden }
            .first { (current, target) -> current == SheetValue.Hidden && target == SheetValue.Hidden }
        if (!dismissRequested) currentOnDismiss()
    }
    BackHandler { dismiss() }

    val scrimAlpha by animateFloatAsState(
        targetValue = if (sheetState.targetValue == SheetValue.Hidden) 0f else 0.5f,
        animationSpec = tween(200),
        label = "game-menu-scrim",
    )
    BottomSheetScaffold(
        modifier = Modifier.fillMaxSize(),
        scaffoldState = scaffoldState,
        sheetPeekHeight = 0.dp,
        sheetShape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        sheetContainerColor = Color.Transparent,
        sheetTonalElevation = 0.dp,
        sheetShadowElevation = 0.dp,
        sheetDragHandle = null,
        sheetSwipeEnabled = !dismissRequested,
        containerColor = Color.Transparent,
        sheetContent = {
            GlassSheetContent(
                modifier = Modifier
                    .semantics { paneTitle = sheetTitle }
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    ),
            ) {
                Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Text(
                        text = sheetTitle,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                        color = glassTitleColor(),
                        textAlign = TextAlign.Center,
                        modifier = Modifier.align(Alignment.Center).padding(horizontal = 48.dp),
                    )
                    IconButton(
                        onClick = { dismiss() },
                        modifier = Modifier.align(Alignment.CenterEnd),
                    ) {
                        Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.close), tint = glassTitleColor())
                    }
                }
                actions.chunked(4).forEachIndexed { rowIndex, rowActions ->
                    if (rowIndex > 0) {
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                            color = glassDividerColor(),
                        )
                    }
                    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                        rowActions.forEach { action ->
                            ActionGridItem(
                                icon = action.icon,
                                label = action.label,
                                onClick = { dismiss(action.onClick) },
                                iconTint = action.iconTint ?: glassAccent(),
                                modifier = Modifier.weight(1f),
                            )
                        }
                        repeat(4 - rowActions.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        },
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = scrimAlpha))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClickLabel = stringResource(R.string.close),
                    onClick = { dismiss() },
                ),
        )
    }
}

@Composable
private fun ActionGridItem(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    iconTint: Color = glassAccent(),
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(GlassTokens.InnerRadius))
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            modifier = Modifier
                .size(58.dp)
                .clip(CircleShape)
                .background(
                    if (glassIsDark()) Color.White.copy(alpha = 0.08f)
                    else Color.Black.copy(alpha = 0.05f),
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(imageVector = icon, contentDescription = label, tint = iconTint, modifier = Modifier.size(26.dp))
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = glassTitleColor(),
            maxLines = 2,
            textAlign = TextAlign.Center,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
