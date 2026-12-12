package me.aap.tunspot.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SheetValue
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import me.aap.tunspot.R
import me.aap.tunspot.adb.AdbStarter.Status
import me.aap.tunspot.core.TunSpotService.State
import me.aap.tunspot.ui.theme.DispatchTheme
import me.aap.tunspot.ui.theme.TabularMono

data class TunSpotActions(
    val onToggleRouter: () -> Unit,
    val onStartServer: () -> Unit,
    val onStartPairing: () -> Unit,
    val onCancelPairing: () -> Unit,
    val onManualPair: (port: Int, code: String) -> Unit,
    val onRunDiagnostics: () -> Unit,
    val onCopyLogs: (String) -> Unit,
    val onShareLogs: (String) -> Unit,
    val onClearLogs: () -> Unit,
    val onOpenDeveloperOptions: () -> Unit,
    val onOpenVpnSettings: () -> Unit,
    val onOpenHotspotSettings: () -> Unit,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TunSpotScreen(
    state: TunSpotUiState,
    actions: TunSpotActions,
    showManualPairDialog: Boolean,
    onManualPairDialogChange: (Boolean) -> Unit,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var showLogSheet by rememberSaveable { mutableStateOf(false) }

    val copiedMsg = stringResource(R.string.logs_copied_snackbar)
    val clearedMsg = stringResource(R.string.logs_cleared_snackbar)

    val handleCopy: () -> Unit = {
        val text = state.visibleLog
        if (text.isNotEmpty()) {
            actions.onCopyLogs(text)
            scope.launch { snackbarHostState.showSnackbar(copiedMsg) }
        }
    }
    val handleClear: () -> Unit = {
        actions.onClearLogs()
        scope.launch { snackbarHostState.showSnackbar(clearedMsg) }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isExpanded = maxWidth >= 600.dp
        val showBottomDock = !isExpanded && maxHeight >= 520.dp

        Scaffold(
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            containerColor = MaterialTheme.colorScheme.background,
            snackbarHost = { SnackbarHost(snackbarHostState) },
            topBar = {
                DispatchTopBar(
                    showLogActions = !isExpanded,
                    diagnosticsRunning = state.diagnosticsRunning,
                    onRunDiagnostics = {
                        actions.onRunDiagnostics()
                        if (!isExpanded) showLogSheet = true
                    },
                    onOpenLogs = { showLogSheet = true },
                )
            },
            bottomBar = {
                if (showBottomDock) {
                    CompactLogDock(
                        state = state,
                        onOpen = { showLogSheet = true },
                    )
                }
            },
        ) { innerPadding ->
            if (isExpanded) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        RouteDispatchBanner(
                            state = state,
                            rounded = true,
                        )
                        DashboardControlsColumn(
                            state = state,
                            actions = actions,
                            onShowManualPair = { onManualPairDialogChange(true) },
                            horizontalPadding = 0.dp,
                        )
                    }
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        BilateralTelemetryBand(state = state)
                        DiagnosticsLogPanel(
                            state = state,
                            onRunDiagnostics = actions.onRunDiagnostics,
                            onCopy = handleCopy,
                            onShare = { if (state.visibleLog.isNotEmpty()) actions.onShareLogs(state.visibleLog) },
                            onClear = handleClear,
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                        )
                    }
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    RouteDispatchBanner(
                        state = state,
                        rounded = false,
                    )
                    DashboardControlsColumn(
                        state = state,
                        actions = actions,
                        onShowManualPair = { onManualPairDialogChange(true) },
                        horizontalPadding = 16.dp,
                    )
                    Box(modifier = Modifier.padding(horizontal = 16.dp)) {
                        BilateralTelemetryBand(state = state)
                    }
                    Spacer(
                        modifier = Modifier
                            .height(12.dp)
                            .then(if (showBottomDock) Modifier else Modifier.navigationBarsPadding()),
                    )
                }
            }
        }

        if (showLogSheet && !isExpanded) {
            val sheetState = rememberBottomSheetState(initialValue = SheetValue.Hidden)
            ModalBottomSheet(
                onDismissRequest = { showLogSheet = false },
                sheetState = sheetState,
                containerColor = DispatchTheme.colors.logSurface,
                contentColor = DispatchTheme.colors.onLogSurface,
            ) {
                DiagnosticsLogPanel(
                    state = state,
                    onRunDiagnostics = actions.onRunDiagnostics,
                    onCopy = handleCopy,
                    onShare = { if (state.visibleLog.isNotEmpty()) actions.onShareLogs(state.visibleLog) },
                    onClear = handleClear,
                    inSheet = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 320.dp, max = 560.dp)
                        .navigationBarsPadding(),
                )
            }
        }

        if (showManualPairDialog) {
            ManualPairDialog(
                initialPort = state.adb.pairingPort,
                onDismiss = { onManualPairDialogChange(false) },
                onSubmit = { port, code ->
                    onManualPairDialogChange(false)
                    actions.onManualPair(port, code)
                },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DispatchTopBar(
    showLogActions: Boolean,
    diagnosticsRunning: Boolean,
    onRunDiagnostics: () -> Unit,
    onOpenLogs: () -> Unit,
) {
    val colors = DispatchTheme.colors
    Column {
        TopAppBar(
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = colors.topBar,
                titleContentColor = colors.onTopBar,
                actionIconContentColor = colors.onTopBar,
            ),
            windowInsets = WindowInsets(0, 0, 0, 0),
            modifier = Modifier
                .background(colors.topBar)
                .statusBarsPadding()
                .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal)),
            title = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.app_name),
                        style = MaterialTheme.typography.titleLarge,
                        color = colors.onTopBar,
                        maxLines = 1,
                    )
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = colors.onTopBar.copy(alpha = 0.12f),
                        border = BorderStroke(1.dp, colors.onTopBar.copy(alpha = 0.24f)),
                    ) {
                        Text(
                            text = stringResource(R.string.app_mode_tag),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.topBarSubtle,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }
            },
            actions = {
                if (showLogActions) {
                    Row(
                        modifier = Modifier.padding(end = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        TopBarActionPill(
                            label = stringResource(R.string.diagnostics),
                            icon = TunSpotIcons.Diagnostics,
                            enabled = !diagnosticsRunning,
                            loading = diagnosticsRunning,
                            onClick = onRunDiagnostics,
                        )
                        TopBarActionPill(
                            label = stringResource(R.string.logs_action_short),
                            icon = TunSpotIcons.Terminal,
                            enabled = true,
                            loading = false,
                            onClick = onOpenLogs,
                        )
                    }
                }
            },
        )
        HorizontalDivider(thickness = 1.dp, color = colors.onTopBar.copy(alpha = 0.12f))
    }
}

