package com.adbgui.desktop.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.Button
import androidx.compose.material.Checkbox
import androidx.compose.material.Divider
import androidx.compose.material.LinearProgressIndicator
import androidx.compose.material.MaterialTheme
import androidx.compose.material.OutlinedTextField
import androidx.compose.material.RadioButton
import androidx.compose.material.Surface
import androidx.compose.material.Switch
import androidx.compose.material.Text
import androidx.compose.material.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.adbgui.core.adb.AdbLocator
import com.adbgui.core.device.DeviceRepository
import com.adbgui.core.log.LogLevel
import com.adbgui.core.update.UpdateSourceRegistry
import com.adbgui.desktop.platform.AppMeta
import com.adbgui.desktop.ui.i18n.Locale
import com.adbgui.desktop.ui.i18n.Strings
import com.adbgui.desktop.ui.theme.ThemePref
import com.adbgui.desktop.ui.update.UpdateState
import com.adbgui.desktop.ui.update.UpdateViewModel
import com.adbgui.desktop.ui.update.formatTimestamp
import java.awt.Desktop
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Settings screen: adb/scrcpy paths, app logs (level, open, export), device logcat
 * (view buffer, auto-record, recording storage), adb version, updates.
 *
 * @param vm the settings view model.
 * @param configDir the app config dir; logs live at `configDir/logs`.
 */
