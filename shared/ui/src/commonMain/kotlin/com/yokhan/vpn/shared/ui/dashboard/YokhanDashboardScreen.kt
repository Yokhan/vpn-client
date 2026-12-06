package com.yokhan.gates.shared.ui.dashboard

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.yokhan.gates.shared.domain.ConnectionStatus
import com.yokhan.gates.shared.domain.DashboardState
import com.yokhan.gates.shared.ui.design.YokhanLayout
import com.yokhan.gates.shared.ui.design.YokhanMotion
import com.yokhan.gates.shared.ui.shuttle3d.GatesShuttle3DView
import com.yokhan.gates.shared.ui.design.YokhanPalette
import com.yokhan.gates.shared.ui.design.YokhanRadius
import com.yokhan.gates.shared.ui.design.YokhanSpacing
import com.yokhan.gates.shared.ui.design.YokhanStroke
import com.yokhan.gates.shared.ui.design.YokhanTypography
import com.yokhan.gates.shared.ui.design.YokhanStarfield
import com.yokhan.gates.shared.ui.design.yokhanPalette
import com.yokhan.gates.shared.ui.design.yokhanTypography
import nb4a.shared_ui.generated.resources.Res
import nb4a.shared_ui.generated.resources.ic_dashboard_spaceship
import nb4a.shared_ui.generated.resources.ic_dashboard_spaceship_flame
import org.jetbrains.compose.resources.painterResource
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Immutable
data class DashboardProfileUiItem(
    val id: Long,
    val name: String,
    val protocol: String,
    val isActive: Boolean,
)

@Immutable
data class DashboardUiActions(
    val onMenuClick: () -> Unit = {},
    val onToggleConnection: () -> Unit = {},
    val onRunConnectionTest: () -> Unit = {},
    val onAddProfile: () -> Unit = {},
    val onSelectProfile: (Long) -> Unit = {},
    val onEditProfile: (Long) -> Unit = {},
    val onOpenProfileMenu: (Long) -> Unit = {},
    val onCurrentConfigClick: () -> Unit = {},
)

@Immutable
data class DashboardUiTuning(
    val contentBottomPadding: Int = 36,
    val testButtonTopPadding: Int = 12,
    val rocketWidth: Int = DashboardRocketTokens.RocketWidth,
    val rocketHeight: Int = DashboardRocketTokens.RocketHeight,
    val flameWidth: Int = DashboardRocketTokens.FlameWidth,
    val flameHeight: Int = DashboardRocketTokens.FlameHeight,
    val leftFlameX: Int = DashboardRocketTokens.LeftFlameX,
    val rightFlameX: Int = DashboardRocketTokens.RightFlameX,
    val rocketY: Int = DashboardRocketTokens.RocketY,
    val flameY: Int = DashboardRocketTokens.FlameY,
    val rocketDebugOverlay: Boolean = false,
)

@Immutable
data class DashboardUiVisibility(
    val showMenu: Boolean = false,
    val showConnectionTest: Boolean = true,
    val showProfiles: Boolean = true,
    val showAddProfile: Boolean = true,
    val showProfileActions: Boolean = true,
    val addProfileEnabled: Boolean = true,
)

object DashboardRocketTokens {
    const val RocketWidth = 132
    const val RocketHeight = 228
    const val FlameWidth = 22
    const val FlameHeight = 75
    const val FlameMaxScale = 1.15f
    const val LeftFlameX = -10
    const val RightFlameX = 8
    const val RocketY = -28
    const val FlameY = 177
    const val RocketHorizontalBleed = 12
    const val RocketVerticalBleed = 28
    const val RocketBottomBleed = 0
}

@Immutable
data class DashboardUiLabels(
    val title: String,
    val system: String,
    val currentConfig: String,
    val upload: String,
    val download: String,
    val orbIdle: String,
    val connectAction: String,
    val connected: String,
    val disconnected: String,
    val connecting: String,
    val disconnecting: String,
    val tapConnect: String,
    val checkConnection: String,
    val checkingConnection: String = "ПРОВЕРКА...",
    val configurations: String,
    val add: String,
    val firstRunTitle: String,
    val firstRunBody: String,
    val firstRunAction: String,
    val latency: String,
    val status: String,
    val protocol: String,
    val menu: String = "Меню",
    val connectionError: String = "Ошибка подключения",
    val errorStatus: String = "ОШИБКА",
) {
    companion object {
        val Russian = DashboardUiLabels(
            title = "Панель управления",
            system = "СИСТЕМА · 01",
            currentConfig = "ТЕКУЩАЯ КОНФИГУРАЦИЯ",
            upload = "ОТПРАВКА",
            download = "ПОЛУЧЕНИЕ",
            orbIdle = "ПУСК",
            connectAction = "ПОДКЛЮЧИТЬСЯ",
            connected = "ПОДКЛЮЧЕНО",
            disconnected = "ОТКЛЮЧЕНО",
            connecting = "ПОДКЛЮЧЕНИЕ",
            disconnecting = "ОСТАНОВКА",
            tapConnect = "Нажмите для подключения",
            checkConnection = "ПРОВЕРИТЬ СОЕДИНЕНИЕ",
            configurations = "КОНФИГУРАЦИИ",
            add = "+ ДОБАВИТЬ",
            firstRunTitle = "НЕТ КОНФИГУРАЦИЙ",
            firstRunBody = "Импортируйте подписку, добавьте профиль вручную или откройте список конфигураций.",
            firstRunAction = "ОТКРЫТЬ НАСТРОЙКУ",
            latency = "ЗАДЕРЖКА",
            status = "СТАТУС",
            protocol = "ПРОТОКОЛ",
            connectionError = "Ошибка подключения",
            errorStatus = "ОШИБКА",
        )
    }
}

private typealias DashboardColors = YokhanPalette
private typealias DashboardTypography = YokhanTypography