@Composable
private fun TopBarActionPill(
    label: String,
    icon: ImageVector,
    enabled: Boolean,
    loading: Boolean,
    onClick: () -> Unit,
) {
    val colors = DispatchTheme.colors
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .clip(RoundedCornerShape(20.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .alpha(if (enabled) 1f else 0.55f),
    ) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = colors.onTopBar.copy(alpha = 0.10f),
            border = BorderStroke(1.dp, colors.onTopBar.copy(alpha = 0.28f)),
            modifier = Modifier.heightIn(min = 34.dp),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (loading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp,
                        color = colors.onTopBar,
                    )
                } else {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = colors.onTopBar,
                        modifier = Modifier.size(15.dp),
                    )
                }
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.onTopBar,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun RouteDispatchBanner(
    state: TunSpotUiState,
    rounded: Boolean,
) {
    val colors = DispatchTheme.colors
    val targetBg = when {
        state.isFailClosedAlert -> colors.bannerError
        state.router.state == State.RUNNING -> colors.bannerActive
        state.router.state == State.STARTING || state.router.state == State.STOPPING -> colors.bannerWarning
        else -> colors.bannerIdle
    }
    val fg = when {
        state.isFailClosedAlert -> colors.onBannerError
        state.router.state == State.RUNNING -> colors.onBannerActive
        state.router.state == State.STARTING || state.router.state == State.STOPPING -> colors.onBannerWarning
        else -> colors.onBannerIdle
    }
    val subFg = when {
        state.isFailClosedAlert -> colors.bannerErrorSub
        state.router.state == State.RUNNING -> colors.bannerActiveSub
        state.router.state == State.STARTING || state.router.state == State.STOPPING -> colors.bannerWarningSub
        else -> colors.bannerIdleSub
    }
    val animatedBg by animateColorAsState(
        targetValue = targetBg,
        animationSpec = tween(durationMillis = 200),
        label = "bannerBg",
    )

    val headline = when {
        state.isFailClosedAlert -> stringResource(R.string.banner_fail_closed)
        state.router.state == State.RUNNING -> stringResource(R.string.banner_running)
        state.router.state == State.STARTING -> stringResource(R.string.banner_starting)
        state.router.state == State.STOPPING -> stringResource(R.string.banner_stopping)
        state.serverConnected && state.vpn.active -> stringResource(R.string.banner_ready)
        else -> stringResource(R.string.banner_setup_needed)
    }
    val subtitle = when {
        state.isFailClosedAlert -> state.router.message
        state.router.state == State.RUNNING -> stringResource(R.string.banner_sub_running)
        state.router.state == State.STARTING || state.router.state == State.STOPPING ->
            state.router.message.ifEmpty { headline }
        state.serverConnected && state.vpn.active -> stringResource(R.string.banner_sub_ready)
        !state.serverConnected && !state.vpn.active -> stringResource(R.string.banner_sub_blocked_both)
        !state.serverConnected -> stringResource(R.string.banner_sub_blocked_server)
        else -> stringResource(R.string.banner_sub_blocked_vpn)
    }

    Surface(
        color = animatedBg,
        contentColor = fg,
        shape = if (rounded) RoundedCornerShape(12.dp) else RoundedCornerShape(0.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = headline,
                    style = MaterialTheme.typography.headlineMedium,
                    color = fg,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = subFg,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = state.router.clients.toString(),
                    style = TabularMono.copy(fontSize = 24.sp, fontWeight = FontWeight.Bold, lineHeight = 26.sp),
                    color = fg,
                )
                Text(
                    text = stringResource(
                        if (state.router.clients == 1) R.string.client_singular else R.string.clients_label,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = subFg,
                )
            }
        }
    }
}

