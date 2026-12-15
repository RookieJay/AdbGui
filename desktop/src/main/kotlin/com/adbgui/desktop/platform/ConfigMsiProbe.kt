package com.adbgui.desktop.platform

import java.io.File

/**
 * 检测安装盘卷根的 `<盘符>\Config.Msi` 是否被 ACL 锁死（当前用户不可写）。
 *
 * 该目录存在但当前用户不可写时，非提升的覆盖安装/升级会给每个回滚备份文件设置安全描述符
 * 失败，逐文件弹 Error 1926（2026-12-15 取证：本机 D:\Config.Msi 由提权事务残留，
 * 见 CHANGELOG「覆盖安装 Error 1926 风暴」节）。修复 = 管理员删除该目录。
 * 健康机器上目录不存在、或是可写的 → null。
 */
object ConfigMsiProbe {
    fun blocked(): String? {
        val installDir = InstalledDir.detect() ?: return null
        val root = File(installDir).toPath().root?.toFile() ?: return null
        return blocked(File(root, "Config.Msi")) { it.canWrite() }
    }

    /** @param isWritable 可由测试注入以模拟 ACL 拒绝（Windows ACL 无法在单测里可靠构造） */
    fun blocked(configMsi: File, isWritable: (File) -> Boolean): String? =
        if (configMsi.isDirectory && !isWritable(configMsi)) configMsi.path else null
}