@Composable
fun YokhanDashboardScreen(
    state: DashboardState,
    profiles: List<DashboardProfileUiItem>,
    labels: DashboardUiLabels,
    actions: DashboardUiActions,
    modifier: Modifier = Modifier,
    tuning: DashboardUiTuning = DashboardUiTuning(),
    visibility: DashboardUiVisibility = DashboardUiVisibility(),
    scrollToTopSignal: Int = 0,
    drawBackgroundEffects: Boolean = true,
    companionContent: (@Composable ColumnScope.(YokhanPalette, YokhanTypography) -> Unit)? = null,
) {
    val connected = state.connectionStatus == ConnectionStatus.Connected
    val scrollState = rememberScrollState()
    val themeSpaceActive = state.shouldAnimateSpace
    var starfieldMounted by remember { mutableStateOf(themeSpaceActive) }
    LaunchedEffect(scrollToTopSignal) {
        if (scrollToTopSignal > 0 && scrollState.value > 0) {
            scrollState.animateScrollTo(0, tween(520, easing = CssEaseOut))
        }
    }
    LaunchedEffect(themeSpaceActive) {
        if (themeSpaceActive) {
            starfieldMounted = true
        } else {
            delay(480)
            starfieldMounted = false
        }
    }
    val colors = yokhanPalette(spaceActive = themeSpaceActive)
    val animatedBgState = animateColorAsState(
        targetValue = colors.background,
        animationSpec = tween(420, easing = CssEase),
        label = "dashboard-background",
    )
    val spaceLayerAlphaState = animateFloatAsState(
        targetValue = if (themeSpaceActive) 1f else 0f,
        animationSpec = tween(420, easing = CssEase),
        label = "dashboard-space-layer",
    )
    val typography = dashboardTypography()

    Box(
        modifier = modifier
            .fillMaxSize()
            .drawBehind {
                if (drawBackgroundEffects) {
                    drawRect(animatedBgState.value)
                }
            },
    ) {
        if (drawBackgroundEffects) {
            YokhanStarfield(
                modifier = Modifier.fillMaxSize().graphicsLayer {
                    alpha = if (starfieldMounted) spaceLayerAlphaState.value else 0f
                },
                active = starfieldMounted,
            )
        }

        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top)),
            contentAlignment = Alignment.TopCenter,
        ) {
            val useCompanion = companionContent != null && maxWidth >= YokhanLayout.DesktopContentCompanionBreakpoint
            val headerMaxWidth = if (useCompanion) YokhanLayout.DesktopTotalMaxWidth else YokhanLayout.ReadableMaxWidth
            val sidePadding = if (useCompanion) 16.dp else 12.dp

            Column(
                modifier = Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = headerMaxWidth)
                        .padding(horizontal = sidePadding),
                ) {
                    DashboardToolbar(colors, labels, typography, actions, visibility)
                    DashboardTelemetryStrip(
                        latencyLabel = state.latencyLabel,
                        testRunning = state.isConnectionTestRunning,
                        protocolLabel = state.activeProfileProtocolLabel,
                        connectionStatus = state.connectionStatus,
                        colors = colors,
                        labels = labels,
                        typography = typography,
                    )
                }

                if (useCompanion) {
                    val companionScrollState = rememberScrollState()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = YokhanLayout.DesktopTotalMaxWidth)
                            .weight(1f)
                            .padding(horizontal = sidePadding),
                        horizontalArrangement = Arrangement.spacedBy(YokhanLayout.DesktopColumnGap),
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(0.47f)
                                .fillMaxHeight()
                                .verticalScroll(scrollState)
                                .padding(bottom = tuning.contentBottomPadding.dp),
                        ) {
                            LaunchPanel(state.connectionStatus, state.uploadLabel, state.downloadLabel, connected, themeSpaceActive, colors, labels, typography, actions, tuning)
                            Spacer(Modifier.height(44.dp))
                            ConnectionStatusRow(state.connectionStatus, state.timerLabel, state.errorMessage, connected, colors, labels, typography)
                            if (visibility.showConnectionTest) {
                                ConnectionTestButton(state.isConnectionTestRunning, state.canRunConnectionTest, colors, labels, typography, actions, tuning)
                            }
                            Spacer(Modifier.height(40.dp))
                        }

                        Column(
                            modifier = Modifier
                                .weight(0.53f)
                                .fillMaxHeight()
                                .verticalScroll(companionScrollState)
                                .padding(top = 6.dp, bottom = tuning.contentBottomPadding.dp),
                            verticalArrangement = Arrangement.spacedBy(YokhanSpacing.SectionGap),
                        ) {
                            if (visibility.showProfiles) {
                                ProfilesCard(profiles, colors, labels, typography, actions, visibility)
                            }
                            companionContent?.invoke(this, colors, typography)
                            Spacer(Modifier.height(40.dp))
                        }
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = YokhanLayout.ReadableMaxWidth)
                            .weight(1f)
                            .verticalScroll(scrollState)
                            .padding(start = 12.dp, end = 12.dp, bottom = tuning.contentBottomPadding.dp),
                    ) {
                        CurrentConfigCard(
                            profileName = state.activeProfileName,
                            profileSubtitle = state.activeProfileSubtitle,
                            connectionStatus = state.connectionStatus,
                            colors = colors,
                            labels = labels,
                            typography = typography,
                            onClick = actions.onCurrentConfigClick,
                        )
                        LaunchPanel(state.connectionStatus, state.uploadLabel, state.downloadLabel, connected, themeSpaceActive, colors, labels, typography, actions, tuning)
                        ConnectionStatusRow(state.connectionStatus, state.timerLabel, state.errorMessage, connected, colors, labels, typography)
                        if (visibility.showConnectionTest) {
                            ConnectionTestButton(state.isConnectionTestRunning, state.canRunConnectionTest, colors, labels, typography, actions, tuning)
                        }
                        if (visibility.showProfiles) {
                            ProfilesCard(profiles, colors, labels, typography, actions, visibility)
                        }
                        Spacer(Modifier.height(40.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun dashboardTypography(): DashboardTypography {
    return yokhanTypography()
}

@Composable
private fun DashboardToolbar(
    colors: DashboardColors,
    labels: DashboardUiLabels,
    typography: DashboardTypography,
    actions: DashboardUiActions,
    visibility: DashboardUiVisibility,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(YokhanSpacing.TopBarHeight),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (visibility.showMenu) {
            Box(
                modifier = Modifier
                    .size(width = 36.dp, height = 34.dp)
                    .testTag("dashboard.menu")
                    .clip(RoundedCornerShape(YokhanRadius.Small))
                    .clickable(role = Role.Button, onClick = actions.onMenuClick),
                contentAlignment = Alignment.CenterStart,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    repeat(3) {
                        Box(
                            modifier = Modifier
                                .width(22.dp)
                                .height(2.dp)
                                .clip(RoundedCornerShape(YokhanRadius.Tiny))
                                .background(colors.primary.copy(alpha = 0.74f)),
                        )
                    }
                }
            }
        }
        Text(
            text = labels.title,
            color = colors.primary,
            fontFamily = typography.text,
            fontSize = 18.sp,
            fontWeight = FontWeight.Medium,
            letterSpacing = (-0.2).sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = labels.system,
                color = colors.secondary,
                fontFamily = typography.mono,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                lineHeight = 12.sp,
            )
            Box(
                Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(colors.accent),
            )
        }
    }
}

