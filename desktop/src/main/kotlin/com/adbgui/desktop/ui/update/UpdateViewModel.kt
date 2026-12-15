package com.adbgui.desktop.ui.update

import com.adbgui.core.settings.SettingsStore
import com.adbgui.core.update.UpdateCheckResult
import com.adbgui.core.update.UpdateChecker
import com.adbgui.core.update.UpdateDownloadResult
import com.adbgui.core.update.UpdateDownloader
import com.adbgui.core.update.UpdateManifest
import com.adbgui.core.update.UpdateSource
import com.adbgui.core.update.UpdateSourceRegistry
import com.adbgui.core.update.UpdateVersionComparer
import com.adbgui.desktop.platform.ConfigMsiProbe
import com.adbgui.desktop.platform.InstalledAppLauncher
import com.adbgui.desktop.platform.InstalledAppVersionProbe
import com.adbgui.desktop.platform.InstalledDir
import com.adbgui.desktop.platform.MsiUpgrader
import com.adbgui.desktop.platform.PortableUpdateNotifier
import com.adbgui.desktop.ui.i18n.Strings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import kotlin.system.exitProcess

sealed class UpdateState {
    object Idle : UpdateState()
    object Checking : UpdateState()
    object NoUpdate : UpdateState()
    data class Available(val manifest: UpdateManifest) : UpdateState()
    data class Downloading(val progress: Float) : UpdateState()
    data class Ready(val msiPath: String, val manifest: UpdateManifest) : UpdateState()
    object Installing : UpdateState()
    data class Error(val message: String, val raw: String? = null) : UpdateState()
}

