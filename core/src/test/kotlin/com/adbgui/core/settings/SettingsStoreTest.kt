package com.adbgui.core.settings

import com.adbgui.core.domain.ScrcpyLaunchProfile
import com.adbgui.core.log.LogLevel
import kotlinx.coroutines.test.runTest
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SettingsStoreTest {
    private fun tmpDir(): Path = Files.createTempDirectory("adbgui-test")

    @Test
    fun load_returns_defaults_when_no_file() = runTest {
        val store = SettingsStore(tmpDir(), io = kotlinx.coroutines.Dispatchers.Unconfined)
        val s = store.load()
        assertNull(s.adbPathOverride)
        assertEquals(LogLevel.INFO, s.logLevel)
        assertEquals("system", s.theme)
    }

    @Test
    fun save_then_load_roundtrip() = runTest {
        val dir = tmpDir()
        val store = SettingsStore(dir)
        store.save(Settings(adbPathOverride = "/opt/adb", logLevel = LogLevel.DEBUG, theme = "dark", windowBounds = null))
        val loaded = SettingsStore(dir).load()
        assertEquals("/opt/adb", loaded.adbPathOverride)
        assertEquals(LogLevel.DEBUG, loaded.logLevel)
    }

    @Test
    fun corrupt_file_returns_defaults() = runTest {
        val dir = tmpDir()
        Files.writeString(dir.resolve("settings.json"), "{ not json")
        val s = SettingsStore(dir).load()
        assertNull(s.adbPathOverride)
    }

    @Test
    fun scrcpy_launch_defaults_when_no_file() = runTest {
        val s = SettingsStore(tmpDir(), io = kotlinx.coroutines.Dispatchers.Unconfined).load()
        assertEquals(ScrcpyLaunchProfile(), s.scrcpyLaunch)
    }

    @Test
    fun save_then_load_preserves_scrcpy_launch() = runTest {
        val dir = tmpDir()
        val store = SettingsStore(dir)
        val profile = ScrcpyLaunchProfile(
            maxSize = 1920, stayAwake = false, turnScreenOff = true,
            alwaysOnTop = true, fullscreen = true, maxFps = 60, noAudio = true,
            recordFolder = "/rec",
        )
        store.save(Settings(scrcpyLaunch = profile))
        val loaded = SettingsStore(dir).load()
        assertEquals(profile, loaded.scrcpyLaunch)
    }

    @Test
    fun logcat_ring_cap_default_and_round_trip() = runTest {
        val dir = Files.createTempDirectory("logcat-cap")
        val store = SettingsStore(dir, io = kotlinx.coroutines.Dispatchers.Unconfined)
        val default = store.load()
        assertEquals(50000, default.logcatRingCap)
        store.save(default.copy(logcatRingCap = 200000))
        val reloaded = store.load()
        assertEquals(200000, reloaded.logcatRingCap)
    }

    @Test
    fun logcat_auto_record_default_and_round_trip() = runTest {
        val dir = Files.createTempDirectory("logcat-auto")
        val store = SettingsStore(dir, io = kotlinx.coroutines.Dispatchers.Unconfined)
        // Old-format JSON without logcatAutoRecord key → default false (off unless the user opts in)
        val oldJson = """{"logcatRingCap": 50000}"""
        Files.writeString(dir.resolve("settings.json"), oldJson)
        val loaded = store.load()
        assertEquals(false, loaded.logcatAutoRecord)
        // Save with explicit true + reload → round-trips as true
        store.save(loaded.copy(logcatAutoRecord = true))
        val reloaded = SettingsStore(dir, io = kotlinx.coroutines.Dispatchers.Unconfined).load()
        assertEquals(true, reloaded.logcatAutoRecord)
    }

    @Test
    fun update_settings_default_and_round_trip() = runTest {
        val dir = Files.createTempDirectory("upd")
        val store = SettingsStore(dir, io = kotlinx.coroutines.Dispatchers.Unconfined)
        val default = store.load()
        assertEquals("github-official", default.update.sourceId)
        assertNull(default.update.lastCheckAt)
        // defaults
        assertTrue(default.update.checkOnStartup)
        assertNull(default.update.dismissedVersion)
        assertNull(default.update.readyMsiPath)
        assertNull(default.update.readyVersion)
        assertNull(default.update.readySha256)
        assertEquals("", default.update.customManifestUrl)
        store.save(default.copy(update = default.update.copy(
            sourceId = "github-mirror", lastCheckAt = "2026-09-03T10:00:00Z",
            checkOnStartup = false, dismissedVersion = "1.1.0",
            readyMsiPath = "/tmp/x.msi", readyVersion = "1.1.0", readySha256 = "abc")))
        val reloaded = store.load()
        assertEquals("github-mirror", reloaded.update.sourceId)
        assertEquals("2026-09-03T10:00:00Z", reloaded.update.lastCheckAt)
        assertEquals(false, reloaded.update.checkOnStartup)
        assertEquals("1.1.0", reloaded.update.dismissedVersion)
        assertEquals("/tmp/x.msi", reloaded.update.readyMsiPath)
        assertEquals("1.1.0", reloaded.update.readyVersion)
        assertEquals("abc", reloaded.update.readySha256)
    }

    @Test
    fun logcat_recording_config_default_and_round_trip() = runTest {
        val dir = Files.createTempDirectory("logcat-rec-cfg")
        // 旧格式 JSON（无新字段）→ 默认值
        Files.writeString(dir.resolve("settings.json"), """{"logcatRingCap": 50000}""")
        val store = SettingsStore(dir, io = kotlinx.coroutines.Dispatchers.Unconfined)
        val loaded = store.load()
        assertNull(loaded.logcatRecordingsDir)
        assertEquals(500, loaded.logcatRecordingMaxTotalMb)
        store.save(loaded.copy(logcatRecordingsDir = "D:/logs", logcatRecordingMaxTotalMb = 2000))
        val reloaded = SettingsStore(dir, io = kotlinx.coroutines.Dispatchers.Unconfined).load()
        assertEquals("D:/logs", reloaded.logcatRecordingsDir)
        assertEquals(2000, reloaded.logcatRecordingMaxTotalMb)
    }

    @Test
    fun update_settings_custom_manifest_url_round_trips() = runTest {
        val dir = Files.createTempDirectory("upd-custom")
        val store = SettingsStore(dir, io = kotlinx.coroutines.Dispatchers.Unconfined)
        val s = store.load().copy(update = UpdateSettings(
            sourceId = "custom", customManifestUrl = "http://127.0.0.1:8000/latest.json"))
        store.save(s)
        val reloaded = SettingsStore(dir, io = kotlinx.coroutines.Dispatchers.Unconfined).load()
        assertEquals("custom", reloaded.update.sourceId)
        assertEquals("http://127.0.0.1:8000/latest.json", reloaded.update.customManifestUrl)
    }

    @Test
    fun auto_reconnect_default_and_round_trip() = runTest {
        val dir = Files.createTempDirectory("auto-reconnect")
        val store = SettingsStore(dir, io = kotlinx.coroutines.Dispatchers.Unconfined)
        // Old-format JSON without autoReconnect key → default true
        val oldJson = """{"logcatRingCap": 50000}"""
        Files.writeString(dir.resolve("settings.json"), oldJson)
        val loaded = store.load()
        assertEquals(true, loaded.autoReconnect)
        // Save with explicit false + reload → round-trips as false
        store.save(loaded.copy(autoReconnect = false))
        val reloaded = SettingsStore(dir, io = kotlinx.coroutines.Dispatchers.Unconfined).load()
        assertEquals(false, reloaded.autoReconnect)
    }

    @Test
    fun logcat_filters_roundtrip() = runTest {
        val dir = tmpDir()
        val store = SettingsStore(dir)
        val saved = com.adbgui.core.settings.SavedLogcatFilters(
            levelSet = listOf("I", "W"), tagInclude = "Tag", tagExcludes = listOf("noise", "chatty"),
            text = "hello", textIsRegex = true, packageName = "com.foo",
        )
        store.save(Settings(logcatFilters = saved))
        assertEquals(saved, SettingsStore(dir).load().logcatFilters)
    }

    @Test
    fun settings_json_without_logcat_filters_loads_default() = runTest {
        val dir = tmpDir()
        // 旧版本 settings.json 没有该字段 → 默认值（向后兼容）
        Files.writeString(dir.resolve("settings.json"), """{"adbPathOverride":"/opt/adb"}""")
        assertEquals(com.adbgui.core.settings.SavedLogcatFilters(),
            SettingsStore(dir).load().logcatFilters)
    }
}