@Composable
private fun CurrentConfigCard(
    profileName: String,
    profileSubtitle: String,
    connectionStatus: ConnectionStatus,
    colors: DashboardColors,
    labels: DashboardUiLabels,
    typography: DashboardTypography,
    onClick: () -> Unit = {},
) {
    val cardShape = RoundedCornerShape(YokhanRadius.Card)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(colors.surface)
            .border(YokhanStroke.Thin, colors.border, cardShape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            SectionLabel(
                text = labels.currentConfig,
                colors = colors,
                typography = typography,
                fontSize = 10,
            )
            Text(
                text = profileName,
                color = colors.primary,
                fontFamily = typography.text,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 4.dp),
            )
            Text(
                text = profileSubtitle,
                color = colors.secondary,
                fontFamily = typography.mono,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        SignalBox(connectionStatus, colors)
    }
}

@Composable
private fun LaunchPanel(
    connectionStatus: ConnectionStatus,
    uploadLabel: String,
    downloadLabel: String,
    connected: Boolean,
    running: Boolean,
    colors: DashboardColors,
    labels: DashboardUiLabels,
    typography: DashboardTypography,
    actions: DashboardUiActions,
    tuning: DashboardUiTuning,
) {
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 20.dp)
            .graphicsLayer { clip = false }
            .zIndex(2f),
    ) {
        val stacked = maxWidth < YokhanLayout.CompactBreakpoint
        val compactSideWidth = if (maxWidth < 392.dp && !stacked) 68.dp else 80.dp
        if (stacked) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .graphicsLayer { clip = false },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OrbScene(connectionStatus, connected, running, colors, labels, typography, actions.onToggleConnection, tuning)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SpeedPanel(labels.upload, uploadLabel, ICON_UPLOAD, connected, colors, typography, false, width = 120.dp)
                    SpeedPanel(labels.download, downloadLabel, ICON_DOWNLOAD, connected, colors, typography, true, width = 120.dp)
                }
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .graphicsLayer { clip = false },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                SpeedPanel(labels.upload, uploadLabel, ICON_UPLOAD, connected, colors, typography, false, width = compactSideWidth)
                OrbScene(connectionStatus, connected, running, colors, labels, typography, actions.onToggleConnection, tuning)
                SpeedPanel(labels.download, downloadLabel, ICON_DOWNLOAD, connected, colors, typography, true, width = compactSideWidth)
            }
        }
    }
}

@Composable
private fun SpeedPanel(
    label: String,
    value: String,
    arrow: String,
    active: Boolean,
    colors: DashboardColors,
    typography: DashboardTypography,
    alignEnd: Boolean,
    width: androidx.compose.ui.unit.Dp = 80.dp,
) {
    Column(
        modifier = Modifier.width(width),
        horizontalAlignment = if (alignEnd) Alignment.End else Alignment.Start,
    ) {
        Text(
            text = label,
            color = colors.tertiary,
            fontFamily = typography.mono,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.8.sp,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
        Row(
            modifier = Modifier.padding(top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = value,
                color = colors.primary,
                fontFamily = typography.mono,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Text(
                text = arrow,
                color = if (active) colors.accent else colors.secondary.copy(alpha = 0.55f),
                fontFamily = typography.mono,
                fontSize = 12.sp,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.padding(start = 4.dp),
            )
        }
        WaveLine(
            active = active,
            colors = colors,
            modifier = Modifier
                .padding(top = 4.dp)
                .width(56.dp)
                .height(8.dp),
        )
    }
}

@Composable
private fun OrbScene(
    connectionStatus: ConnectionStatus,
    connected: Boolean,
    running: Boolean,
    colors: DashboardColors,
    labels: DashboardUiLabels,
    typography: DashboardTypography,
    onClick: () -> Unit,
    tuning: DashboardUiTuning,
) {
    val rocketRunning = connectionStatus == ConnectionStatus.Connecting ||
        connectionStatus == ConnectionStatus.Connected ||
        connectionStatus == ConnectionStatus.Disconnecting
    val haptics = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        targetValue = if (pressed) 0.965f else 1f,
        animationSpec = tween(110),
        label = "orb-press-scale",
    )
    val ringScale = rememberDashboardPulse(
        active = connected,
        initialValue = 1f,
        targetValue = 1.04f,
        durationMillis = 1600,
        label = "ring-scale",
    )
    val flameScale = rememberDashboardPulse(
        active = rocketRunning,
        initialValue = 1f,
        targetValue = 1.15f,
        durationMillis = 420,
        label = "flame-scale",
    )

    val orbStatusDisplay = resolveTelemetryStatusDisplay(connectionStatus, labels)
    var userYawOffset by remember { mutableFloatStateOf(0f) }
    var userPitchOffset by remember { mutableFloatStateOf(0f) }
    val orbActionDescription = when (connectionStatus) {
        ConnectionStatus.Connected -> "Отключить VPN"
        ConnectionStatus.Connecting -> labels.connecting
        ConnectionStatus.Disconnecting -> labels.disconnecting
        ConnectionStatus.Disconnected,
        ConnectionStatus.Error,
        -> labels.connectAction
    }

    Box(
        modifier = Modifier
            .size(192.dp)
            .graphicsLayer {
                clip = false
                scaleX = pressScale
                scaleY = pressScale
            }
            .semantics {
                contentDescription = orbActionDescription
                stateDescription = orbStatusDisplay.text
            }
            .pointerInput(rocketRunning) {
                if (!rocketRunning) {
                    userYawOffset = 0f
                    userPitchOffset = 0f
                    return@pointerInput
                }
                detectDragGestures(
                    onDragEnd = {
                        userYawOffset = 0f
                        userPitchOffset = 0f
                    },
                    onDragCancel = {
                        userYawOffset = 0f
                        userPitchOffset = 0f
                    },
                ) { change, dragAmount ->
                    change.consume()
                    userYawOffset = (userYawOffset + dragAmount.x * 0.35f).coerceIn(-48f, 48f)
                    userPitchOffset = (userPitchOffset + dragAmount.y * 0.25f).coerceIn(-28f, 28f)
                }
            }
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    onClick()
                },
            )
            .testTag("dashboard.toggle"),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .matchParentSize()
                .clip(CircleShape)
                .background(Brush.radialGradient(listOf(colors.orbCenter, colors.background)))
        )
        Canvas(Modifier.size(176.dp).graphicsLayer {
            scaleX = ringScale.value
            scaleY = ringScale.value
        }) {
            drawCircle(
                color = colors.accent.copy(alpha = if (connected) 0.35f else 0.18f),
                style = Stroke(width = 1.dp.toPx())
            )
        }
        OrbMarks(connected = connected, colors = colors, modifier = Modifier.size(192.dp))
        if (!running) {
            Text(
                text = labels.orbIdle,
                color = colors.secondary,
                fontFamily = typography.mono,
                fontSize = 12.sp,
                letterSpacing = 1.2.sp,
            )
        }
        DashboardRocket(
            connectionStatus = connectionStatus,
            flameScale = flameScale,
            tuning = tuning,
            userYawOffsetDeg = userYawOffset,
            userPitchOffsetDeg = userPitchOffset,
        )
    }
}

