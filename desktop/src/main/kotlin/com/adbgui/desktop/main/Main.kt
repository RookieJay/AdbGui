package com.adbgui.desktop.main

import androidx.compose.material.MaterialTheme
import androidx.compose.material.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import com.adbgui.desktop.ui.AppShell
import com.adbgui.desktop.ui.AppConsoleViewModel
import com.adbgui.desktop.ui.CdpDebugViewModel
import com.adbgui.desktop.ui.DeviceInfoViewModel
import com.adbgui.desktop.ui.DeviceListViewModel
import com.adbgui.desktop.ui.FileExplorerViewModel
import com.adbgui.desktop.ui.LogcatViewModel
import com.adbgui.desktop.ui.PortForwardingViewModel
import com.adbgui.desktop.ui.ScreenshotWindow
import com.adbgui.desktop.ui.SettingsViewModel
import com.adbgui.desktop.ui.ScreenshotViewModel
import com.adbgui.desktop.ui.RemoteViewModel
import com.adbgui.desktop.ui.SystemOpsViewModel
import com.adbgui.desktop.ui.SystemInfoViewModel
import com.adbgui.desktop.ui.i18n.Locale
import com.adbgui.desktop.ui.i18n.Strings
import com.adbgui.desktop.ui.theme.AdbGuiTheme
import com.adbgui.desktop.platform.CrashGuard
import com.adbgui.desktop.platform.KtorCdpTransport
import com.adbgui.desktop.platform.SafeClipboard
import com.adbgui.core.device.CdpController
import com.adbgui.core.domain.DeviceStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