class UpdateViewModel(
    private val checker: UpdateChecker,
    private val store: SettingsStore,
    private val scope: CoroutineScope,
    private val downloader: UpdateDownloader,
    private val msiUpgrader: MsiUpgrader,
    private val notifier: PortableUpdateNotifier,
    private val installedProbe: InstalledAppVersionProbe,
    private val appLauncher: InstalledAppLauncher,
    private val exit: (Int) -> Nothing = ::exitProcess,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    /** 安装盘卷根 Config.Msi 不可写时的路径（手动装 MSI 会逐文件弹 Error 1926），健康机器为 null。 */
    val blockedConfigMsi: String? = ConfigMsiProbe.blocked(),
) {
    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state = _state.asStateFlow()

    @Volatile private var checkJob: Job? = null
    @Volatile private var downloadJob: Job? = null
    @Volatile private var lastManifest: UpdateManifest? = null

    /**
     * @param userInitiated true = 用户在设置页点了"立即检查"，失败置 Error 供 UI 内联展示；
     *   false = 启动时的后台静默检查，失败只持久化 lastCheckError（设置页可见），
     *   状态回 Idle——不打扰用户（顶部 UpdateBanner 不弹错误横幅）。
     */
    fun checkForUpdates(userInitiated: Boolean = true): Job {
        checkJob?.takeIf { it.isActive }?.let { return it }
        return scope.launch {
        _state.value = UpdateState.Checking
        val settings = store.load()
        val source = UpdateSourceRegistry.resolve(settings.update.sourceId, settings.update.customManifestUrl)
            ?: UpdateSourceRegistry.default
        val result = checker.check(source)
        val nowIso = java.time.Instant.now().toString()
        when (result) {
            is UpdateCheckResult.NoUpdate -> {
                _state.value = UpdateState.NoUpdate
                persistResult(nowIso, null)
            }
            is UpdateCheckResult.UpdateAvailable -> {
                val m = result.manifest
                lastManifest = m
                // Resume Ready state if a downloaded MSI for this exact version is still on disk
                // and its sha256 matches (downloaded-but-not-installed, app restarted).
                val ready = settings.update
                val resumed = ready.readyVersion == m.version
                    && ready.readyMsiPath != null
                    && ready.readySha256 == m.sha256
                    && fileSha256Matches(ready.readyMsiPath!!, m.sha256)
                _state.value = if (resumed) UpdateState.Ready(ready.readyMsiPath!!, m) else UpdateState.Available(m)
                persistResult(nowIso, null)
            }
            is UpdateCheckResult.Error -> {
                if (userInitiated) {
                    _state.value = UpdateState.Error(result.message, result.raw)
                } else {
                    _state.value = UpdateState.Idle
                }
                persistResult(nowIso, result.message)
            }
        }
    }.also { checkJob = it }
    }

    fun selectSource(id: String, customUrl: String? = null) = scope.launch {
        // 选内置源时清掉旧的 customManifestUrl，避免下次切到 "custom" 时误用上次的值
        store.update { it.copy(update = it.update.copy(
            sourceId = id,
            customManifestUrl = if (id == UpdateSourceRegistry.CUSTOM_ID) (customUrl ?: it.update.customManifestUrl) else "")) }
    }

    fun downloadUpdate(): Job {
        downloadJob?.takeIf { it.isActive }?.let { return it }
        val m = (_state.value as? UpdateState.Available)?.manifest
            ?: return Job().apply { complete() }
        return scope.launch {
            _state.value = UpdateState.Downloading(-1f)  // indeterminate until first byte arrives (gh-proxy may buffer large files before streaming)
            val loaded = store.load()
            val source = UpdateSourceRegistry.resolve(loaded.update.sourceId, loaded.update.customManifestUrl)
                ?: UpdateSourceRegistry.default
            val effectiveUrl = effectiveDownloadUrl(source, m.url)
            val result = try {
                downloader.download(effectiveUrl, m.sha256) { p ->
                    _state.value = UpdateState.Downloading(p)
                }
            } catch (e: CancellationException) {
                _state.value = UpdateState.Available(m)
                throw e
            }
            when (result) {
                is UpdateDownloadResult.Success -> {
                    _state.value = UpdateState.Ready(result.msiPath, m)
                    store.update { it.copy(update = it.update.copy(
                        readyMsiPath = result.msiPath, readyVersion = m.version, readySha256 = m.sha256)) }
                }
                is UpdateDownloadResult.HashMismatch -> _state.value = UpdateState.Error(Strings.t("update_hash_error"))
                is UpdateDownloadResult.NetworkError -> _state.value = UpdateState.Error(Strings.t("update_download_error").format(result.message ?: "unknown"))
                is UpdateDownloadResult.Cancelled -> _state.value = UpdateState.Available(m)
            }
        }.also { downloadJob = it }
    }

    fun cancelDownload() {
        downloadJob?.cancel()
    }

    fun installNow() {
        val s = _state.value
        if (s !is UpdateState.Ready) return
        _state.value = UpdateState.Installing
        // Clear persisted Ready state — the install is launching; on next launch (post-upgrade)
        // the check will be NoUpdate, and a stale ready entry shouldn't linger.
        scope.launch {
            store.update { it.copy(update = it.update.copy(readyMsiPath = null, readyVersion = null, readySha256 = null)) }
            // 目标（或更新）版本可能已经装在本机（比如用户在旧实例还运行时手动装了新 MSI）。
            // jpackage 按 应用名+版本 派生 ProductCode，同版本 MSI 再跑 msiexec 是"维护重装"：
            // 每个被覆盖的文件都备份进 <盘符>\Config.Msi\*.rbf 并弹一个 Error 1926 模态框
            // （提升装/非提升升的上下文不一致时必弹，2026-09-22 实测 25 连弹）。
            // 此时跳过安装器，直接启动已装的新版。详见 InstalledAppVersionProbe。
            val installed = withContext(io) { runCatching { installedProbe.probe() }.getOrNull() }
            if (installed != null && UpdateVersionComparer.isAtLeast(installed.version, s.manifest.version)) {
                val exe = withContext(io) { findInstalledExe(installed.installLocation) }
                if (exe == null) {
                    _state.value = UpdateState.Error(Strings.t("update_already_installed_no_exe"))
                    return@launch
                }
                try {
                    appLauncher.launch(exe)
                } catch (t: Throwable) {
                    _state.value = UpdateState.Error(
                        Strings.t("update_already_installed_launch_failed").format(t.message ?: "unknown"))
                    return@launch
                }
                exit(0)
            }
            try {
                msiUpgrader.launch(s.msiPath)
            } catch (t: Throwable) {
                _state.value = UpdateState.Error(t.message ?: "install failed")
                return@launch
            }
            exit(0)
        }
    }

    /** 已装新版的 AdbGui.exe：优先 ARP 的 InstallLocation，其次本实例自身安装目录（打包运行）。 */
    private fun findInstalledExe(installLocation: String?): String? {
        val candidates = listOfNotNull(installLocation, InstalledDir.detect())
        return candidates
            .map { File(it, "AdbGui.exe") }
            .firstOrNull { it.isFile }
            ?.absolutePath
    }

    fun openDownloadPage(): Job = scope.launch {
        val s = _state.value
        if (s !is UpdateState.Available && s !is UpdateState.Ready) return@launch
        val m = lastManifest ?: return@launch
        val loaded = store.load()
        val source = UpdateSourceRegistry.resolve(loaded.update.sourceId, loaded.update.customManifestUrl)
            ?: UpdateSourceRegistry.default
        notifier.openDownloadPage(effectiveDownloadUrl(source, m.url))
    }

    /** Open the portable (no-install) build URL in the browser — for green/portable users. */
    fun openPortablePage(): Job = scope.launch {
        val s = _state.value as? UpdateState.Available ?: return@launch
        val m = lastManifest ?: return@launch
        val portableUrl = m.portableUrl ?: return@launch
        val loaded = store.load()
        val source = UpdateSourceRegistry.resolve(loaded.update.sourceId, loaded.update.customManifestUrl)
            ?: UpdateSourceRegistry.default
        notifier.openDownloadPage(effectiveDownloadUrl(source, portableUrl))
    }

    fun dismissCurrentUpdate(): Job = scope.launch {
        val s = _state.value as? UpdateState.Available ?: return@launch
        store.update { it.copy(update = it.update.copy(dismissedVersion = s.manifest.version)) }
    }

    private suspend fun persistResult(at: String, err: String?) {
        store.update { it.copy(update = it.update.copy(lastCheckAt = at, lastCheckError = err)) }
    }

    private fun effectiveDownloadUrl(source: UpdateSource, url: String): String =
        source.proxyPrefix?.let { it + url } ?: url

    /** True if the file at [path] exists and its SHA-256 equals [expected] (lowercase hex). */
    private suspend fun fileSha256Matches(path: String, expected: String): Boolean = withContext(io) {
        val file = java.io.File(path)
        if (!file.isFile) return@withContext false
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        md.digest().joinToString("") { "%02x".format(it) }.equals(expected, ignoreCase = true)
    }
}