internal enum class DashboardStatusTone {
    Connected,
    Neutral,
    InProgress,
    Error,
}

internal data class DashboardStatusDisplay(
    val text: String,
    val tone: DashboardStatusTone,
)

internal fun resolveConnectionStatusRowDisplay(
    status: ConnectionStatus,
    labels: DashboardUiLabels,
): DashboardStatusDisplay = when (status) {
    ConnectionStatus.Connected -> DashboardStatusDisplay(labels.connected, DashboardStatusTone.Connected)
    ConnectionStatus.Connecting -> DashboardStatusDisplay(labels.connecting, DashboardStatusTone.InProgress)
    ConnectionStatus.Disconnecting -> DashboardStatusDisplay(labels.disconnecting, DashboardStatusTone.InProgress)
    ConnectionStatus.Disconnected -> DashboardStatusDisplay(labels.tapConnect, DashboardStatusTone.Neutral)
    ConnectionStatus.Error -> DashboardStatusDisplay(labels.connectionError, DashboardStatusTone.Error)
}

internal fun resolveTelemetryStatusDisplay(
    status: ConnectionStatus,
    labels: DashboardUiLabels,
): DashboardStatusDisplay = when (status) {
    ConnectionStatus.Connected -> DashboardStatusDisplay(labels.connected, DashboardStatusTone.Connected)
    ConnectionStatus.Connecting -> DashboardStatusDisplay(labels.connecting, DashboardStatusTone.InProgress)
    ConnectionStatus.Disconnecting -> DashboardStatusDisplay(labels.disconnecting, DashboardStatusTone.InProgress)
    ConnectionStatus.Disconnected -> DashboardStatusDisplay(labels.disconnected, DashboardStatusTone.Neutral)
    ConnectionStatus.Error -> DashboardStatusDisplay(labels.errorStatus, DashboardStatusTone.Error)
}

internal fun resolveVisibleConnectionError(
    status: ConnectionStatus,
    errorMessage: String?,
): String? = if (status != ConnectionStatus.Connected) {
    errorMessage?.trim()?.takeIf { it.isNotEmpty() }
} else {
    null
}

internal fun canRequestConnectionTest(
    canRunTest: Boolean,
    testRunning: Boolean,
): Boolean = canRunTest && !testRunning

@Composable
private fun rememberDashboardPulse(
    active: Boolean,
    initialValue: Float,
    targetValue: Float,
    durationMillis: Int,
    label: String,
): State<Float> {
    val transition = rememberInfiniteTransition(label = "$label-transition")
    val idleState = remember(initialValue) { mutableStateOf(initialValue) }
    return if (active) {
        transition.animateFloat(
            initialValue = initialValue,
            targetValue = targetValue,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis, easing = CssEaseInOut),
                repeatMode = RepeatMode.Reverse,
            ),
            label = label,
        )
    } else {
        idleState
    }
}

@Composable
private fun ConnectionStatusRow(
    connectionStatus: ConnectionStatus,
    timerLabel: String,
    errorMessage: String?,
    connected: Boolean,
    colors: DashboardColors,
    labels: DashboardUiLabels,
    typography: DashboardTypography,
) {
    val display = resolveConnectionStatusRowDisplay(connectionStatus, labels)
    val visibleError = resolveVisibleConnectionError(connectionStatus, errorMessage)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 12.dp, bottom = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (connected) {
                Text(
                    text = display.text,
                    color = colors.primary,
                    fontFamily = typography.mono,
                    fontSize = 12.sp,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = timerLabel,
                    color = colors.primary,
                    fontFamily = typography.mono,
                    fontSize = 12.sp,
                )
            } else {
                val statusColor = when (display.tone) {
                    DashboardStatusTone.Error -> colors.danger
                    DashboardStatusTone.InProgress -> colors.secondary
                    DashboardStatusTone.Connected -> colors.primary
                    DashboardStatusTone.Neutral -> colors.tertiary
                }
                Text(
                    text = display.text,
                    color = statusColor,
                    fontFamily = typography.mono,
                    fontSize = 12.sp,
                    fontWeight = if (display.tone == DashboardStatusTone.Error) FontWeight.SemiBold else FontWeight.Normal,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("dashboard.status.text"),
                )
            }
        }
        if (visibleError != null) {
            Text(
                text = visibleError,
                color = colors.danger,
                fontFamily = typography.text,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                textAlign = TextAlign.Center,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp, start = 8.dp, end = 8.dp)
                    .testTag("dashboard.status.error"),
            )
        }
    }
}

