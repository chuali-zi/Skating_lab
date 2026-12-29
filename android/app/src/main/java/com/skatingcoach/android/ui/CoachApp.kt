@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.skatingcoach.android.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
fun CoachApp(vm: CoachViewModel) {
    val state by vm.state.collectAsStateWithLifecycle()
    // Drop remembered editor fields, sheets and snackbars when the verified account changes.
    key(state.accountScope) { ScopedCoachApp(vm, state) }
}

@Composable
private fun ScopedCoachApp(vm: CoachViewModel, state: CoachUiState) {
    val ext = SkatingThemeTokens.colors
    var showConnection by rememberSaveable { mutableStateOf(false) }
    var showRulePicker by rememberSaveable { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }

    // Keep the current action above the keyboard.
    val density = LocalDensity.current
    val imeVisible = WindowInsets.ime.getBottom(density) > 0
    val largeText = density.fontScale > 1.25f

    BackHandler(
        enabled = state.destination != Destination.PREPARE ||
            state.knowledgeDetail != null ||
            state.memorySource != null ||
            state.selectedEvidence != null,
    ) {
        when {
            state.selectedEvidence != null -> vm.closeEvidence()
            state.knowledgeDetail != null -> vm.closeKnowledgeDetail()
            state.memorySource != null -> vm.closeMemorySource()
            else -> vm.destination(Destination.PREPARE)
        }
    }

    LaunchedEffect(state.notice) {
        state.notice?.let {
            snackbar.showSnackbar(it)
            vm.clearNotice()
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shadowElevation = 0.dp,
            ) {
                Column {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .statusBarsPadding()
                            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                            .heightIn(min = 50.dp)
                            .padding(horizontal = if (largeText) 10.dp else 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            modifier = Modifier.padding(end = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                        ) {
                            Icon(
                                Icons.Outlined.AcUnit,
                                contentDescription = null,
                                modifier = Modifier.size(19.dp),
                                tint = ext.iceAccent,
                            )
                            Column {
                                Text(
                                    text = "Skating Lab",
                                    style = if (largeText) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                if (!largeText) Text(
                                    text = "AURORA / LAB",
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp, letterSpacing = 2.sp, lineHeight = 12.sp),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (state.destination == Destination.PLAN && !state.recoveryMode) {
                                MainDraftBackupActions(state, vm)
                            }
                        }

                        // Right top-bar action: active rule pill when connected, subtle connect button when offline
                        if (state.connected) {
                            Surface(
                                onClick = { showRulePicker = true },
                                modifier = Modifier.weight(1f, fill = false),
                                shape = RoundedCornerShape(999.dp),
                                color = ext.iceAccentSoft,
                                border = BorderStroke(1.dp, ext.iceAccent.copy(alpha = 0.25f)),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = if (largeText) 6.dp else 10.dp, vertical = 5.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                                ) {
                                    Text(
                                        text = state.activeRuleProfile.shortLabel.ifBlank { "ISU 规则" },
                                        modifier = Modifier.weight(1f, fill = false),
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = ext.iceAccent,
                                        maxLines = if (largeText) 2 else 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Icon(
                                        Icons.Outlined.KeyboardArrowDown,
                                        contentDescription = "切换规则",
                                        modifier = Modifier.size(14.dp),
                                        tint = ext.iceAccent,
                                    )
                                }
                            }
                        } else {
                            Surface(
                                onClick = { showConnection = true },
                                shape = RoundedCornerShape(999.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                border = BorderStroke(1.dp, ext.cardBorder),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                ) {
                                    Icon(
                                        Icons.Outlined.CloudOff,
                                        contentDescription = null,
                                        modifier = Modifier.size(14.dp),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Text(
                                        text = "连接服务",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                            }
                        }
                    }
                    Box(Modifier.fillMaxWidth().height(2.dp).background(Brush.horizontalGradient(
                        listOf(Color(0xFF173758), ext.iceAccent, Color(0xFF937AFF), Color(0xFF173758))
                    )))
                }
            }
        },
        bottomBar = {
            AnimatedVisibility(
                visible = !imeVisible,
                enter = slideInVertically { it } + fadeIn(),
                exit = slideOutVertically { it } + fadeOut(),
            ) {
                Surface(color = ext.navBarBg) {
                    Column {
                        HorizontalDivider(color = ext.cardBorder, thickness = 1.dp)
                        NavigationBar(
                            containerColor = ext.navBarBg,
                            tonalElevation = 0.dp,
                            modifier = Modifier.heightIn(min = 62.dp),
                        ) {
                            Destination.entries.forEach { destination ->
                                val selected = state.destination == destination
                                val iconScale by animateFloatAsState(
                                    if (selected) 1.13f else 1f,
                                    animationSpec = spring(dampingRatio = 0.72f, stiffness = 520f),
                                    label = "navigation selection",
                                )
                                NavigationBarItem(
                                    selected = selected,
                                    onClick = { vm.destination(destination) },
                                    label = {
                                        Text(
                                            destination.label,
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                        )
                                    },
                                    icon = {
                                        Icon(
                                            when (destination) {
                                                Destination.PREPARE -> Icons.Outlined.Tune
                                                Destination.PLAN -> Icons.Outlined.ViewAgenda
                                                Destination.KNOWLEDGE -> Icons.AutoMirrored.Outlined.MenuBook
                                                Destination.MEMORY -> Icons.Outlined.PersonOutline
                                            },
                                            contentDescription = destination.label,
                                            modifier = Modifier.size(21.dp).scale(iconScale),
                                        )
                                    },
                                    colors = NavigationBarItemDefaults.colors(
                                        selectedIconColor = ext.iceAccent,
                                        selectedTextColor = ext.iceAccent,
                                        indicatorColor = ext.iceAccentSoft,
                                        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                        unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    ),
                                )
                            }
                        }
                    }
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding(),
        ) {
            // Compact clean loading strip
            if (state.busy != null) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().height(2.5.dp),
                    color = ext.iceAccent,
                    trackColor = ext.iceAccentSoft,
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(ext.iceAccentSoft.copy(alpha = 0.65f))
                        .padding(horizontal = 16.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = state.busy.orEmpty(),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            // Clean dismissible error strip
            state.error?.let { message ->
                Surface(color = ext.roseSoft) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Outlined.ErrorOutline, null, Modifier.size(16.dp), tint = ext.rose)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = message,
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall,
                            color = ext.rose,
                        )
                        IconButton(onClick = vm::clearError, modifier = Modifier.size(34.dp)) {
                            Icon(Icons.Outlined.Close, "关闭提示", Modifier.size(16.dp), tint = ext.rose)
                        }
                    }
                }
            }

            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                if (state.destination == Destination.PREPARE || state.destination == Destination.PLAN) {
                    BaikalWorkspaceBackdrop()
                }
                Box(Modifier.widthIn(max = 720.dp).fillMaxSize()) {
                    when (state.destination) {
                        Destination.PREPARE -> PrepareScreen(
                            state = state,
                            vm = vm,
                            onConnect = { showConnection = true },
                            onOpenRulePicker = { showRulePicker = true },
                        )

                        Destination.PLAN -> PlanScreen(state = state, vm = vm)

                        Destination.KNOWLEDGE -> KnowledgeScreen(
                            state = state,
                            vm = vm,
                            onConnect = { showConnection = true },
                        )

                        Destination.MEMORY -> MemoryScreen(
                            state = state,
                            vm = vm,
                            onOpenConnection = { showConnection = true },
                        )
                    }
                }
            }
        }
    }

    if (showRulePicker) {
        RuleProfilePickerSheet(
            profiles = state.ruleProfiles,
            activeProfile = state.activeRuleProfile,
            onSelect = vm::selectRuleProfile,
            onDismiss = { showRulePicker = false },
            onGoToCustomRules = { vm.destination(Destination.KNOWLEDGE) },
        )
    }

    if (showConnection) {
        ConnectionDialog(
            state = state,
            onDismiss = { showConnection = false },
            onConnect = { url, token ->
                vm.connect(url, token)
                showConnection = false
            },
        )
    }

    state.memorySource?.let { source ->
        ModalBottomSheet(
            onDismissRequest = vm::closeMemorySource,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = MaterialTheme.colorScheme.surface,
            dragHandle = { BottomSheetDefaults.DragHandle(color = ext.cardBorder) },
        ) {
            Column(
                Modifier.navigationBarsPadding().padding(horizontal = 20.dp, vertical = 12.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("档案记录来源", style = MaterialTheme.typography.headlineSmall)
                Text(formatFriendlyDate(source.createdAt), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(source.content, style = MaterialTheme.typography.bodyLarge)
                Spacer(Modifier.height(16.dp))
            }
        }
    }

    state.selectedEvidence?.let { ev ->
        ModalBottomSheet(
            onDismissRequest = vm::closeEvidence,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = MaterialTheme.colorScheme.surface,
            dragHandle = { BottomSheetDefaults.DragHandle(color = ext.cardBorder) },
        ) {
            Column(
                Modifier.navigationBarsPadding().padding(horizontal = 20.dp, vertical = 12.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(ev.title, style = MaterialTheme.typography.headlineSmall)
                if (ev.locator.isNotBlank()) {
                    Text(ev.locator, style = MaterialTheme.typography.labelMedium, color = ext.iceAccent)
                }
                Text(ev.text.ifBlank { "详见官方规则或赛事档案。" }, style = MaterialTheme.typography.bodyLarge)
                Spacer(Modifier.height(16.dp))
            }
        }
    }

    state.knowledgeDetail?.let { detail ->
        ModalBottomSheet(
            onDismissRequest = vm::closeKnowledgeDetail,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = MaterialTheme.colorScheme.surface,
            dragHandle = { BottomSheetDefaults.DragHandle(color = ext.cardBorder) },
        ) {
            LazyColumn(
                modifier = Modifier.navigationBarsPadding(),
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(detail.title, Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
                        StatusPill(friendlyStatusLabel(detail.status), ext.iceAccentSoft, ext.iceAccent)
                    }
                }
                items(detail.blocks, key = { it.id }) { block ->
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (block.locator.isNotBlank()) {
                            Text(block.locator, style = MaterialTheme.typography.labelMedium, color = ext.iceAccent)
                        }
                        Text(block.text, style = MaterialTheme.typography.bodyLarge)
                    }
                }
                if (detail.blocks.isEmpty()) {
                    item {
                        Text(
                            when (detail.status.lowercase()) {
                                "awaiting_visual" -> "文件已保存。可前往「视频观察」授权采样复核。"
                                "failed" -> "资料处理未完成，可稍后刷新重试。"
                                else -> "资料正在解析中，稍后刷新可查看原文。"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                item { Spacer(Modifier.height(16.dp)) }
            }
        }
    }
}