@Composable
private fun DashboardControlsColumn(
    state: TunSpotUiState,
    actions: TunSpotActions,
    onShowManualPair: () -> Unit,
    horizontalPadding: androidx.compose.ui.unit.Dp,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPadding),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        AnimatedVisibility(
            visible = state.isFailClosedAlert,
            enter = fadeIn(tween(180)) + expandVertically(tween(200)),
            exit = fadeOut(tween(150)) + shrinkVertically(tween(180)),
        ) {
            FailClosedNotice(
                message = state.router.message,
                onOpenHotspotSettings = actions.onOpenHotspotSettings,
            )
        }

        PrerequisiteFlightStrip(
            state = state,
            onOpenDeveloperOptions = actions.onOpenDeveloperOptions,
            onOpenVpnSettings = actions.onOpenVpnSettings,
            onOpenHotspotSettings = actions.onOpenHotspotSettings,
        )

        PrimaryRouterControl(
            state = state,
            onToggle = actions.onToggleRouter,
        )

        AnimatedVisibility(
            visible = !state.serverConnected,
            enter = fadeIn(tween(180)) + expandVertically(tween(200)),
            exit = fadeOut(tween(150)) + shrinkVertically(tween(180)),
        ) {
            InlineAdbSetupBand(
                state = state,
                onStartServer = actions.onStartServer,
                onStartPairing = actions.onStartPairing,
                onCancelPairing = actions.onCancelPairing,
                onShowManualPair = onShowManualPair,
                onOpenDeveloperOptions = actions.onOpenDeveloperOptions,
            )
        }

        AnimatedVisibility(
            visible = state.serverConnected && !state.vpn.active,
            enter = fadeIn(tween(180)) + expandVertically(tween(200)),
            exit = fadeOut(tween(150)) + shrinkVertically(tween(180)),
        ) {
            InlineVpnRecoveryBand(onOpenVpnSettings = actions.onOpenVpnSettings)
        }
    }
}