@Composable
private fun ConnectionTestButton(
    testRunning: Boolean,
    canRunTest: Boolean,
    colors: DashboardColors,
    labels: DashboardUiLabels,
    typography: DashboardTypography,
    actions: DashboardUiActions,
    tuning: DashboardUiTuning,
) {
    val canRequestTest = canRequestConnectionTest(canRunTest = canRunTest, testRunning = testRunning)
    val foreground = when {
        testRunning -> colors.accent
        canRunTest -> colors.secondary
        else -> colors.secondary.copy(alpha = 0.62f)
    }
    val animatedForeground by animateColorAsState(
        targetValue = foreground,
        animationSpec = tween(220, easing = CssEase),
        label = "connection-test-foreground",
    )
    val borderColor by animateColorAsState(
        targetValue = if (testRunning) {
            colors.accent.copy(alpha = 0.62f)
        } else {
            colors.border
        },
        animationSpec = tween(220, easing = CssEase),
        label = "connection-test-border",
    )
    val pulse = rememberDashboardPulse(
        active = testRunning,
        initialValue = 0.72f,
        targetValue = 1f,
        durationMillis = 620,
        label = "connection-test-dot",
    )
    Box(
        modifier = Modifier
            .padding(top = tuning.testButtonTopPadding.dp)
            .fillMaxWidth(),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .shadow(if (testRunning) 5.dp else if (canRunTest) 2.dp else 0.dp, RoundedCornerShape(YokhanRadius.Control), clip = false)
                .heightIn(min = YokhanSpacing.ControlMinHeight)
                .clip(RoundedCornerShape(YokhanRadius.Control))
                .background(colors.surface)
                .border(YokhanStroke.Thin, borderColor, RoundedCornerShape(YokhanRadius.Control))
                .clickable(enabled = canRequestTest, role = Role.Button, onClick = actions.onRunConnectionTest)
                .testTag("dashboard.connection_test")
                .padding(horizontal = 17.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(14.dp)
                    .border(1.dp, animatedForeground, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier
                        .size(if (testRunning) 5.dp else 3.dp)
                        .graphicsLayer {
                            scaleX = pulse.value
                            scaleY = pulse.value
                        }
                        .clip(CircleShape)
                        .background(animatedForeground)
                )
            }
            Text(
                text = if (testRunning) labels.checkingConnection else labels.checkConnection,
                color = animatedForeground,
                fontFamily = typography.text,
                fontSize = 10.sp,
                lineHeight = 10.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.55.sp,
                maxLines = 1,
                modifier = Modifier.padding(start = 8.dp),
            )
        }
    }
}

@Composable
private fun ProfilesCard(
    profiles: List<DashboardProfileUiItem>,
    colors: DashboardColors,
    labels: DashboardUiLabels,
    typography: DashboardTypography,
    actions: DashboardUiActions,
    visibility: DashboardUiVisibility,
) {
    val cardShape = RoundedCornerShape(YokhanRadius.Card)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 16.dp)
            .clip(cardShape)
            .background(colors.surface)
            .border(YokhanStroke.Thin, colors.border, cardShape)
            .padding(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel(
                text = labels.configurations,
                colors = colors,
                typography = typography,
                fontSize = 12,
                modifier = Modifier.weight(1f),
            )
            if (visibility.showAddProfile) {
                Box(
                    modifier = Modifier
                        .heightIn(min = YokhanSpacing.ControlMinHeight)
                        .clip(RoundedCornerShape(YokhanRadius.Small))
                        .clickable(
                            enabled = visibility.addProfileEnabled,
                            role = Role.Button,
                            onClick = actions.onAddProfile,
                        )
                        .padding(horizontal = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = labels.add,
                        color = colors.accent.copy(alpha = if (visibility.addProfileEnabled) 1f else 0.55f),
                        fontFamily = typography.mono,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
        if (profiles.isEmpty()) {
            FirstRunCard(labels, colors, typography, actions, visibility)
            return@Column
        }
        profiles.forEachIndexed { index, item ->
            ProfileRow(item, index != 0, colors, typography, actions, visibility)
        }
    }
}

@Composable
private fun FirstRunCard(
    labels: DashboardUiLabels,
    colors: DashboardColors,
    typography: DashboardTypography,
    actions: DashboardUiActions,
    visibility: DashboardUiVisibility,
) {
    val shape = RoundedCornerShape(YokhanRadius.Control)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 14.dp)
            .clip(shape)
            .background(colors.surfaceRaised)
            .border(YokhanStroke.Thin, colors.border, shape)
            .clickable(
                enabled = visibility.showAddProfile && visibility.addProfileEnabled,
                role = Role.Button,
                onClick = actions.onAddProfile,
            )
            .alpha(if (visibility.addProfileEnabled) 1f else 0.72f)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = labels.firstRunTitle,
            color = colors.primary,
            fontFamily = typography.mono,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.sp,
        )
        Text(
            text = labels.firstRunBody,
            color = colors.secondary,
            fontFamily = typography.text,
            fontSize = 12.sp,
            lineHeight = 16.sp,
        )
        Text(
            text = labels.firstRunAction,
            color = colors.accent,
            fontFamily = typography.mono,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
        )
        if (!visibility.addProfileEnabled) {
            val pulseAlpha = rememberDashboardPulse(
                active = true,
                initialValue = 0.25f,
                targetValue = 0.9f,
                durationMillis = 650,
                label = "first-run-busy",
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.5.dp)
                    .clip(RoundedCornerShape(YokhanRadius.Pill))
                    .graphicsLayer { alpha = pulseAlpha.value }
                    .background(colors.accent),
            )
        }
    }
}

