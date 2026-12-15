package com.adbgui.desktop.platform

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertTrue

class JvmMdnsSocketSmokeTest {
    @Test
    fun open_receive_timeout_and_close_roundtrip() = runBlocking {
        val s = JvmMdnsSocket()
        try {
            // 5353 绑定成功（与 adb server / 系统 mDNS 守护进程共存靠 SO_REUSEADDR）。
            // 本机 5353 上随时可能有其他参与者的流量，不能断言"静默即 null"——只断言
            // 超时窗口返回 null 或收到一个结构上合法的 mDNS 报文（≥12 字节头）。
            val pkt = s.receive(200)
            if (pkt != null) assertTrue(pkt.size >= 12, "mDNS packet header must be ≥12 bytes")
        } finally { s.close() }
    }
}