@Composable
private fun FailClosedNotice(
    message: String,
    onOpenHotspotSettings: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.errorContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = TunSpotIcons.Warning,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
            OutlinedButton(
                onClick = onOpenHotspotSettings,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.error),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onErrorContainer),
                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
            ) {
                Text(stringResource(R.string.fail_closed_check_hotspot))
                Spacer(modifier = Modifier.width(6.dp))
                Icon(
                    imageVector = TunSpotIcons.OpenInNew,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

private enum class StampTone { OK, WARN, ERR, IDLE }

@Composable
private fun PrerequisiteFlightStrip(
    state: TunSpotUiState,
    onOpenDeveloperOptions: () -> Unit,
    onOpenVpnSettings: () -> Unit,
    onOpenHotspotSettings: () -> Unit,
) {
    val colors = DispatchTheme.colors
    val adbStamp = when {
        state.serverConnected -> stringResource(R.string.stamp_ok) to StampTone.OK
        state.adb.status == Status.ERROR -> stringResource(R.string.stamp_err) to StampTone.ERR
        state.adb.pairingServiceActive || state.adb.status == Status.PAIRING ->
            stringResource(R.string.stamp_pair) to StampTone.WARN
        state.adbBusy -> stringResource(R.string.stamp_wait) to StampTone.WARN
        else -> stringResource(R.string.stamp_off) to StampTone.WARN
    }
    val adbSub = when {
        state.serverConnected -> stringResource(R.string.bay_adb_connected)
        state.adb.pairingServiceActive || state.adb.status == Status.PAIRING ->
            stringResource(R.string.bay_adb_pairing)
        state.adbBusy -> stringResource(R.string.bay_adb_busy)
        state.adb.paired && state.adb.wirelessDebugEnabled == false ->
            stringResource(R.string.bay_adb_wireless_off)
        state.adb.paired -> stringResource(R.string.bay_adb_disconnected)
        else -> stringResource(R.string.bay_adb_unpaired)
    }

    val vpnStamp = if (state.vpn.active) {
        stringResource(R.string.stamp_up) to StampTone.OK
    } else {
        stringResource(R.string.stamp_off) to StampTone.WARN
    }
    val vpnDetail = if (state.vpn.active) {
        val domain = state.vpn.searchDomain.ifEmpty { "-" }
        "${stringResource(R.string.bay_vpn_mtu, state.vpn.mtu)} · $domain"
    } else {
        stringResource(R.string.bay_vpn_off)
    }

    val apStamp = when {
        state.isFailClosedAlert -> stringResource(R.string.stamp_err) to StampTone.ERR
        state.router.hotspotActive -> stringResource(R.string.stamp_on) to StampTone.OK
        else -> stringResource(R.string.stamp_off) to StampTone.IDLE
    }
    val apSub = if (state.router.hotspotActive) {
        stringResource(R.string.bay_ap_bridged)
    } else {
        stringResource(R.string.bay_ap_standby)
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = colors.band,
        border = BorderStroke(1.dp, colors.bandBorder),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min),
        ) {
            FlightStripBay(
                title = stringResource(R.string.bay_adb_title),
                stamp = adbStamp.first,
                tone = adbStamp.second,
                detail = adbSub,
                linkLabel = stringResource(R.string.bay_link_dev),
                monoDetail = false,
                onClick = onOpenDeveloperOptions,
                modifier = Modifier.weight(1f),
            )
            VerticalDivider(
                modifier = Modifier.fillMaxHeight(),
                thickness = 1.dp,
                color = colors.hairline,
            )
            FlightStripBay(
                title = stringResource(R.string.bay_vpn_title),
                stamp = vpnStamp.first,
                tone = vpnStamp.second,
                detail = vpnDetail,
                linkLabel = stringResource(R.string.bay_link_vpn),
                monoDetail = state.vpn.active,
                onClick = onOpenVpnSettings,
                modifier = Modifier.weight(1f),
            )
            VerticalDivider(
                modifier = Modifier.fillMaxHeight(),
                thickness = 1.dp,
                color = colors.hairline,
            )
            FlightStripBay(
                title = stringResource(R.string.bay_ap_title),
                stamp = apStamp.first,
                tone = apStamp.second,
                detail = apSub,
                linkLabel = stringResource(R.string.bay_link_hotspot),
                monoDetail = false,
                onClick = onOpenHotspotSettings,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun FlightStripBay(
    title: String,
    stamp: String,
    tone: StampTone,
    detail: String,
    linkLabel: String,
    monoDetail: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = DispatchTheme.colors
    val (stampBg, stampFg) = when (tone) {
        StampTone.OK -> colors.stampOkBg to colors.stampOkFg
        StampTone.WARN -> colors.stampWarnBg to colors.stampWarnFg
        StampTone.ERR -> colors.stampErrBg to colors.stampErrFg
        StampTone.IDLE -> colors.stampIdleBg to colors.stampIdleFg
    }
    val accessibilityLabel = stringResource(R.string.bay_content_description, title, stamp, detail, linkLabel)
    Column(
        modifier = modifier
            .fillMaxHeight()
            .defaultMinSize(minHeight = 84.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = accessibilityLabel }
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = stampBg,
                ) {
                    Text(
                        text = stamp,
                        style = MaterialTheme.typography.labelSmall,
                        color = stampFg,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                    )
                }
                Text(
                    text = detail,
                    style = if (monoDetail) {
                        TabularMono.copy(fontSize = 11.5.sp, fontWeight = FontWeight.Medium, lineHeight = 16.sp)
                    } else {
                        MaterialTheme.typography.bodySmall
                    },
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = linkLabel,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Icon(
                imageVector = TunSpotIcons.OpenInNew,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(12.dp),
            )
        }
    }
}

@Composable
private fun InlineAdbSetupBand(
    state: TunSpotUiState,
    onStartServer: () -> Unit,
    onStartPairing: () -> Unit,
    onCancelPairing: () -> Unit,
    onShowManualPair: () -> Unit,
    onOpenDeveloperOptions: () -> Unit,
) {
    val colors = DispatchTheme.colors
    val adb = state.adb
    val pairingActive = adb.pairingServiceActive || adb.status == Status.PAIRING
    val wirelessOff = adb.paired && adb.wirelessDebugEnabled == false
    val isError = adb.status == Status.ERROR

    val title = when {
        pairingActive -> stringResource(R.string.setup_adb_pairing_title)
        wirelessOff -> stringResource(R.string.setup_adb_wireless_off_title)
        adb.paired -> stringResource(R.string.setup_adb_server_stopped_title)
        else -> stringResource(R.string.setup_adb_title)
    }

    val detailMessage = when {
        adb.status == Status.SEARCHING && adb.wirelessDebugEnabled == false ->
            stringResource(R.string.server_wireless_off)
        adb.status != Status.IDLE && adb.message.isNotEmpty() -> adb.message
        wirelessOff -> stringResource(R.string.server_wireless_off)
        adb.paired -> stringResource(R.string.server_not_connected_paired)
        else -> null
    }

    val borderColor = if (isError) MaterialTheme.colorScheme.error else colors.bandBorder

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = colors.band,
        border = BorderStroke(1.dp, borderColor),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )

            if (state.adbBusy || pairingActive) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .clip(RoundedCornerShape(2.dp)),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = colors.hairline,
                )
            }

            if (detailMessage != null) {
                Text(
                    text = detailMessage,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = stringResource(R.string.setup_adb_step_1),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = stringResource(R.string.setup_adb_step_2),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = stringResource(R.string.setup_adb_step_3),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                when {
                    pairingActive -> {
                        Button(
                            onClick = onShowManualPair,
                            enabled = !state.adbBusy,
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp),
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                        ) {
                            Icon(TunSpotIcons.Key, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.adb_enter_code), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        OutlinedButton(
                            onClick = onCancelPairing,
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp),
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                        ) {
                            Text(stringResource(R.string.adb_cancel_pair), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }

                    wirelessOff -> {
                        Button(
                            onClick = onOpenDeveloperOptions,
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp),
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                        ) {
                            Text(stringResource(R.string.adb_open_dev_options), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        OutlinedButton(
                            onClick = onStartServer,
                            enabled = !state.adbBusy,
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp),
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                        ) {
                            Text(stringResource(R.string.adb_start_server), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }

                    adb.paired -> {
                        Button(
                            onClick = onStartServer,
                            enabled = !state.adbBusy,
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp),
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                        ) {
                            Text(stringResource(R.string.adb_start_server), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        OutlinedButton(
                            onClick = onStartPairing,
                            enabled = !state.adbBusy,
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp),
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                        ) {
                            Text(stringResource(R.string.adb_pair), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }

                    else -> {
                        Button(
                            onClick = onStartPairing,
                            enabled = !state.adbBusy,
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp),
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                        ) {
                            Text(stringResource(R.string.adb_pair_wireless), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        OutlinedButton(
                            onClick = onShowManualPair,
                            enabled = !state.adbBusy,
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp),
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                        ) {
                            Text(stringResource(R.string.adb_enter_code), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }

            if (!adb.paired && !pairingActive) {
                Text(
                    text = stringResource(R.string.setup_adb_script_hint),
                    style = TabularMono.copy(fontSize = 11.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun InlineVpnRecoveryBand(onOpenVpnSettings: () -> Unit) {
    val colors = DispatchTheme.colors
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = colors.band,
        border = BorderStroke(1.dp, colors.bandBorder),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.setup_vpn_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(R.string.setup_vpn_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FilledTonalButton(
                onClick = onOpenVpnSettings,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
            ) {
                Text(stringResource(R.string.shortcut_vpn))
                Spacer(modifier = Modifier.width(6.dp))
                Icon(TunSpotIcons.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
            }
        }
    }
}

@Composable
private fun PrimaryRouterControl(
    state: TunSpotUiState,
    onToggle: () -> Unit,
) {
    val colors = DispatchTheme.colors
    val isRunning = state.router.state == State.RUNNING
    val isBusy = state.router.state == State.STARTING || state.router.state == State.STOPPING
    val label = stringResource(
        if (state.router.state == State.IDLE) R.string.start_router else R.string.stop_router,
    )

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Button(
            onClick = onToggle,
            enabled = state.canToggleRouter,
            shape = RoundedCornerShape(14.dp),
            border = if (!state.canToggleRouter) BorderStroke(1.dp, colors.bandBorder) else null,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 54.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                disabledContainerColor = colors.bandSubtle,
                disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            ),
        ) {
            when {
                isBusy -> {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                }
                isRunning -> {
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(colors.dotLive),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Icon(
                        imageVector = TunSpotIcons.Stop,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                }
                else -> {
                    Icon(
                        imageVector = TunSpotIcons.Play,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.titleMedium,
            )
        }
        Text(
            text = stringResource(
                if (state.canToggleRouter || isRunning) R.string.router_guard_note else R.string.router_blocked_hint,
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun BilateralTelemetryBand(state: TunSpotUiState) {
    val colors = DispatchTheme.colors
    val stats = state.router.stats
    val rxRate = ThroughputTracker.formatRate(state.throughput.rxBytesPerSec)
    val txRate = ThroughputTracker.formatRate(state.throughput.txBytesPerSec)

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = colors.band,
        border = BorderStroke(1.dp, colors.bandBorder),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Min),
            ) {
                FlowMetricColumn(
                    icon = TunSpotIcons.ArrowUp,
                    label = stringResource(R.string.telemetry_upload),
                    rate = rxRate,
                    total = ThroughputTracker.formatTotal(stats.rxBytes),
                    modifier = Modifier.weight(1f),
                )
                VerticalDivider(
                    modifier = Modifier.fillMaxHeight(),
                    thickness = 1.dp,
                    color = colors.hairline,
                )
                FlowMetricColumn(
                    icon = TunSpotIcons.ArrowDown,
                    label = stringResource(R.string.telemetry_download),
                    rate = txRate,
                    total = ThroughputTracker.formatTotal(stats.txBytes),
                    modifier = Modifier.weight(1f),
                )
            }
            HorizontalDivider(thickness = 1.dp, color = colors.hairline)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.bandSubtle)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                SessionCounterCell(
                    label = stringResource(R.string.session_tcp),
                    count = stats.tcpSessions,
                    modifier = Modifier.weight(1f),
                )
                SessionCounterCell(
                    label = stringResource(R.string.session_udp),
                    count = stats.udpSessions,
                    modifier = Modifier.weight(1f),
                )
                SessionCounterCell(
                    label = stringResource(R.string.session_icmp),
                    count = stats.icmpSessions,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun FlowMetricColumn(
    icon: ImageVector,
    label: String,
    rate: FormattedFigure,
    total: String,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(14.dp),
            )
            Text(
                text = label.uppercase(),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                text = rate.value,
                style = TabularMono.copy(fontSize = 24.sp, fontWeight = FontWeight.Bold, lineHeight = 28.sp),
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = rate.unit,
                style = TabularMono.copy(fontSize = 12.sp, fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                modifier = Modifier.padding(bottom = 3.dp),
            )
        }
        Text(
            text = stringResource(R.string.telemetry_total, total),
            style = TabularMono.copy(fontSize = 12.sp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun SessionCounterCell(
    label: String,
    count: Int,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = count.toString(),
            style = TabularMono.copy(fontSize = 18.sp, fontWeight = FontWeight.Bold),
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun CompactLogDock(
    state: TunSpotUiState,
    onOpen: () -> Unit,
) {
    val colors = DispatchTheme.colors
    val previewLines = remember(state.visibleLog) {
        state.visibleLog
            .lineSequence()
            .filter { it.isNotBlank() }
            .toList()
            .takeLast(2)
            .joinToString("\n")
    }
    Surface(
        onClick = onOpen,
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
        color = colors.logSurface,
        contentColor = colors.onLogSurface,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .size(width = 36.dp, height = 4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(colors.onLogSurface.copy(alpha = 0.28f)),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = TunSpotIcons.Terminal,
                        contentDescription = null,
                        tint = colors.logAccent,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = stringResource(R.string.logs_title),
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.onLogSurface,
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = stringResource(R.string.logs_line_count, state.visibleLogLineCount),
                        style = TabularMono.copy(fontSize = 11.sp),
                        color = colors.logAccent,
                    )
                    Icon(
                        imageVector = TunSpotIcons.ChevronUp,
                        contentDescription = null,
                        tint = colors.logAccent,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
            Text(
                text = previewLines.ifEmpty { stringResource(R.string.logs_empty_hint) },
                style = TabularMono.copy(fontSize = 11.sp, lineHeight = 16.sp),
                color = colors.logSubtle,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun DiagnosticsLogPanel(
    state: TunSpotUiState,
    onRunDiagnostics: () -> Unit,
    onCopy: () -> Unit,
    onShare: () -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
    inSheet: Boolean = false,
) {
    val colors = DispatchTheme.colors
    val scrollState = rememberScrollState()
    val hasLogs = state.visibleLog.isNotEmpty()

    LaunchedEffect(state.visibleLog) {
        if (hasLogs) scrollState.scrollTo(scrollState.maxValue)
    }

    Surface(
        shape = if (inSheet) RoundedCornerShape(0.dp) else RoundedCornerShape(12.dp),
        color = colors.logSurface,
        contentColor = colors.onLogSurface,
        border = if (inSheet) null else BorderStroke(1.dp, colors.bandBorder),
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.logs_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.onLogSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = stringResource(R.string.logs_line_count, state.visibleLogLineCount),
                        style = TabularMono.copy(fontSize = 11.sp),
                        color = colors.logSubtle,
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    if (!inSheet) {
                        IconButton(onClick = onRunDiagnostics, enabled = !state.diagnosticsRunning) {
                            if (state.diagnosticsRunning) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = colors.logAccent,
                                )
                            } else {
                                Icon(
                                    imageVector = TunSpotIcons.Diagnostics,
                                    contentDescription = stringResource(R.string.logs_run_diagnostics),
                                    tint = colors.logAccent,
                                )
                            }
                        }
                    }
                    IconButton(onClick = onCopy, enabled = hasLogs) {
                        Icon(
                            imageVector = TunSpotIcons.Copy,
                            contentDescription = stringResource(R.string.logs_copy),
                            tint = if (hasLogs) colors.logAccent else colors.logSubtle.copy(alpha = 0.4f),
                        )
                    }
                    IconButton(onClick = onShare, enabled = hasLogs) {
                        Icon(
                            imageVector = TunSpotIcons.Share,
                            contentDescription = stringResource(R.string.logs_share),
                            tint = if (hasLogs) colors.logAccent else colors.logSubtle.copy(alpha = 0.4f),
                        )
                    }
                    IconButton(onClick = onClear, enabled = hasLogs) {
                        Icon(
                            imageVector = TunSpotIcons.Clear,
                            contentDescription = stringResource(R.string.logs_clear),
                            tint = if (hasLogs) colors.logAccent else colors.logSubtle.copy(alpha = 0.4f),
                        )
                    }
                }
            }

            if (inSheet) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = onRunDiagnostics,
                        enabled = !state.diagnosticsRunning,
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.logAccent,
                            contentColor = colors.onLogAccent,
                        ),
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    ) {
                        if (state.diagnosticsRunning) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = colors.onLogAccent,
                            )
                        } else {
                            Icon(TunSpotIcons.Diagnostics, contentDescription = null, modifier = Modifier.size(16.dp))
                        }
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(
                                if (state.diagnosticsRunning) R.string.logs_running else R.string.logs_run_diagnostics,
                            ),
                        )
                    }
                }
            }

            HorizontalDivider(thickness = 1.dp, color = colors.onLogSurface.copy(alpha = 0.14f))

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .verticalScroll(scrollState),
            ) {
                if (hasLogs) {
                    SelectionContainer {
                        Text(
                            text = state.visibleLog,
                            style = TabularMono.copy(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.5.sp,
                                lineHeight = 17.sp,
                            ),
                            color = colors.onLogSurface,
                        )
                    }
                } else {
                    Text(
                        text = stringResource(R.string.logs_empty_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.logSubtle,
                    )
                }
            }
        }
    }
}

@Composable
private fun ManualPairDialog(
    initialPort: Int?,
    onDismiss: () -> Unit,
    onSubmit: (port: Int, code: String) -> Unit,
) {
    var portText by rememberSaveable { mutableStateOf(initialPort?.toString().orEmpty()) }
    var codeText by rememberSaveable { mutableStateOf("") }
    var showError by remember { mutableStateOf(false) }

    val trySubmit = {
        val port = portText.trim().toIntOrNull()
        val code = codeText.trim()
        if (port != null && port in 1..65535 && code.isNotEmpty()) {
            onSubmit(port, code)
        } else {
            showError = true
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.adb_pairing_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = stringResource(R.string.adb_manual_pair_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = portText,
                    onValueChange = {
                        portText = it.filter(Char::isDigit)
                        showError = false
                    },
                    label = { Text(stringResource(R.string.adb_port_hint)) },
                    singleLine = true,
                    isError = showError && (portText.toIntOrNull() !in 1..65535),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Number,
                        imeAction = ImeAction.Next,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = codeText,
                    onValueChange = {
                        codeText = it.filter(Char::isDigit).take(6)
                        showError = false
                    },
                    label = { Text(stringResource(R.string.adb_code_hint)) },
                    singleLine = true,
                    isError = showError && codeText.isBlank(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Number,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { trySubmit() }),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (showError) {
                    Text(
                        text = stringResource(R.string.adb_manual_pair_invalid),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.adb_cancel))
            }
        },
        confirmButton = {
            Button(onClick = trySubmit) {
                Text(stringResource(R.string.adb_pair))
            }
        },
    )
}