@Composable
private fun ProfileRow(
    item: DashboardProfileUiItem,
    showDivider: Boolean,
    colors: DashboardColors,
    typography: DashboardTypography,
    actions: DashboardUiActions,
    visibility: DashboardUiVisibility,
) {
    Column {
        if (showDivider) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(colors.divider)
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { actions.onSelectProfile(item.id) }
                .testTag("dashboard.profile.${item.id}")
                .padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .width(2.dp)
                    .height(42.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(if (item.isActive) colors.accent else Color.Transparent)
            )
            Column(
                modifier = Modifier
                    .padding(start = 12.dp)
                    .weight(1f),
            ) {
                Text(
                    text = item.name,
                    color = colors.primary,
                    fontFamily = typography.mono,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = item.protocol,
                    color = colors.tertiary,
                    fontFamily = typography.mono,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            if (visibility.showProfileActions) {
                Box(
                    modifier = Modifier
                        .sizeIn(minWidth = YokhanSpacing.ControlMinHeight, minHeight = YokhanSpacing.ControlMinHeight)
                        .clip(RoundedCornerShape(YokhanRadius.Small))
                        .semantics { contentDescription = "Редактировать профиль" }
                        .clickable(role = Role.Button) { actions.onEditProfile(item.id) }
                        .testTag("dashboard.profile.edit.${item.id}"),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = ICON_EDIT,
                        color = colors.secondary,
                        fontSize = 20.sp,
                    )
                }
                Box(
                    modifier = Modifier
                        .sizeIn(minWidth = YokhanSpacing.ControlMinHeight, minHeight = YokhanSpacing.ControlMinHeight)
                        .clip(RoundedCornerShape(YokhanRadius.Small))
                        .semantics { contentDescription = "Меню профиля" }
                        .clickable(role = Role.Button) { actions.onOpenProfileMenu(item.id) }
                        .testTag("dashboard.profile.more.${item.id}"),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = ICON_MORE,
                        color = colors.secondary,
                        fontSize = 22.sp,
                    )
                }
            }
        }
    }
}

@Composable
private fun DashboardTelemetryStrip(
    latencyLabel: String,
    testRunning: Boolean,
    protocolLabel: String,
    connectionStatus: ConnectionStatus,
    colors: DashboardColors,
    labels: DashboardUiLabels,
    typography: DashboardTypography,
    modifier: Modifier = Modifier,
) {
    val stripShape = RoundedCornerShape(YokhanRadius.Card)
    val statusDisplay = resolveTelemetryStatusDisplay(connectionStatus, labels)
    val statusTextColor = when (statusDisplay.tone) {
        DashboardStatusTone.Connected -> colors.success
        DashboardStatusTone.InProgress -> colors.primary
        DashboardStatusTone.Neutral -> colors.secondary
        DashboardStatusTone.Error -> colors.danger
    }
    val statusIconColor = when (statusDisplay.tone) {
        DashboardStatusTone.Connected -> colors.success
        DashboardStatusTone.InProgress -> colors.accent
        DashboardStatusTone.Neutral -> colors.tertiary
        DashboardStatusTone.Error -> colors.danger
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(bottom = 10.dp)
            .clip(stripShape)
            .background(colors.surface)
            .border(YokhanStroke.Thin, colors.border, stripShape),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color.Transparent)
                .padding(start = 4.dp, end = 4.dp, top = 9.dp, bottom = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StatsSegment(ICON_LATENCY, if (testRunning) "..." else latencyLabel, labels.latency, colors, typography)
            StatsDivider(colors)
            StatsSegment(
                ICON_STATUS,
                statusDisplay.text,
                labels.status,
                colors.copy(primary = statusTextColor),
                typography,
                iconColor = statusIconColor,
            )
            StatsDivider(colors)
            StatsSegment(ICON_PROTOCOL, protocolLabel, labels.protocol, colors, typography)
        }
    }
}

@Composable
private fun RowScope.StatsSegment(
    icon: String,
    value: String,
    label: String,
    colors: DashboardColors,
    typography: DashboardTypography,
    iconColor: Color = colors.tertiary,
) {
    Column(
        modifier = Modifier
            .padding(horizontal = 6.dp)
            .weight(1f),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = icon,
                color = iconColor,
                fontFamily = typography.mono,
                fontSize = 12.sp,
                lineHeight = 12.sp,
                maxLines = 1,
                softWrap = false,
            )
            Text(
                text = value,
                color = colors.primary,
                fontFamily = typography.mono,
                fontSize = 10.sp,
                lineHeight = 12.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 4.dp),
            )
        }
        Text(
            text = label,
            color = colors.tertiary,
            fontFamily = typography.mono,
            fontSize = 10.sp,
            lineHeight = 12.sp,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun StatsDivider(colors: DashboardColors) {
    Box(Modifier.width(1.dp).height(34.dp).background(colors.divider))
}

@Composable
private fun SectionLabel(
    text: String,
    colors: DashboardColors,
    typography: DashboardTypography,
    fontSize: Int,
    modifier: Modifier = Modifier,
) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .offset(y = (-0.5f).dp)
                .size(6.dp)
                .clip(RoundedCornerShape(1.dp))
                .background(colors.tertiary)
        )
        Text(
            text = text,
            color = colors.tertiary,
            fontFamily = typography.mono,
            fontSize = fontSize.sp,
            lineHeight = fontSize.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.6.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 4.dp),
        )
    }
}

internal enum class SignalDotTone {
    Muted,
    Active,
    Error,
}

internal data class SignalIndicatorSpec(
    val litBars: Int,
    val pulsing: Boolean,
    val dotTone: SignalDotTone,
)

internal fun resolveSignalIndicator(status: ConnectionStatus): SignalIndicatorSpec = when (status) {
    ConnectionStatus.Connected -> SignalIndicatorSpec(litBars = 4, pulsing = false, dotTone = SignalDotTone.Active)
    ConnectionStatus.Connecting -> SignalIndicatorSpec(litBars = 2, pulsing = true, dotTone = SignalDotTone.Active)
    ConnectionStatus.Disconnecting -> SignalIndicatorSpec(litBars = 1, pulsing = true, dotTone = SignalDotTone.Active)
    ConnectionStatus.Disconnected -> SignalIndicatorSpec(litBars = 0, pulsing = false, dotTone = SignalDotTone.Muted)
    ConnectionStatus.Error -> SignalIndicatorSpec(litBars = 0, pulsing = false, dotTone = SignalDotTone.Error)
}

