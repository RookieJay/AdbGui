package com.adbgui.desktop.ui

import com.adbgui.core.adb.AdbProcessResult
import com.adbgui.core.adb.CommandRunner
import com.adbgui.core.adb.FakeAdbProcessRunner
import com.adbgui.core.device.IDeviceTracker
import com.adbgui.core.device.LogcatController
import com.adbgui.core.device.LogcatRecordingManager
import com.adbgui.core.device.LogcatStatus
import com.adbgui.core.device.ManualRecordState
import com.adbgui.core.device.RecordState
import com.adbgui.core.domain.AdbBinary
import com.adbgui.core.domain.AdbSource
import com.adbgui.core.domain.DeviceSnapshot
import com.adbgui.core.domain.DeviceStatus
import com.adbgui.core.log.NoopLogger
import com.adbgui.core.settings.Settings
import com.adbgui.core.settings.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import java.nio.file.Files
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LogcatViewModelTest {
    private val adb = AdbBinary("adb", AdbSource.PATH)

    private class FakeTracker(
        initial: List<DeviceSnapshot> = emptyList(),
    ) : IDeviceTracker {
        override val devices = MutableStateFlow(initial)
    }

    private fun controller(
        runner: FakeAdbProcessRunner, scope: CoroutineScope,
    ): LogcatController {
        val cmd = CommandRunner({ adb }, runner, NoopLogger, scope, CommandRunner.AdbServerStarter {})
        return LogcatController(cmd, NoopLogger, scope, ringCap = 5)
    }

    private fun recordingManager(
        runner: FakeAdbProcessRunner, scope: CoroutineScope,
    ): LogcatRecordingManager {
        val cmd = CommandRunner({ adb }, runner, NoopLogger, scope, CommandRunner.AdbServerStarter {})
        val dir = Files.createTempDirectory("adbgui-rec")
        return LogcatRecordingManager(
            cmd, FakeTracker(listOf(DeviceSnapshot("abc", DeviceStatus.ONLINE))),
            SettingsStore(dir, io = Dispatchers.Unconfined),
            com.adbgui.core.device.DeviceHistoryStore(dir, clock = { 0L }, io = Dispatchers.Unconfined),
            NoopLogger, scope, dir, io = Dispatchers.Unconfined,
        )
    }

    private fun repo(
        runner: FakeAdbProcessRunner, scope: CoroutineScope,
    ): com.adbgui.core.device.DeviceRepository {
        val cmd = CommandRunner({ adb }, runner, NoopLogger, scope, CommandRunner.AdbServerStarter {})
        val tracker = FakeTracker()
        val history = com.adbgui.core.device.DeviceHistoryStore(
            Files.createTempDirectory("adbgui-hist"), clock = { 0L }, io = Dispatchers.Unconfined,
        )
        return com.adbgui.core.device.DeviceRepository(tracker, history, cmd, NoopLogger, scope)
    }

    private fun store(): SettingsStore {
        val dir = Files.createTempDirectory("adbgui-settings")
        return SettingsStore(dir, io = Dispatchers.Unconfined)
    }

    @Test fun selected_serial_change_starts_logcat_and_lines_flow() = runTest {
        val runner = FakeAdbProcessRunner()
        runner.setStreamLines(listOf("08-17 10:23:45.100  100  200 I Tag: hi"))
        val cmd = CommandRunner({ adb }, runner, NoopLogger, this, CommandRunner.AdbServerStarter{})
        val controller = LogcatController(cmd, NoopLogger, this, ringCap = 5)
        val selected = MutableStateFlow<String?>(null)
        val vm = LogcatViewModel(controller, recordingManager(runner, backgroundScope),
            repo(runner, backgroundScope), store(), selected, MutableStateFlow(true), this)
        vm.onPageEntered()
        // emulate auto-select
        selected.value = "abc"
        advanceUntilIdle()
        assertEquals(1, vm.lines.value.size)
        vm.stop()
        controller.stop()
    }

    @Test fun pause_resume_clear_forward_to_controller() = runTest {
        val runner = FakeAdbProcessRunner()
        runner.setStreamLines(listOf("08-17 10:23:45.100  100  200 I Tag: hi"))
        val cmd = CommandRunner({ adb }, runner, NoopLogger, this, CommandRunner.AdbServerStarter{})
        val controller = LogcatController(cmd, NoopLogger, this, ringCap = 5)
        val selected = MutableStateFlow("abc")
        val vm = LogcatViewModel(controller, recordingManager(runner, backgroundScope),
            repo(runner, backgroundScope), store(), selected, MutableStateFlow(true), this)
        vm.onPageEntered()
        advanceUntilIdle()
        assertEquals(com.adbgui.core.device.LogcatStatus.RUNNING, controller.status.value)
        vm.pause()
        assertEquals(com.adbgui.core.device.LogcatStatus.PAUSED, controller.status.value)
        vm.resume()
        assertEquals(com.adbgui.core.device.LogcatStatus.RUNNING, controller.status.value)
        vm.clear()
        advanceUntilIdle()
        assertEquals(0, vm.lines.value.size)
        vm.stop(); controller.stop()
    }

    @Test fun fixLogcat_runs_setprop_and_restarts_stream_clears_error() = runTest {
        val runner = FakeAdbProcessRunner()
        runner.setStreamLines(listOf("08-17 10:23:45.100  100  200 I Tag: hi"))
        runner.whenArgsContains(
            listOf("shell", "setprop persist.sys.logd.level V; stop logd; start logd"),
            AdbProcessResult(0, "", ""),
        )
        val cmd = CommandRunner({ adb }, runner, NoopLogger, this, CommandRunner.AdbServerStarter{})
        val controller = LogcatController(cmd, NoopLogger, this, ringCap = 5)
        val selected = MutableStateFlow("abc")
        val vm = LogcatViewModel(controller, recordingManager(runner, backgroundScope),
            repo(runner, backgroundScope), store(), selected, MutableStateFlow(true), this)
        advanceUntilIdle()
        vm.fixLogcat()
        advanceUntilIdle()
        // The fix shell command went out. runs is List<List<String>> (argv per run); check substring.
        assertTrue(runner.runs.any { args -> args.any { it.contains("setprop persist.sys.logd.level V") } })
        // No error surfaced; fixing flag cycled back to false.
        assertNull(vm.fixError.value)
        assertEquals(false, vm.fixing.value)
        vm.stop(); controller.stop()
    }

    @Test fun fixLogcat_surfaces_error_when_command_fails() = runTest {
        val runner = FakeAdbProcessRunner()
        runner.setStreamLines(listOf("08-17 10:23:45.100  100  200 I Tag: hi"))
        runner.whenArgsContains(
            listOf("shell", "setprop persist.sys.logd.level V; stop logd; start logd"),
            AdbProcessResult(1, "", "setprop: permission denied"),
        )
        val cmd = CommandRunner({ adb }, runner, NoopLogger, this, CommandRunner.AdbServerStarter{})
        val controller = LogcatController(cmd, NoopLogger, this, ringCap = 5)
        val selected = MutableStateFlow("abc")
        val vm = LogcatViewModel(controller, recordingManager(runner, backgroundScope),
            repo(runner, backgroundScope), store(), selected, MutableStateFlow(true), this)
        advanceUntilIdle()
        vm.fixLogcat()
        advanceUntilIdle()
        assertNotNull(vm.fixError.value)
        assertEquals(false, vm.fixing.value)
        vm.stop(); controller.stop()
    }

    @Test fun exportFull_writes_dumped_lines_to_file_and_tracks_progress() = runTest {
        // -d full dump: stream two lines via once-mode, write matching (all-level default) raw
        // lines to the file, track progress per line, clear exporting on completion.
        val runner = FakeAdbProcessRunner()
        runner.setStreamLinesOnce(listOf(
            "08-17 10:23:45.100  100  200 I Tag: one",
            "08-17 10:23:45.200  100  201 E Tag: two",
        ))
        val cmd = CommandRunner({ adb }, runner, NoopLogger, this, CommandRunner.AdbServerStarter{})
        val controller = LogcatController(cmd, NoopLogger, this, ringCap = 5)
        val selected = MutableStateFlow("abc")
        val vm = LogcatViewModel(controller, recordingManager(runner, backgroundScope),
            repo(runner, backgroundScope), store(), selected, MutableStateFlow(true), this)
        val tmp = Files.createTempFile("logcat-export", ".txt")
        vm.exportFull(tmp.toString())
        advanceUntilIdle()
        val content = Files.readString(tmp)
        assertTrue(content.contains("Tag: one"))
        assertTrue(content.contains("Tag: two"))
        assertEquals(2L, vm.exportProgress.value)
        assertEquals(false, vm.exporting.value)
        assertNull(vm.exportError.value)
        vm.stop(); controller.stop()
    }

    @Test fun exportFull_surfaces_error_when_no_device_selected() = runTest {
        val runner = FakeAdbProcessRunner()
        val cmd = CommandRunner({ adb }, runner, NoopLogger, this, CommandRunner.AdbServerStarter{})
        val controller = LogcatController(cmd, NoopLogger, this, ringCap = 5)
        val selected = MutableStateFlow(null)
        val vm = LogcatViewModel(controller, recordingManager(runner, backgroundScope),
            repo(runner, backgroundScope), store(), selected, MutableStateFlow(false), this)
        val tmp = Files.createTempFile("logcat-export", ".txt")
        vm.exportFull(tmp.toString())
        advanceUntilIdle()
        assertNotNull(vm.exportError.value)
        assertEquals(false, vm.exporting.value)
        vm.stop(); controller.stop()
    }

    @Test fun no_load_before_page_entered() = runTest {
        val runner = FakeAdbProcessRunner()
        runner.setStreamLines(listOf("08-17 10:23:45.100  100  200 I Tag: hi"))
        val cmd = CommandRunner({ adb }, runner, NoopLogger, this, CommandRunner.AdbServerStarter{})
        val controller = LogcatController(cmd, NoopLogger, this, ringCap = 5)
        val selected = MutableStateFlow<String?>("abc")
        val vm = LogcatViewModel(controller, recordingManager(runner, backgroundScope),
            repo(runner, backgroundScope), store(), selected, MutableStateFlow(true), this)
        advanceUntilIdle()
        assertEquals(0, vm.lines.value.size, "must not stream before the page is entered")
        vm.stop(); controller.stop()
    }

    @Test fun page_entered_starts_stream() = runTest {
        val runner = FakeAdbProcessRunner()
        runner.setStreamLines(listOf("08-17 10:23:45.100  100  200 I Tag: hi"))
        val cmd = CommandRunner({ adb }, runner, NoopLogger, this, CommandRunner.AdbServerStarter{})
        val controller = LogcatController(cmd, NoopLogger, this, ringCap = 5)
        val selected = MutableStateFlow<String?>("abc")
        val vm = LogcatViewModel(controller, recordingManager(runner, backgroundScope),
            repo(runner, backgroundScope), store(), selected, MutableStateFlow(true), this)
        vm.onPageEntered()
        advanceUntilIdle()
        assertEquals(1, vm.lines.value.size)
        vm.stop(); controller.stop()
    }

    @Test fun serial_becomes_null_stops_stream() = runTest {
        // 修 CHANGELOG 记的既有债：今天 `it?.let{}` 跳过 null，旧设备的流会残留。
        val runner = FakeAdbProcessRunner()
        runner.setStreamLines(listOf("08-17 10:23:45.100  100  200 I Tag: hi"))
        val cmd = CommandRunner({ adb }, runner, NoopLogger, this, CommandRunner.AdbServerStarter{})
        val controller = LogcatController(cmd, NoopLogger, this, ringCap = 5)
        val selected = MutableStateFlow<String?>("abc")
        val vm = LogcatViewModel(controller, recordingManager(runner, backgroundScope),
            repo(runner, backgroundScope), store(), selected, MutableStateFlow(true), this)
        vm.onPageEntered(); advanceUntilIdle()
        assertEquals(LogcatStatus.RUNNING, vm.status.value)
        selected.value = null
        advanceUntilIdle()
        assertEquals(LogcatStatus.IDLE, vm.status.value, "deselecting must stop the stream")
        vm.stop(); controller.stop()
    }

    @Test fun startRecording_without_device_sets_inline_error() = runTest {
        val runner = FakeAdbProcessRunner()
        val vm = LogcatViewModel(controller(runner, backgroundScope),
            recordingManager(FakeAdbProcessRunner(), backgroundScope),
            repo(runner, backgroundScope), store(),
            MutableStateFlow(null), MutableStateFlow(false), backgroundScope)
        vm.startRecording()
        assertEquals(true, vm.recordError.value != null)
        assertEquals(ManualRecordState.Idle, vm.manualRecord.value)
    }

    @Test fun start_stop_recording_transitions_manual_state() = runTest {
        val runner = FakeAdbProcessRunner(); runner.setStreamLines(listOf("08-17 10:23:45.100  100  200 I T: m"))
        val rec = recordingManager(runner, this)
        val serial = MutableStateFlow("abc")
        val vm = LogcatViewModel(controller(runner, this),
            rec, repo(runner, backgroundScope), store(), serial, MutableStateFlow(true), this)
        vm.startRecording()
        advanceUntilIdle()
        assertTrue(vm.manualRecord.value is ManualRecordState.Recording)
        vm.stopRecording()
        advanceUntilIdle()
        val st = vm.manualRecord.value
        assertTrue(st is ManualRecordState.Stopped)
        assertEquals("user", st.reason)
        vm.stop()
        rec.stop()
        advanceUntilIdle()
    }

    @Test fun manualStoppedFile_fires_once_per_real_stop_only() = runTest {
        // UI"停止后自动弹定位"只认 Recording→Stopped 边沿：起录（含紧接上次结束的
        // 第二次起录）不发，页面重进（新 collector 收到残留 Stopped 态）也不发。
        val runner = FakeAdbProcessRunner(); runner.setStreamLines(listOf("08-17 10:23:45.100  100  200 I T: m"))
        val rec = recordingManager(runner, this)   // manager 须挂在 test scope：backgroundScope 下 recorder 协程不随 advanceUntilIdle 推进
        val serial = MutableStateFlow("abc")
        val vm = LogcatViewModel(controller(runner, this),
            rec, repo(runner, backgroundScope), store(), serial, MutableStateFlow(true), this)
        val events = mutableListOf<java.nio.file.Path>()
        val job = launch { vm.manualStoppedFile.collect { events.add(it) } }
        advanceUntilIdle()
        assertEquals(0, events.size, "挂上 collector（页面进入）不得发事件")
        vm.startRecording()
        advanceUntilIdle()
        assertEquals(0, events.size, "起录不得发事件")
        vm.stopRecording()
        advanceUntilIdle()
        assertEquals(1, events.size, "真实结束发一次")
        vm.startRecording()   // 紧接上次结束的第二次起录
        advanceUntilIdle()
        assertEquals(1, events.size, "第二次起录不得再发（不再重弹上次文件位置）")
        vm.stopRecording()
        advanceUntilIdle()
        assertEquals(2, events.size, "第二次真实结束再发一次")
        job.cancel()
        val events2 = mutableListOf<java.nio.file.Path>()
        val job2 = launch { vm.manualStoppedFile.collect { events2.add(it) } }   // 模拟页面重进
        advanceUntilIdle()
        assertEquals(0, events2.size, "页面重进（残留 Stopped 态）不得发事件")
        job2.cancel()
        vm.stop(); rec.stop()
        advanceUntilIdle()
    }

    @Test fun latestRecordingFile_returns_newest_log_and_null_when_empty() = runTest {
        // 常驻定位按钮数据源（点击时实时取，不缓存）：目录有文件 → 最新 .log；空 → null（UI 转而打开目录）
        val runner = FakeAdbProcessRunner()
        val rec = recordingManager(runner, backgroundScope)
        val autoDir = rec.recordingsDir.resolve("auto")
        Files.createDirectories(autoDir)
        val older = autoDir.resolve("a.log"); older.writeText("x")
        val newer = autoDir.resolve("b.log"); newer.writeText("x")
        newer.toFile().setLastModified(System.currentTimeMillis() + 60_000L)
        val vm = LogcatViewModel(controller(runner, backgroundScope),
            rec, repo(runner, backgroundScope), store(),
            MutableStateFlow("abc"), MutableStateFlow(true), backgroundScope)
        advanceUntilIdle()
        assertEquals(newer, vm.latestRecordingFile())
        rec.stop()
        advanceUntilIdle()
    }

    @Test fun loadPackages_forwards_repository_and_caches() = runTest {
        val runner = FakeAdbProcessRunner()
        runner.whenArgsContains(listOf("pm", "list", "-f"),
            AdbProcessResult(0, "package:/data/app/com.foo-1/base.apk=com.foo\n", ""))
        runner.whenArgsContains(listOf("packages", "-s"), AdbProcessResult(0, "", ""))
        val selected = MutableStateFlow<String?>("abc")
        val testVm = LogcatViewModel(controller(runner, this), recordingManager(runner, backgroundScope),
            repo(runner, backgroundScope), store(), selected, MutableStateFlow(true), this)
        testVm.loadPackages(); advanceUntilIdle()
        assertEquals(1, testVm.packages.value?.size)
        assertEquals("com.foo", testVm.packages.value!![0].name)
        val runsBefore = runner.runs.size
        testVm.loadPackages()   // 已缓存，不再发 adb
        advanceUntilIdle()
        assertEquals(runsBefore, runner.runs.size)
        testVm.stop()
    }

    @Test fun loadPackages_failure_sets_inline_error_and_retries_on_next_call() = runTest {
        val runner = FakeAdbProcessRunner()
        runner.setDefault(AdbProcessResult(1, "", "boom"))
        val selected = MutableStateFlow<String?>("abc")
        val testVm = LogcatViewModel(controller(runner, this), recordingManager(runner, backgroundScope),
            repo(runner, backgroundScope), store(), selected, MutableStateFlow(true), this)
        testVm.loadPackages(); advanceUntilIdle()
        assertNotNull(testVm.packagesError.value)
        assertNull(testVm.packages.value)
        runner.whenArgsContains(listOf("pm", "list", "-f"),
            AdbProcessResult(0, "package:/data/app/com.foo-1/base.apk=com.foo\n", ""))
        runner.whenArgsContains(listOf("packages", "-s"), AdbProcessResult(0, "", ""))
        testVm.loadPackages(); advanceUntilIdle()   // 失败后允许重试
        assertEquals("com.foo", testVm.packages.value?.get(0)?.name)
        testVm.stop()
    }

    @Test fun setFilters_persists_after_500ms_debounce() = runTest {
        val runner = FakeAdbProcessRunner()
        val st = store()
        val ctrl = controller(runner, backgroundScope)
        val testVm = LogcatViewModel(ctrl, recordingManager(runner, backgroundScope),
            repo(runner, backgroundScope), st, MutableStateFlow("abc"), MutableStateFlow(true), this)
        testVm.setFilters(com.adbgui.core.device.LogcatFilters(packageName = "com.foo", tagInclude = "T"))
        assertEquals(com.adbgui.core.settings.SavedLogcatFilters(), st.state.value.logcatFilters)  // 未到防抖窗口
        advanceTimeBy(600)
        advanceUntilIdle()
        assertEquals("com.foo", st.state.value.logcatFilters.packageName)
        assertEquals("T", st.state.value.logcatFilters.tagInclude)
        testVm.stop()
        ctrl.stop()
    }

    @Test fun initialFilters_restored_from_settings() = runTest {
        val st = store()
        st.save(Settings(
            logcatFilters = com.adbgui.core.settings.SavedLogcatFilters(
                levelSet = listOf("I"), packageName = "com.foo", tagExcludes = listOf("noise"))))
        val runner = FakeAdbProcessRunner()
        val testVm = LogcatViewModel(controller(runner, this), recordingManager(runner, backgroundScope),
            repo(runner, backgroundScope), st, MutableStateFlow("abc"), MutableStateFlow(true), this)
        assertEquals("com.foo", testVm.initialFilters.packageName)
        assertEquals(setOf(com.adbgui.core.domain.LogcatLevel.I), testVm.initialFilters.levelSet)
        assertEquals(listOf("noise"), testVm.initialFilters.tagExcludes)
        testVm.stop()
    }

    @Test fun setAutoRecord_persists_and_default_is_off() = runTest {
        val st = store()
        val runner = FakeAdbProcessRunner()
        val vm = LogcatViewModel(controller(runner, this), recordingManager(runner, backgroundScope),
            repo(runner, backgroundScope), st, MutableStateFlow("abc"), MutableStateFlow(true), this)
        // 默认关：不主动落盘；UI 初值与冷 Flow 当前值一致
        assertEquals(false, vm.autoRecordEnabled())
        assertEquals(false, vm.autoRecord.first())
        vm.setAutoRecord(true)
        advanceUntilIdle()
        assertEquals(true, st.state.value.logcatAutoRecord)
        vm.setAutoRecord(false)
        advanceUntilIdle()
        assertEquals(false, st.state.value.logcatAutoRecord)
        vm.stop()
    }
}
