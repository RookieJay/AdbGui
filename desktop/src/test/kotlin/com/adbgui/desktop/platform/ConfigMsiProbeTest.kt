package com.adbgui.desktop.platform

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ConfigMsiProbeTest {
    @Test fun missing_config_msi_is_healthy() {
        val root = Files.createTempDirectory("probe-root").toFile()
        assertNull(ConfigMsiProbe.blocked(java.io.File(root, "Config.Msi")) { true })
    }

    @Test fun writable_config_msi_is_healthy() {
        val root = Files.createTempDirectory("probe-root").toFile()
        val configMsi = java.io.File(root, "Config.Msi").apply { mkdirs() }
        assertNull(ConfigMsiProbe.blocked(configMsi) { true })
    }

    @Test fun unwritable_config_msi_is_reported() {
        // 模拟 2026-12-15 的现场：目录存在但当前用户无写权限（真实 ACL 无法在单测构造）
        val root = Files.createTempDirectory("probe-root").toFile()
        val configMsi = java.io.File(root, "Config.Msi").apply { mkdirs() }
        assertEquals(configMsi.path, ConfigMsiProbe.blocked(configMsi) { false })
    }

    @Test fun plain_file_named_config_msi_is_ignored() {
        val root = Files.createTempDirectory("probe-root").toFile()
        val file = java.io.File(root, "Config.Msi").apply { createNewFile() }
        assertNull(ConfigMsiProbe.blocked(file) { false })
    }
}