@Composable
private fun SignalBox(
    connectionStatus: ConnectionStatus,
    colors: DashboardColors,
) {
    val spec = resolveSignalIndicator(connectionStatus)
    val pulse = rememberDashboardPulse(
        active = spec.pulsing,
        initialValue = 0.35f,
        targetValue = 1f,
        durationMillis = 680,
        label = "signal-box-pulse",
    )
    val dotColor = when (spec.dotTone) {
        SignalDotTone.Active -> colors.accent
        SignalDotTone.Error -> colors.danger.copy(alpha = 0.65f)
        SignalDotTone.Muted -> colors.tertiary.copy(alpha = 0.45f)
    }
    Box(
        modifier = Modifier
            .size(44.dp)
            .border(1.dp, colors.border, RoundedCornerShape(12.dp)),
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf(7.dp, 11.dp, 16.dp, 8.dp).forEachIndexed { index, height ->
                val isLit = index < spec.litBars
                Box(
                    Modifier
                        .width(4.dp)
                        .height(height)
                        .graphicsLayer {
                            alpha = when {
                                !isLit -> 0.16f
                                spec.pulsing -> pulse.value
                                else -> 1f
                            }
                        }
                        .background(colors.primary)
                )
            }
        }
        Box(
            Modifier
                .align(Alignment.TopEnd)
                .padding(top = 5.dp, end = 5.dp)
                .size(5.dp)
                .graphicsLayer {
                    alpha = if (spec.pulsing) pulse.value else 1f
                }
                .clip(CircleShape)
                .background(dotColor)
        )
    }
}

@Composable
private fun WaveLine(active: Boolean, colors: DashboardColors, modifier: Modifier = Modifier) {
    val lineAlpha = if (active) 0.72f else 0.16f
    val transition = rememberInfiniteTransition(label = "wave-line")
    val idlePhase = remember { mutableStateOf(0f) }
    val phaseState = if (active) {
        transition.animateFloat(
            initialValue = 0f,
            targetValue = (kotlin.math.PI * 2.0).toFloat(),
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1600, easing = androidx.compose.animation.core.LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "wave-phase",
        )
    } else {
        idlePhase
    }
    Canvas(modifier) {
        val phase = phaseState.value.toDouble()
        val steps = 24
        val amplitude = if (active) size.height * 0.34f else size.height * 0.22f
        val centerY = size.height * 0.5f
        val stepWidth = size.width / steps
        var prevX = 0f
        var prevY = centerY - kotlin.math.sin(phase).toFloat() * amplitude
        for (i in 1..steps) {
            val x = i * stepWidth
            val theta = (i.toDouble() / steps) * (kotlin.math.PI * 6.0) + phase
            val y = centerY - kotlin.math.sin(theta).toFloat() * amplitude
            drawLine(
                color = colors.accent.copy(alpha = lineAlpha),
                start = Offset(prevX, prevY),
                end = Offset(x, y),
                strokeWidth = 1.2.dp.toPx(),
                cap = StrokeCap.Round,
            )
            prevX = x
            prevY = y
        }
    }
}

@Composable
private fun OrbMarks(connected: Boolean, colors: DashboardColors, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val radius = size.minDimension * 0.47f
        val center = Offset(size.width / 2f, size.height / 2f)
        repeat(12) { index ->
            val angle = Math.toRadians((index * 30 - 90).toDouble())
            drawCircle(
                color = (if (connected) colors.accent else colors.tertiary).copy(alpha = 0.45f),
                radius = if (index % 2 == 0) 1.5.dp.toPx() else 1.25.dp.toPx(),
                center = Offset(
                    center.x + kotlin.math.cos(angle).toFloat() * radius,
                    center.y + kotlin.math.sin(angle).toFloat() * radius,
                )
            )
        }
    }
}

internal fun shouldResetRocketForLaunch(
    currentYOffset: Float,
    currentAlpha: Float,
): Boolean = currentYOffset < 0f || currentAlpha < 0.05f

internal fun rocketSceneHeight(
    rocketHeight: Int = DashboardRocketTokens.RocketHeight,
    verticalBleed: Int = DashboardRocketTokens.RocketVerticalBleed,
    bottomBleed: Int = DashboardRocketTokens.RocketBottomBleed,
): Int = rocketHeight + verticalBleed * 2 + bottomBleed