fun main() = application {
    // Everything below lives in the composable application scope, so it must be remembered
    // or each recomposition recreates it — recreating CompositionRoot would spawn a fresh
    // DeviceTracker (new track-devices stream) + AdbServerController per recomposition,
    // and recreating ViewModels would lose instance-local state (the screenshot bug).
    val root = remember { CompositionRoot() }
    // Route uncaught exceptions (any thread, incl. AWT event dispatch) to the app log —
    // before this, the 2026-10-13 clipboard crash left zero log output.
    remember { CrashGuard.install(root.logger) }
    // Load settings once on the UI thread; Strings Compose state must be created here
    // (avoids cross-thread snapshot read errors). Set the locale before Window reads it.
    val settings = remember { runBlocking { root.settings.load() } }
    remember { Strings.set(Locale.fromCode(settings.locale)) }
    // Start the adb tracker exactly once — start() spawns a track-devices stream each call.
    LaunchedEffect(Unit) { root.start() }
    // Mirror start(): close the tracker/mdns socket/reconnector when the application exits
    // so the multicast 5353 binding is released (otherwise the next launch may fail to bind
    // until the OS reclaims the port).
    DisposableEffect(Unit) { onDispose { root.stop() } }
    // Background update check on startup — silent: failures only persist to lastCheckError
    // (visible in settings); banner appears only if Available + not dismissed.
    LaunchedEffect(Unit) {
        if (settings.update.checkOnStartup) root.updateViewModel.checkForUpdates(userInitiated = false)
    }
    val logcatRecording = remember {
        com.adbgui.core.device.LogcatRecordingManager(
            root.commands, root.tracker, root.settings, root.history, root.logger, root.scope,
            root.configDir.resolve("logcat-recordings"),
        )
    }
    val settingsVm = remember { SettingsViewModel(root.settings, root.scope, logcatRecording) }
    val vm = remember { DeviceListViewModel(root.repository, root.scope, settingsVm.settings) }
    val selectedSerial = remember { MutableStateFlow<String?>(null) }
    var showScreenshot by remember { mutableStateOf(false) }
    var screenshotLoading by remember { mutableStateOf(false) }
    val appConsoleVm = remember { AppConsoleViewModel(root.repository, selectedSerial, root.scope) }
    val deviceInfoVm = remember { DeviceInfoViewModel(root.repository, selectedSerial, root.scope) }
    val screenshotVm = remember { ScreenshotViewModel(root.repository, selectedSerial, root.scope, root.logger) }
    val captureDone by screenshotVm.captureDone.collectAsState()
    // Open the screenshot window once capture finishes (success or failure).
    // On success it shows the shot; on failure it shows the error text instead of
    // leaving the user staring at a spinner that already stopped.
    LaunchedEffect(captureDone) {
        if (captureDone > 0L && screenshotLoading) {
            screenshotLoading = false
            showScreenshot = true
            root.logger.info("[screenshot] opening window captureDone=$captureDone image=${screenshotVm.image.value?.size ?: "null"}")
        }
    }
    val logcatController = remember { com.adbgui.core.device.LogcatController(root.commands, root.logger, root.scope, ringCap = settings.logcatRingCap) }
    // Whether the selected device is ONLINE — gates the Logcat empty-state "fix logd" hint so
    // it doesn't show for disconnected devices (which also produce an empty logcat stream).
    val deviceOnline = remember {
        combine(root.repository.devices, selectedSerial) { list, serial ->
            serial != null && list.any { it.serial == serial && it.status == DeviceStatus.ONLINE }
        }.stateIn(root.scope, SharingStarted.WhileSubscribed(5000), false)
    }
    val logcatVm = remember { LogcatViewModel(logcatController, logcatRecording, root.repository, root.settings, selectedSerial, deviceOnline, root.scope, root.logger) }
    val systemOpsVm = remember { SystemOpsViewModel(root.repository, selectedSerial, root.scope) }
    val systemInfoVm = remember { SystemInfoViewModel(root.repository, selectedSerial, root.scope) }
    val remoteVm = remember { RemoteViewModel(root.repository, selectedSerial, root.settings, root.scope) }
    val fileExplorerVm = remember { FileExplorerViewModel(root.repository, selectedSerial, root.scope) }
    val portForwardingVm = remember { PortForwardingViewModel(root.repository, selectedSerial, root.scope) }
    val cdpController = remember { CdpController(KtorCdpTransport(root.scope, root.logger), root.commands, root.logger, root.scope) }
    val cdpDebugVm = remember { CdpDebugViewModel(cdpController, selectedSerial, root.scope) }
    val shellLauncher = remember { com.adbgui.desktop.platform.WindowsShellLauncher() }
    // Auto-select the first ONLINE device when nothing is validly selected.
    // Never steals an active selection: if the current serial is still online, leave it.
    // (A device going offline counts as an invalid selection → cleared/re-picked, so stale
    //  data for an offline device doesn't linger in the feature pages.)
    LaunchedEffect(Unit) {
        root.repository.devices.collect { list ->
            val current = selectedSerial.value
            val stillValid = current != null && list.any { it.serial == current && it.status == DeviceStatus.ONLINE }
            if (!stillValid) {
                selectedSerial.value = list.firstOrNull { it.status == DeviceStatus.ONLINE }?.serial
            }
        }
    }
    Window(onCloseRequest = {
        // 退出前同步停录制并等 flush：普通 stop() 是 fire-and-forget，进程退出会丢掉
        // 最后 ≤1s 缓冲的行（spec §7 的边界改成"关窗即落盘"）。
        runBlocking { logcatRecording.shutdown() }
        exitApplication()
    }, title = Strings.t("app_title")) {
        // Guard Compose's own copy path (SelectableText/SelectionContainer Ctrl+C): while another
        // process holds the Windows clipboard, the AWT write throws "cannot open system clipboard"
        // — unguarded it escaped the key event and killed the app (2026-10-13).
        val platformClipboard = LocalClipboardManager.current
        val safeClipboardManager = remember { SafeClipboard.wrapManager(platformClipboard) }
        CompositionLocalProvider(LocalClipboardManager provides safeClipboardManager) {
        val settings by settingsVm.settings.collectAsState()
        AdbGuiTheme(settings.theme) {
            // Themed root surface so the window background follows light/dark mode — without
            // this, transparent gaps (e.g. the update banner area) show the default white pane.
            Surface(
                color = MaterialTheme.colors.background,
                contentColor = MaterialTheme.colors.onBackground,
            ) {
                AppShell(
                    vm = vm,
                    settingsVm = settingsVm,
                    updateVm = root.updateViewModel,
                    configDir = root.configDir,
                    deviceOverviewDeviceInfoVm = deviceInfoVm,
                    deviceOverviewRemoteVm = remoteVm,
                    onOpenScreenshot = {
                        root.logger.info("[screenshot] button clicked")
                        screenshotVm.capture()
                        screenshotLoading = true
                    },
                    screenshotLoading = screenshotLoading,
                    scrcpyInstaller = root.scrcpyInstaller,
                    scrcpyLocator = root.scrcpyLocator,
                    scrcpyLauncher = root.scrcpyLauncher,
                    appConsoleVm = appConsoleVm,
                    logcatVm = logcatVm,
                    systemOpsVm = systemOpsVm,
                    systemInfoVm = systemInfoVm,
                    fileExplorerVm = fileExplorerVm,
                    portForwardingVm = portForwardingVm,
                    cdpDebugVm = cdpDebugVm,
                    selectedSerial = selectedSerial,
                    onOpenShell = { serial ->
                        // locate() is suspend + may probe the filesystem / spawn adb; run it on the
                        // background scope so the click doesn't block the UI thread (was runBlocking).
                        root.scope.launch {
                            val adb = root.locator.locate()
                            shellLauncher.open(adb.path, serial)
                        }
                    },
                    repo = root.repository,
                    adbLocator = root.locator,
                )
            }
        }
        }
    }
    // Independent screenshot window — opened on demand from Device Overview so the
    // preview does not occupy the overview page. One-shot: closing discards state.
    if (showScreenshot) {
        val settings by settingsVm.settings.collectAsState()
        ScreenshotWindow(vm = screenshotVm, themeCode = settings.theme, onClose = { showScreenshot = false })
    }
}