@Composable
fun SettingsScreen(
    vm: SettingsViewModel,
    configDir: Path,
    updateVm: UpdateViewModel? = null,
    scrcpyLocator: com.adbgui.desktop.platform.ScrcpyLocator? = null,
    adbLocator: AdbLocator? = null,
    repo: DeviceRepository? = null,
    modifier: Modifier = Modifier,
) {
    val settings by vm.settings.collectAsState()
    // The scrcpy path actually in use (override > bundled > PATH). Recomputed when the
    // override changes so Apply gives immediate feedback, and the default is visible.
    val activeScrcpy = remember(settings.scrcpyPathOverride) { scrcpyLocator?.locate() }
    var adbDraft by remember(settings.adbPathOverride) {
        mutableStateOf(settings.adbPathOverride.orEmpty())
    }
    var scrcpyDraft by remember(settings.scrcpyPathOverride) {
        mutableStateOf(settings.scrcpyPathOverride.orEmpty())
    }
    var status by remember { mutableStateOf<String?>(null) }

    Surface(modifier = modifier.fillMaxSize(), color = MaterialTheme.colors.surface) {
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(Strings.t("settings"), style = MaterialTheme.typography.h6)

            // --- Language ---
            Text(Strings.t("language"), style = MaterialTheme.typography.subtitle1)
            SegmentedSelector(
                options = Locale.entries,
                selected = Locale.fromCode(settings.locale),
                onSelect = { vm.setLocale(it) },
                optionLabel = { locale -> locale.display },
            )

            // --- Theme ---
            Text(Strings.t("theme"), style = MaterialTheme.typography.subtitle1)
            SegmentedSelector(
                options = ThemePref.entries,
                selected = ThemePref.fromCode(settings.theme),
                onSelect = { vm.setTheme(it.code) },
                optionLabel = { pref -> Strings.t("theme_" + pref.code) },
            )

            Divider()

            // --- ADB path ---
            // The adb binary actually in use (override > bundled > system PATH) — also the browse
            // starting point when no override has been typed yet.
            var activeAdbPath by remember { mutableStateOf<String?>(null) }
            var adbNotFound by remember { mutableStateOf(false) }
            LaunchedEffect(adbLocator, settings.adbPathOverride) {
                if (adbLocator == null) { activeAdbPath = null; adbNotFound = false }
                else runCatching { adbLocator.locate() }
                    .onSuccess { activeAdbPath = it.path; adbNotFound = false }
                    .onFailure { activeAdbPath = null; adbNotFound = true }
            }
            Text(Strings.t("adb_binary_path"), style = MaterialTheme.typography.subtitle1)
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = adbDraft,
                    onValueChange = { adbDraft = it },
                    label = { Text(Strings.t("adb_path_override_label")) },
                    placeholder = { Text(Strings.t("adb_path_placeholder")) },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Button(onClick = {
                    val chosen = com.adbgui.desktop.platform.FileDialogs.pickFile(
                        title = Strings.t("select_adb_binary"),
                        currentPath = adbDraft.trim().ifBlank { activeAdbPath },
                    )
                    if (chosen != null) {
                        adbDraft = chosen
                        vm.setAdbPath(chosen)
                        status = Strings.t("status_adb_path_set").format(chosen)
                    }
                }) { Text(Strings.t("browse")) }
                Spacer(Modifier.width(4.dp))
                Button(onClick = {
                    val path = adbDraft.trim().ifBlank { null }
                    vm.setAdbPath(path)
                    status = if (path == null) Strings.t("status_adb_cleared") else Strings.t("status_adb_path_set").format(path)
                }) { Text(Strings.t("apply")) }
                Spacer(Modifier.width(4.dp))
                TextButton(onClick = {
                    adbDraft = ""
                    vm.setAdbPath(null)
                    status = Strings.t("status_adb_cleared")
                }) { Text(Strings.t("clear")) }
            }
            Text(
                if (adbNotFound) Strings.t("adb_not_found")
                else Strings.t("current").format(activeAdbPath ?: ""),
                style = MaterialTheme.typography.caption,
            )

            Divider()

            // --- scrcpy path override ---
            Text(Strings.t("scrcpy"), style = MaterialTheme.typography.subtitle1)
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = scrcpyDraft,
                    onValueChange = { scrcpyDraft = it },
                    label = { Text(Strings.t("scrcpy_manual_path")) },
                    placeholder = { Text(Strings.t("scrcpy_path_placeholder")) },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Button(onClick = {
                    val chosen = com.adbgui.desktop.platform.FileDialogs.pickFile(
                        title = Strings.t("select_scrcpy_binary"),
                        currentPath = scrcpyDraft.trim().ifBlank { activeScrcpy },
                    )
                    if (chosen != null) {
                        scrcpyDraft = chosen
                        vm.setScrcpyPath(chosen)
                        status = Strings.t("status_scrcpy_path_set").format(chosen)
                    }
                }) { Text(Strings.t("browse")) }
                Spacer(Modifier.width(4.dp))
                Button(onClick = {
                    val path = scrcpyDraft.trim().ifBlank { null }
                    vm.setScrcpyPath(path)
                    status = if (path == null) Strings.t("status_scrcpy_path_cleared")
                    else Strings.t("status_scrcpy_path_set").format(path)
                }) { Text(Strings.t("apply")) }
                Spacer(Modifier.width(4.dp))
                TextButton(onClick = {
                    scrcpyDraft = ""
                    vm.setScrcpyPath(null)
                    status = Strings.t("status_scrcpy_path_cleared")
                }) { Text(Strings.t("clear")) }
            }
            Text(
                Strings.t("current").format(activeScrcpy ?: Strings.t("scrcpy_not_found")),
                style = MaterialTheme.typography.caption,
            )

            Divider()

            // --- App logs: level + open/export of the app's own diagnostic logs ---
            Text(Strings.t("logs_app_section"), style = MaterialTheme.typography.subtitle1)
            Text(Strings.t("logs_app_hint"), style = MaterialTheme.typography.caption)
            Text(Strings.t("log_level"), style = MaterialTheme.typography.subtitle2)
            SegmentedSelector(
                options = LogLevel.entries,
                selected = settings.logLevel,
                onSelect = { lvl ->
                    vm.setLogLevel(lvl)
                    status = Strings.t("status_log_level_set").format(lvl.name)
                },
                optionLabel = { lvl -> lvl.name },
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = {
                    val logDir = configDir.resolve("logs").toFile()
                    runCatching {
                        if (!logDir.exists()) logDir.mkdirs()
                        Desktop.getDesktop().open(logDir)
                    }.onFailure { status = Strings.t("status_open_failed").format(it.message) }
                }) { Text(Strings.t("open_logs_folder")) }
                Spacer(Modifier.width(8.dp))
                Button(onClick = {
                    val logDir = configDir.resolve("logs").toFile()
                    if (!logDir.exists() || logDir.listFiles()?.isNotEmpty() == false) {
                        status = Strings.t("status_no_logs")
                        return@Button
                    }
                    val parent = Frame()
                    val dialog = FileDialog(parent, Strings.t("save_logs_zip"), FileDialog.SAVE)
                    dialog.file = "adbgui-logs.zip"
                    dialog.isVisible = true
                    val sel = dialog.file
                    if (sel != null) {
                        val target = File(dialog.directory, sel)
                        runCatching { zipDirectory(logDir, target) }
                            .onSuccess { status = Strings.t("status_exported_to").format(target.absolutePath) }
                            .onFailure { status = Strings.t("status_export_failed").format(it.message) }
                    }
                }) { Text(Strings.t("export_logs")) }
            }

            Divider()

            // --- Device logs (logcat): view + recording settings ---
            Text(Strings.t("logcat_section"), style = MaterialTheme.typography.subtitle1)
            Text(Strings.t("logcat_section_hint"), style = MaterialTheme.typography.caption)

            // --- Logcat ring buffer cap ---
            Text(Strings.t("logcat_ring_cap"), style = MaterialTheme.typography.subtitle2)
            var ringCapDraft by remember(settings.logcatRingCap) {
                mutableStateOf(settings.logcatRingCap.toString())
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = ringCapDraft,
                    onValueChange = { ringCapDraft = it.filter { c -> c.isDigit() } },
                    label = { Text(Strings.t("logcat_ring_cap")) },
                    singleLine = true,
                    modifier = Modifier.width(200.dp),
                )
                Spacer(Modifier.width(8.dp))
                Button(onClick = {
                    val n = ringCapDraft.trim().toIntOrNull()
                    if (n != null && n in 1000..1_000_000) {
                        vm.setLogcatRingCap(n)
                        status = Strings.t("status_log_level_set").format(n.toString()) // reuse generic "set" status
                    } else {
                        status = Strings.t("logcat_ring_cap_err")
                    }
                }) { Text(Strings.t("apply")) }
            }
            Text(Strings.t("logcat_ring_cap_hint"), style = MaterialTheme.typography.caption)

            // --- Auto logcat recording ---
            Text(Strings.t("logcat_auto_record"), style = MaterialTheme.typography.subtitle2)
            Text(Strings.t("logcat_auto_record_desc"), style = MaterialTheme.typography.caption)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(
                    checked = settings.logcatAutoRecord,
                    onCheckedChange = { vm.setLogcatAutoRecord(it) },
                )
            }

            // --- Recording storage (dir + cap + usage) ---
            Text(Strings.t("logcat_rec_storage"), style = MaterialTheme.typography.subtitle2)
            val effectiveDir = vm.recordingsDir?.toAbsolutePath().toString()
                ?: (settings.logcatRecordingsDir ?: configDir.resolve("logcat-recordings").toAbsolutePath().toString())
            val usage by vm.recordingsUsage.collectAsState()
            LaunchedEffect(settings.logcatRecordingsDir, settings.logcatRecordingMaxTotalMb) {
                vm.refreshRecordingsUsage()
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                SelectableText(
                    effectiveDir,
                    style = MaterialTheme.typography.body2,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Button(onClick = {
                    val picked = com.adbgui.desktop.platform.FileDialogs.pickDirectory(
                        Strings.t("logcat_rec_pick_dir"), effectiveDir)
                    if (picked != null) vm.setLogcatRecordingsDir(picked)
                }) { Text(Strings.t("logcat_rec_dir_change")) }
                Spacer(Modifier.width(8.dp))
                Button(onClick = {
                    val d = File(effectiveDir)
                    runCatching { if (!d.exists()) d.mkdirs(); Desktop.getDesktop().open(d) }
                        .onFailure { status = Strings.t("status_open_failed").format(it.message) }
                }) { Text(Strings.t("logcat_rec_dir_open")) }
                if (settings.logcatRecordingsDir != null) {
                    Spacer(Modifier.width(8.dp))
                    TextButton(onClick = { vm.setLogcatRecordingsDir(null) }) {
                        Text(Strings.t("logcat_rec_dir_reset"))
                    }
                }
            }
            usage?.let {
                Text(
                    Strings.t("logcat_rec_usage").format(fmtBytes(it), settings.logcatRecordingMaxTotalMb),
                    style = MaterialTheme.typography.caption,
                )
            }
            var capDraft by remember(settings.logcatRecordingMaxTotalMb) {
                mutableStateOf(settings.logcatRecordingMaxTotalMb.toString())
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = capDraft,
                    onValueChange = { capDraft = it.filter { c -> c.isDigit() } },
                    label = { Text(Strings.t("logcat_rec_cap")) },
                    singleLine = true,
                    modifier = Modifier.width(200.dp),
                )
                Spacer(Modifier.width(8.dp))
                Button(onClick = {
                    val n = capDraft.trim().toIntOrNull()
                    if (n != null && n in 50..100_000) {
                        vm.setLogcatRecordingMaxTotalMb(n)
                        status = Strings.t("logcat_rec_cap_set").format(n)
                    } else {
                        status = Strings.t("logcat_rec_cap_err")
                    }
                }) { Text(Strings.t("apply")) }
            }
            Text(Strings.t("logcat_rec_cap_hint"), style = MaterialTheme.typography.caption)

            status?.let {
                Spacer(Modifier.height(8.dp))
                SelectableText(it, style = MaterialTheme.typography.caption)
            }

            // --- Wireless ---
            Divider()
            Text(Strings.t("settings_auto_reconnect"), style = MaterialTheme.typography.subtitle2)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(
                    checked = settings.autoReconnect,
                    onCheckedChange = { vm.setAutoReconnect(it) },
                )
            }

            // --- ADB version (read-only, fetched on first composition) ---
            Divider()
            var adbVersion by remember { mutableStateOf<String?>(null) }
            var adbVersionErr by remember { mutableStateOf<String?>(null) }
            LaunchedEffect(repo) {
                if (repo == null) return@LaunchedEffect
                adbVersion = null; adbVersionErr = null
                runCatching { repo.adbVersion() }
                    .onSuccess { adbVersion = it.trim() }
                    .onFailure { adbVersionErr = it.message ?: it.toString() }
            }
            Text(Strings.t("adb_version"), style = MaterialTheme.typography.subtitle1)
            when {
                adbVersionErr != null -> SelectableText(
                    Strings.t("adb_version_unavailable").format(adbVersionErr),
                    style = MaterialTheme.typography.caption,
                )
                adbVersion != null -> SelectableText(adbVersion!!, style = MaterialTheme.typography.caption)
                repo != null -> Text(Strings.t("adb_version_loading"), style = MaterialTheme.typography.caption)
                else -> {}
            }

            // --- Updates (source selection + check-now) ---
            if (updateVm != null) {
                Divider()
                Text(Strings.t("update_section"), style = MaterialTheme.typography.subtitle1)
                Text(
                    Strings.t("update_current_version").format(AppMeta.APP_VERSION),
                    style = MaterialTheme.typography.caption,
                )
                updateVm.blockedConfigMsi?.let { path ->
                    // 目录存在但当前用户不可写 → 手动覆盖安装会逐文件弹 Error 1926（CHANGELOG 2026-12-15）
                    Text(
                        Strings.t("update_config_msi_warning").format(path),
                        style = MaterialTheme.typography.caption,
                        color = MaterialTheme.colors.error,
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = settings.update.checkOnStartup,
                        onCheckedChange = { vm.setCheckOnStartup(it) },
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(Strings.t("update_check_on_startup"))
                }
                val lastCheckText = Strings.t("update_last_check")
                    .format(formatTimestamp(settings.update.lastCheckAt) ?: Strings.t("update_last_check_never"))
                Text(lastCheckText, style = MaterialTheme.typography.caption)
                settings.update.lastCheckError?.let { err ->
                    Text(
                        Strings.t("update_last_error").format(err),
                        style = MaterialTheme.typography.caption,
                        color = MaterialTheme.colors.error,
                    )
                }
                Text(Strings.t("update_source"), style = MaterialTheme.typography.caption)
                val sources = remember { UpdateSourceRegistry.all }
                val updateState by updateVm.state.collectAsState()
                sources.forEach { src ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(
                            selected = settings.update.sourceId == src.id,
                            onClick = { updateVm.selectSource(src.id) },
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(src.displayName)
                    }
                }
                // 自定义源：单选 + URL 输入框
                val isCustom = settings.update.sourceId == UpdateSourceRegistry.CUSTOM_ID
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(
                        selected = isCustom,
                        onClick = { updateVm.selectSource(UpdateSourceRegistry.CUSTOM_ID, settings.update.customManifestUrl) },
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(Strings.t("update_source_custom"))
                }
                if (isCustom) {
                    OutlinedTextField(
                        value = settings.update.customManifestUrl,
                        onValueChange = { updateVm.selectSource(UpdateSourceRegistry.CUSTOM_ID, it) },
                        label = { Text(Strings.t("update_source_custom_url")) },
                        placeholder = { Text("http://127.0.0.1:8000/latest.json") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().padding(start = 24.dp),
                    )
                    Text(
                        Strings.t("update_source_custom_hint"),
                        style = MaterialTheme.typography.caption,
                        modifier = Modifier.padding(start = 24.dp),
                    )
                }
                Button(onClick = { updateVm.checkForUpdates() }) {
                    Text(Strings.t("update_check_now"))
                }
                when (val s = updateState) {
                    UpdateState.Checking -> Text(
                        Strings.t("update_checking"),
                        style = MaterialTheme.typography.caption,
                    )
                    UpdateState.NoUpdate -> Text(
                        Strings.t("update_no_update"),
                        style = MaterialTheme.typography.caption,
                    )
                    is UpdateState.Available -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        val notes = s.manifest.notes
                        Text(
                            Strings.t("update_available").format(s.manifest.version),
                            style = MaterialTheme.typography.caption,
                        )
                        if (notes != null) {
                            Text(notes, style = MaterialTheme.typography.caption)
                        }
                        Button(onClick = { updateVm.downloadUpdate() }) {
                            Text(Strings.t("update_download_install"))
                        }
                        TextButton(onClick = { updateVm.openDownloadPage() }) {
                            Text(Strings.t("update_open_page"))
                        }
                    }
                    is UpdateState.Downloading -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        val pct = if (s.progress < 0f) null else (s.progress * 100).toInt()
                        Text(
                            if (pct != null) Strings.t("update_downloading").format(pct)
                            else Strings.t("update_downloading_indeterminate"),
                            style = MaterialTheme.typography.caption,
                        )
                        if (s.progress < 0f) LinearProgressIndicator()
                        else LinearProgressIndicator(progress = s.progress)
                        Button(onClick = { updateVm.cancelDownload() }) {
                            Text(Strings.t("update_cancel_download"))
                        }
                    }
                    is UpdateState.Ready -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            Strings.t("update_available").format(s.manifest.version),
                            style = MaterialTheme.typography.caption,
                        )
                        Button(onClick = { updateVm.installNow() }) {
                            Text(Strings.t("update_install_now"))
                        }
                        TextButton(onClick = { updateVm.openDownloadPage() }) {
                            Text(Strings.t("update_open_page"))
                        }
                    }
                    UpdateState.Installing -> Text(
                        Strings.t("update_installing"),
                        style = MaterialTheme.typography.caption,
                    )
                    is UpdateState.Error -> InlineMessageBanner(
                        text = Strings.t("update_error").format(s.message),
                        kind = MessageKind.Error,
                        details = s.raw,
                    )
                    UpdateState.Idle -> Unit
                }
            }
        }
    }
}

private fun zipDirectory(sourceDir: File, zipFile: File) {
    val files = sourceDir.listFiles()?.toList().orEmpty()
    ZipOutputStream(zipFile.outputStream().buffered()).use { zos ->
        files.filter { it.isFile }.forEach { f ->
            zos.putNextEntry(ZipEntry(f.name))
            f.inputStream().use { it.copyTo(zos) }
            zos.closeEntry()
        }
    }
}

private fun fmtBytes(bytes: Long): String =
    if (bytes < 1024L * 1024) "%d KB".format(bytes / 1024)
    else "%d MB".format(bytes / (1024 * 1024))
