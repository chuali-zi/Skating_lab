@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.skatingcoach.android.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.background
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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
    var offlineStart by rememberSaveable { mutableStateOf(false) }
    val welcome = !offlineStart && state.showWelcome()
    var showRulePicker by rememberSaveable { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }

    // Hide navigation while the keyboard owns the bottom inset.
    val density = LocalDensity.current
    val imeVisible = WindowInsets.ime.getBottom(density) > 0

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
            if (!welcome) Surface(color = MaterialTheme.colorScheme.surface) {
                Row(
                    Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 14.dp)
                        .heightIn(min = 50.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    BladeMark(Modifier.size(28.dp))
                    val compact = density.fontScale > 1.15f
                    Text(
                        "花滑编排台", modifier = Modifier.weight(1f),
                        style = if (compact) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                    )
                    Surface(
                        onClick = { if (state.connected) showRulePicker = true else showConnection = true },
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surface,
                        contentColor = ext.iceAccent,
                    ) {
                        Row(
                            Modifier.widthIn(max = 172.dp).heightIn(min = 48.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            if (state.connected) {
                                Text(
                                    state.activeRuleProfile.shortLabel.ifBlank { "ISU 规则" },
                                    modifier = Modifier.weight(1f, fill = false),
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Icon(Icons.Outlined.KeyboardArrowDown, "切换规则", Modifier.size(18.dp))
                            } else {
                                Icon(Icons.Outlined.CloudOff, null, Modifier.size(18.dp))
                                Text("连接服务", style = MaterialTheme.typography.labelLarge)
                            }
                        }
                    }
                }
            }
        },
        bottomBar = {
            AnimatedVisibility(
                visible = !imeVisible && !welcome,
                enter = slideInVertically { it } + fadeIn(),
                exit = slideOutVertically { it } + fadeOut(),
            ) {
                Surface(color = ext.navBarBg) {
                    Row(Modifier.fillMaxWidth().navigationBarsPadding().selectableGroup()) {
                        Destination.entries.forEach { destination ->
                            val selected = state.destination == destination
                            val color = if (selected) ext.iceAccent else MaterialTheme.colorScheme.onSurfaceVariant
                            Column(
                                Modifier.weight(1f).heightIn(min = 56.dp)
                                    .selectable(selected, role = Role.Tab) { vm.destination(destination) }
                                    .padding(bottom = 5.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                Box(
                                    Modifier.width(22.dp).height(3.dp)
                                        .background(if (selected) color else ext.navBarBg, RoundedCornerShape(8.dp)),
                                )
                                Icon(
                                    when (destination) {
                                        Destination.PREPARE -> Icons.Outlined.Tune
                                        Destination.PLAN -> Icons.Outlined.IceSkating
                                        Destination.KNOWLEDGE -> Icons.AutoMirrored.Outlined.MenuBook
                                        Destination.MEMORY -> Icons.Outlined.PersonOutline
                                    },
                                    contentDescription = null,
                                    modifier = Modifier.size(22.dp),
                                    tint = color,
                                )
                                Text(
                                    destination.label, style = MaterialTheme.typography.labelMedium,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                    color = color,
                                )
                            }
                        }
                    }
                }
            }
        },
        snackbarHost = {
            // A previous edit's notice must not eat a second tap on undo, add or save.
            val hasActionRow = !welcome && (state.destination == Destination.PLAN || state.destination == Destination.PREPARE)
            SnackbarHost(snackbar, Modifier.padding(bottom = if (hasActionRow) 64.dp else 0.dp))
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding(),
        ) {
            // Keep network activity out of the controls.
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
                        IconButton(onClick = vm::clearError, modifier = Modifier.size(48.dp)) {
                            Icon(Icons.Outlined.Close, "关闭提示", Modifier.size(16.dp), tint = ext.rose)
                        }
                    }
                }
            }

            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                DestinationFrame(state.destination) {
                    when (state.destination) {
                        Destination.PREPARE -> if (welcome) {
                            WelcomePage(
                                onConnect = { showConnection = true },
                                onOffline = { offlineStart = true },
                                enabled = state.busy == null,
                            )
                        } else PrepareScreen(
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
            dragHandle = { SheetGrip() },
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
            dragHandle = { SheetGrip() },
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
            dragHandle = { SheetGrip() },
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