@Composable
private fun DashboardRocket(
    connectionStatus: ConnectionStatus,
    flameScale: State<Float>,
    tuning: DashboardUiTuning,
    userYawOffsetDeg: Float = 0f,
    userPitchOffsetDeg: Float = 0f,
) {
    val initiallyVisible = connectionStatus == ConnectionStatus.Connecting ||
        connectionStatus == ConnectionStatus.Connected ||
        connectionStatus == ConnectionStatus.Disconnecting
    var visible by remember { mutableStateOf(initiallyVisible) }
    val yOffset = remember { Animatable(if (initiallyVisible) 0f else 1.15f) }
    val alpha = remember { Animatable(if (initiallyVisible) 1f else 0f) }
    val rocketHorizontalBleed = DashboardRocketTokens.RocketHorizontalBleed
    val rocketVerticalBleed = DashboardRocketTokens.RocketVerticalBleed
    val rocketBottomBleed = DashboardRocketTokens.RocketBottomBleed
    val sceneOffsetCompensation = rocketBottomBleed / 2f
    val rocketLeft = rocketHorizontalBleed
    val rocketTop = rocketVerticalBleed + tuning.rocketY
    val rocketCenterX = rocketLeft + tuning.rocketWidth / 2
    val leftFlameLeft = rocketCenterX + tuning.leftFlameX - tuning.flameWidth / 2
    val rightFlameLeft = rocketCenterX + tuning.rightFlameX - tuning.flameWidth / 2
    val flameMaxScaleX = 1f + (DashboardRocketTokens.FlameMaxScale - 1f) * 0.4f
    val flameMaxDrawWidth = tuning.flameWidth * flameMaxScaleX
    val flameMaxDrawHeight = tuning.flameHeight * DashboardRocketTokens.FlameMaxScale
    val flameMaxDrawOffsetX = (flameMaxDrawWidth - tuning.flameWidth) / 2f
    val sceneHeight = rocketSceneHeight(tuning.rocketHeight, rocketVerticalBleed, rocketBottomBleed)
    val sceneWidth = tuning.rocketWidth + rocketHorizontalBleed * 2
    val rocketPainter = painterResource(Res.drawable.ic_dashboard_spaceship)
    val flamePainter = painterResource(Res.drawable.ic_dashboard_spaceship_flame)

    LaunchedEffect(connectionStatus) {
        val shouldDock = connectionStatus == ConnectionStatus.Connecting ||
            connectionStatus == ConnectionStatus.Connected
        if (shouldDock) {
            visible = true
            if (shouldResetRocketForLaunch(yOffset.value, alpha.value)) {
                alpha.snapTo(0f)
                yOffset.snapTo(1.15f)
            }
            coroutineScope {
                launch {
                    if (alpha.value < 0.05f && yOffset.value > 0.5f) {
                        delay(120)
                    }
                    alpha.animateTo(1f, tween(260, easing = CssEaseOut))
                }
                launch { yOffset.animateTo(0f, tween(700, easing = RocketLaunchEasing)) }
            }
        } else if (visible) {
            coroutineScope {
                launch { yOffset.animateTo(-1.55f, tween(1350, easing = RocketDisconnectEasing)) }
                launch {
                    delay(1260)
                    alpha.animateTo(0f, tween(180, easing = CssEaseIn))
                }
            }
            visible = false
            yOffset.snapTo(1.15f)
            alpha.snapTo(0f)
        }
    }

    if (!visible) return

    Box(
        contentAlignment = Alignment.TopStart,
        modifier = Modifier
            .size(width = sceneWidth.dp, height = sceneHeight.dp)
            .graphicsLayer {
                // Frame updates only change the layer, not composition or layout.
                translationY = (((tuning.rocketHeight + rocketVerticalBleed) * yOffset.value) + sceneOffsetCompensation).dp.toPx()
                this.alpha = alpha.value
                clip = false
            },
    ) {
        GatesShuttle3DView(
            connectionStatus = connectionStatus,
            flamePulse = flameScale,
            userYawOffsetDeg = userYawOffsetDeg,
            userPitchOffsetDeg = userPitchOffsetDeg,
            modifier = Modifier
                .align(Alignment.Center)
                .requiredSize(width = 240.dp, height = 316.dp)
                .offset(y = 14.dp),
            fallbackContent = {
                Image(
                    painter = rocketPainter,
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .offset(x = rocketLeft.dp, y = rocketTop.dp)
                        .size(width = tuning.rocketWidth.dp, height = tuning.rocketHeight.dp),
                )
                Box(
                    modifier = Modifier
                        .offset(x = (leftFlameLeft - flameMaxDrawOffsetX).dp, y = (rocketTop + tuning.flameY).dp)
                        .size(width = flameMaxDrawWidth.dp, height = flameMaxDrawHeight.dp)
                        .graphicsLayer { clip = false },
                ) {
                    Image(
                        painter = flamePainter,
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .offset(x = flameMaxDrawOffsetX.dp)
                            .size(width = tuning.flameWidth.dp, height = tuning.flameHeight.dp)
                            .graphicsLayer {
                                scaleY = flameScale.value
                                scaleX = 1f + (flameScale.value - 1f) * 0.4f
                                transformOrigin = TransformOrigin(0.5f, 0f)
                                clip = false
                            },
                    )
                }
                Box(
                    modifier = Modifier
                        .offset(x = (rightFlameLeft - flameMaxDrawOffsetX).dp, y = (rocketTop + tuning.flameY).dp)
                        .size(width = flameMaxDrawWidth.dp, height = flameMaxDrawHeight.dp)
                        .graphicsLayer { clip = false },
                ) {
                    Image(
                        painter = flamePainter,
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .offset(x = flameMaxDrawOffsetX.dp)
                            .size(width = tuning.flameWidth.dp, height = tuning.flameHeight.dp)
                            .graphicsLayer {
                                scaleY = flameScale.value
                                scaleX = 1f + (flameScale.value - 1f) * 0.4f
                                transformOrigin = TransformOrigin(0.5f, 0f)
                                clip = false
                            },
                    )
                }
            },
        )
        if (tuning.rocketDebugOverlay) {
            Canvas(Modifier.matchParentSize()) {
                val flameDrawWidth = tuning.flameWidth * (1f + (flameScale.value - 1f) * 0.4f)
                val flameDrawHeight = tuning.flameHeight * flameScale.value
                val flameDrawOffsetX = (flameDrawWidth - tuning.flameWidth) / 2f
                val stroke = 1.dp.toPx()
                val rocketTopLeft = Offset(rocketLeft.dp.toPx(), rocketTop.dp.toPx())
                val rocketSize = Size(tuning.rocketWidth.dp.toPx(), tuning.rocketHeight.dp.toPx())
                val leftFlameTopLeft = Offset(leftFlameLeft.dp.toPx(), (rocketTop + tuning.flameY).dp.toPx())
                val rightFlameTopLeft = Offset(rightFlameLeft.dp.toPx(), (rocketTop + tuning.flameY).dp.toPx())
                val flameSize = Size(flameDrawWidth.dp.toPx(), flameDrawHeight.dp.toPx())
                drawRect(
                    color = Color.Cyan.copy(alpha = 0.72f),
                    topLeft = rocketTopLeft,
                    size = rocketSize,
                    style = Stroke(stroke),
                )
                drawRect(
                    color = Color(0xFFFF7A1A).copy(alpha = 0.82f),
                    topLeft = leftFlameTopLeft - Offset(flameDrawOffsetX.dp.toPx(), 0f),
                    size = flameSize,
                    style = Stroke(stroke),
                )
                drawRect(
                    color = Color(0xFFFF7A1A).copy(alpha = 0.82f),
                    topLeft = rightFlameTopLeft - Offset(flameDrawOffsetX.dp.toPx(), 0f),
                    size = flameSize,
                    style = Stroke(stroke),
                )
                val centerX = rocketCenterX.dp.toPx()
                drawLine(
                    color = Color.Cyan.copy(alpha = 0.54f),
                    start = Offset(centerX, 0f),
                    end = Offset(centerX, size.height),
                    strokeWidth = stroke,
                    cap = StrokeCap.Round,
                )
            }
        }
    }
}

private val CssEase = YokhanMotion.CssEase
private val CssEaseIn = YokhanMotion.CssEaseIn
private val CssEaseOut = YokhanMotion.CssEaseOut
private val CssEaseInOut = YokhanMotion.CssEaseInOut
private val RocketLaunchEasing = YokhanMotion.RocketLaunch
private val RocketDisconnectEasing = YokhanMotion.RocketDisconnect
private const val ICON_UPLOAD = "\u2191"
private const val ICON_DOWNLOAD = "\u2193"
private const val ICON_EDIT = "\u270E"
private const val ICON_MORE = "\u22EE"
private const val ICON_LATENCY = "\u25C7"
private const val ICON_STATUS = "\u25CF"
private const val ICON_PROTOCOL = "\u25C8"
