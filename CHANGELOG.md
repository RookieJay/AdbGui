# Changelog — ADB GUI

记录 v1 的功能、真机测试发现并修复的问题、以及后续增强。便于排查与维护。
设计依据：`docs/superpowers/specs/2026-08-14-adb-gui-design.md`。

## v2 — 2026-12-18 自动录制 logcat 到电脑改为默认关，Logcat 页加开关

- **行为变更**：设备上线后自动在后台把 logcat 落盘（"行车记录仪"）改为**默认关闭**（`Settings.logcatAutoRecord` 默认 `false`），需要时再打开。手动录制（红点按钮）和"导出"不受影响。
- **Logcat 页新增开关**：工具栏下方一行"自动录制到电脑"开关，与设置页「自动录制设备日志」是同一设置项、状态互相同步；原有的"后台录制中"提示并入该行（仍在录时显示，点击打开录制目录）。悬停显示说明（应用需保持运行、保留 7 天、单文件 100 MB 轮转）。
- **已有安装**：旧版本已把 `true` 显式写进 `settings.json`，升级后沿用已存的值——想关掉在 Logcat 页或设置页关一次即可。
- 测试：`SettingsStoreTest`（缺字段的旧配置 → 默认 false；true/false 往返）、`LogcatRecordingManagerTest.auto_record_off_by_default_starts_nothing_until_enabled`、`LogcatViewModelTest.setAutoRecord_persists_and_default_is_off`；其余 auto 用例改为显式打开开关。

## v2 — 2026-12-15 技术债清理（录制 / mDNS / 仓库拆分）

集中清掉 v2 各轮终审遗留的 can-ride 项。均按 CLAUDE.md 走 TDD（先红后绿），`:core:test` + `:desktop:test` 全绿。

- **mDNS 幽灵服务**（`MdnsScanner`）：`stop()` 立即清空 `services`；`start()` 在新会话开头清空 `seen` 表——重启后在 30s 过期窗口内不再复活上一会话发现的服务。`knownHosts` 中的空 host 不再触发单播探测。测试：`stop_clears_services_and_restart_does_not_revive_stale_ones`、`blank_known_hosts_are_not_probed`。
- **录制状态诚实性**（`LogcatRecorder` / `LogcatRecordingManager`）：重连成功后清掉上次断流留下的 `RecordState.error`；写失败的 auto recorder 从 `autoStates`/内部映射移除（"后台录制中" chip 不再说谎，后续设备状态变化可正常重启录制）；`start()` 幂等补测试。热路径的 `DateTimeFormatter`/`Regex` 提升为 companion 常量；写缓冲 8KB → 64KB（UTF-8 语义不变）。
- **关窗丢尾**（`Main.kt`）：`onCloseRequest` 用 `runBlocking` 调新增的 `LogcatRecordingManager.shutdown()`，同步等全部 recorder flush+close——关闭应用不再丢最后 ≤1s/8KB 的行。`stop()` 保持 fire-and-forget（运行时停止用），`shutdown()` 仅供退出路径。
- **DeviceRepository 拆分**：mDNS 发布 + 已知设备自动连接 + in-flight 去重移到 `MdnsAutoConnector`，文件 389 → 348 行。纯提取，行为不变（既有 `DeviceRepositoryTest` mDNS 用例覆盖）。
- **fixture 更名**：`mdns_adb_unidentified.*` 实为手机 `_adb-tls-connect` 报文 → `mdns_response_tls_connect_pjd110.*`（文件名不再与内容不符）。
- **flaky 测试**：`JvmMdnsSocketSmokeTest` 原先断言 200ms 窗口内 `receive` 必为 null，本机 5353 上任何其他 mDNS 参与者发包即挂；改为"返回 null 或结构合法的报文头"，不再依赖网络静默。
- **未做（不属清理）**：`mergeOnConnect` O(n²)（N 小，无实际影响）；mDNS bind 失败的临时端口 fallback（spec §4.1 功能缺口，需新 spec）；录制中 adb 断流错误不可见（`RecordState` 无 UI 面，属功能）。

## v2 — 2026-12-15 文件/目录选择器换回现代 Explorer 风格（带地址栏，可直接输入路径）

症状：设置页「浏览」、APK 安装、导出/保存等所有选择器都是老式对话框（"Look in:" 下拉 + 逐级点击），没有顶部可直接输入/粘贴完整路径的地址栏。

- **根因**：`FileDialogs` 在 2026-08-27 退回 AWT `FileDialog`（Windows 上即 `GetOpenFileName` 旧公共对话框）+ `JFileChooser`（目录），两者都没有可编辑地址栏。当时退回是因为手写 `IFileOpenDialog` COM 方案崩溃——现在查明是三处错误常量/调用：`GetResult` 用了槽位 26（实际 20）、`SHCreateItemFromParsingName` 传 `IID_IUnknown`（返回的指针 vtable 不是 `IShellItem`，调用即崩）、`IShellItemArray::GetItemAt` 多传了一个 `REFIID`（该接口只收 `(index, out)`，多出的参数被当成输出指针写坏内存）。
- **修复**：新增 `WinComDialog`（原生 COM 绑定）+ `WindowsFilePicker`（三条流程），`FileDialogs` 在 Windows x64 上优先走现代对话框，任何失败都在**显示前**回退旧对话框（显示后失败只返回空结果，不会弹第二次）；非 Windows/32 位保持原路径。`pickDirectory` 用 `FOS_PICKFOLDERS`，`pickFiles` 用 `FOS_ALLOWMULTISELECT` + `GetResults/IShellItemArray`，APK 选择带 `*.apk` 过滤器。
- **起始定位**：`SetFolder` 只接受已存在目录——目标目录尚未创建（如录像目录）时现在沿父链退到**最近已存在的祖先**；目标本身是文件时用 `SetFileName` 预选中文件名（打开）/预填导出名（保存）；设置页 ADB / scrcpy 未填覆盖路径时，浏览从**当前实际生效**的二进制路径开始，而不是系统默认位置。
- **常量取证（不靠记忆）**：CLSID 从本机 `HKCR\CLSID` 读出——"File Open Dialog" = `{DC1C5A9C-…}`，"File Save Dialog" = `{C0B4E2F3-…}`（网上常见的 `{C0A651F5-…}` 在本机未注册）；IID 与 vtable 声明顺序取自 mingw-w64 `shobjidl.h`；随后用独立探针把 open / save / folder / 多选四种模式连同 `Show` 的取消与确认路径全部跑通（`GetResult` 返回真实路径、`GetResults` 返回选中项）后才落码。
- **验证**：`:desktop:compileKotlin` 通过，`:desktop:test` 全绿。老对话框保留为兜底，不会出现"打不开选择器"。

## v2 — 2026-12-15 覆盖安装 Error 1926 风暴：`<盘符>\Config.Msi` ACL 是根因

症状：覆盖安装（应用内升级或手动装新 MSI）逐文件弹 `Error 1926. Could not set file security for file '<盘符>\Config.Msi\*.rbf'`（Error 5 / 1307），安装最终能完成，但对话框风暴持续了几周。2026-09-22 的修复只覆盖「同版本维护重装」，跨版本升级这条路径没被覆盖。

**取证（2026-12-15）**：事件日志 `MsiInstaller` 11926 —— 2026-09-30 15:41 一次卸载重试产生 204 条（Error 5），2026-11-16 10:49 应用内升级到 1.3.1 产生上百条（Error 1307），两次安装最终都 status 0。本机 `D:\Config.Msi` 存在（2026-09-30 15:41:39 创建），但当前用户**连读 ACL / 写文件都被拒绝**，目录内 614 个 `.rbf` 残留。`D:\` 根 ACL 对 `Authenticated Users` 有 Modify —— 说明这个目录不该是普通用户写不进去的。

**根因**：该卷根的 `Config.Msi` 被提升（管理员）上下文的安装事务留下只授权 Administrators 组的 ACL。此后非提升的 per-user 安装/升级在备份被覆盖文件时必须往该目录写 `.rbf` 并给每个备份设置安全描述符——非提升令牌里 Administrators 是 deny-only → 逐文件 `Error 1926`。上一次的「同版本重装」都是 1926，这次的跨版本升级走了同一条备份路径。安装本身不失败（1926 是非致命警告），失败的是体验。

- **修复 A（代码）**：`MsiUpgrader.buildParameters` 追加 `MSIFASTINSTALL=7`（NoRestorePoint|DisableRollback|ReduceFileIo，Windows Installer 5.0+）。DisableRollback 使 Installer 不产生回滚备份文件，从机制上绕开 `Config.Msi`；顺带省去还原点与冗余 IO。代价：安装中途失败不可回滚——per-user 小应用可接受（重装即可）。`MsiUpgraderTest` 全部断言更新 + 新增一例回归说明该根因；`:core:test` + `:desktop:test` 全绿。
- **修复 B（运维，一次性，需管理员）**：删除僵尸 `D:\Config.Msi`（614 个 `.rbf` + 目录）。确认无进行中安装事务（无 `Installer\InProgress`、无 msiexec 进程）、无挂起重启，`dir /a` 可列目录、内容均为历史事务遗留备份，删除安全。之后 Installer 会以当前用户身份重建，ACL 正常。
- **注意**：手动双击 MSI 覆盖安装不经过应用的 `MsiUpgrader`，拿不到 `MSIFASTINSTALL=7`，仍依赖清理 B；清理完成前手动安装仍会出现 1926。另外，任何软件以管理员身份在本盘安装后都可能再次重建坏 ACL 的 `Config.Msi`——届时同样删掉即可。

## v2 — 2026-11-04 手动断开的设备被自动回连复活（用户意图抑制）

用户点「断开」后设备 5 秒内被 `WirelessReconnector` 自动连回（更早还叠加 mDNS 路径 10 秒内复活）。根因：`DeviceRepository.disconnect` 只透传 `adb disconnect`，不留任何状态；两条自动连接路径都只看「设备不在线 + 在历史里」，无法区分「掉线待救」与「用户主动断开」——而手机无线调试端口始终在监听，谁 connect 都成功。

- **修复**：`DeviceRepository` 新增 `@Volatile userDisconnectedEndpoints`（`ip:port` 内存集合）：`disconnect()` 成功记入；`WirelessReconnector` 与 mDNS 自动连接路径（`handleMdnsServices`）跳过命中的端点；`connectWireless()`（UI 手动点「连接」）清除该端点抑制——手动重连即重新表达意图，之后掉线恢复自动重连；应用重启自然复位（仅内存态，不落盘）。发现列表（`discovered`）不受影响，只是不自动连。日志可查证：`user disconnected <ip:port> — auto-reconnect suppressed until manual reconnect`。
- **连带修复（死开关）**：mDNS 自动连接路径原本完全不受设置页「无线设备自动重连」控制（`DeviceRepository` 构造时没接 settings，`autoReconnect` 开关只管 Layer 1）。现在 `DeviceRepository` 新增 `autoConnectEnabled` 回调（CompositionRoot 接 settings），mDNS 自动连接同样受开关控制；发现本身不被开关限制。
- **已知边界**：断开后若手机重启无线调试换新端口，新端点不在抑制名单里，mDNS 视为新发现自动连（spec 设计的端口漂移恢复路径）。若需按 deviceId 抑制整个设备（而非端点），待用户反馈再升级。
- **测试（TDD 红→绿）**：`WirelessReconnectorTest` 两例（断开后不重试 / 手动重连失败后恢复重试）、`DeviceRepositoryTest` 两例（mDNS 跳过已断开端点但 discovered 照常 / `autoConnectEnabled=false` 抑制 mDNS 自动连接）；`:core:test` + `:desktop:test` 全绿。

## v2 — 2026-11-02 mDNS 零接触重连双根因修复（查询包编码 + 跨子网单播探测）

分支：feat/wireless-reconnect-mdns（接 2026-10-30 节）。真机调试实况排查出两个叠加根因，修复后 OnePlus PJD110 跨子网零接触重连打通（日志证据：`unicast probe 10.0.5.221 -> adb-af199bb4-rY5hPZ 10.0.5.221:40635` → `adb connect connected` → `merged duplicate ... into deviceId=af199bb4`）。

- **根因 1（查询包坏）**：`JvmMdnsSocket.queryPacket` 把 serviceType 明文 ASCII 写进 QNAME，没有 DNS label 长度前缀（RFC 1035 §4.1.2 要求 `\x10_adb-tls-connect\x04_tcp\x05local\x00`）。首字节 `_`（0x5F=95）被 responder 读成 95 字节 label 越界 → 整包判 malformed 丢弃 → 手机永不应答。诊断线索：日志里自查询回声 44/32 字节（恰好等于明文长度）且自家 parser 也判 unparseable。修复：构造移入 core `MdnsQueryPacket`（纯函数 + 单测含回归用例；`qid` 参数供 legacy unicast 用），`JvmMdnsSocket` 删除私有坏实现改调它。
- **根因 2（组播跨子网不可达）**：修复编码后组播仍无应答。Python 原始 socket 探针对手机 IP 直发单播查询 → 手机秒回完整应答（PTR/SRV/TXT/A，当时端口 40635）→ 手机 responder 正常，是组播投递问题：PC 10.0.4.x 与手机 10.0.5.x **跨子网，组播 224.0.0.251 不过路由**（历史记忆「mDNS 广播 PC 收不到」的真正原因）。
- **解法（双通道发现）**：`MdnsSocket` 新增 `probeUnicast(serviceType, host, timeout)` —— legacy unicast 查询（RFC 6762 §18.1/§6.7：临时源端口 + 非零 QID 直发 host:5353，responder 单播回包）。`MdnsScanner` 新增独立探测协程：每 10s 对 `knownHosts`（CompositionRoot 接历史记录全部无线 IP）逐个探测（单目标 600ms 超时，离线设备静默 DEBUG 日志），应答解析进同一 `services` StateFlow，下游 auto-connect 链路复用。`seen` 由单协程私有改为双协程共享，`Mutex` 保护（跨线程可变状态规范）。`FakeMdnsSocket` 脚本化单播应答；真实抓取的 189 字节应答存 fixture `mdns_response_unicast_pjd110.bin`（来源注释见同目录 .txt），parser 测试覆盖。
- 同网段组播通道保留不变（单播是补充不是替代）；两通道共享 30s 过期与 10s 周期。测试：`MdnsQueryPacketTest`、`MdnsScannerTest` 新增单播两例（发现合并/超时无害）、`MdnsResponseParserTest` 新增真实单播应答 fixture 例；`:core:test` + `:desktop:test` 全绿。

## v2 — 2026-10-30 无线设备自动回连 + mDNS 发现 + 设备去重

分支：feat/wireless-reconnect-mdns。spec：docs/superpowers/specs/2026-10-23-wireless-reconnect-mdns-design.md。

**背景动因**：Android 11+ 无线调试端口在「重开开关 / 手机重启 / 换 WiFi」时随机变化。历史 `devices.json` 只存了 `ip:port`，端口一换就重连失败，用户误以为要重新配对；同时同一 IP 在历史里越积越多条。spec §2 现场实证（OnePlus PJD110 / ColorOS + TCL TV）：(1) 端口变了**不需要重新配对**（配对密钥长期有效），`adb connect ip:新端口` 直连成功；(2) adb server 自带 `adb mdns services` 在本机收不到任何服务（TV 在广播但 adb 收不到），必须自建 mDNS 监听；(3) 手机 mDNS 广播是间歇性的，不能唯一依赖。设计含义：必须有多层兜底。

**四层机制（spec §3）**：每层独立有效，层层兜底。

- **Layer 1 — 保存端点自动重试（`WirelessReconnector`，core）**：对历史无线设备周期重试 `adb connect ip:port`。指数退避 5s→60s 封顶，成功即重置退避；只重试近 7 天用过（`lastUsedAt`）的条目、上限 10 条，避免历史堆积导致进程风暴。注入 scope 可取消。端口没变（最常见：手机唤醒/回网）时自动回连。
- **Layer 2 — 自建 mDNS 探测（`MdnsScanner`，core）**：纯 JVM UDP 组播，不依赖 adb 的 mdns 后端。每 10s 向 `224.0.0.251:5353` 发 PTR 查询 `_adb-tls-connect._tcp.local`（Android 11+ 无线调试）与 `_adb._tcp.local`（老式 TCP adb，TCL TV 即此类）。`MdnsSocket` 接口抽象（`send`/`receive`），JVM `MulticastSocket` 实现 bind `0.0.0.0:5353`（SO_REUSEADDR，实测可与 adb server 共存）；bind 失败记 WARN 并禁用 mDNS 发现（应用继续运行，Layer 1 重连仍生效）。枚举 up + multicast 的 IPv4 `NetworkInterface` 逐个 join 组播组（多网卡必须）。`MdnsResponseParser` 纯函数解析 DNS-SD 报文（header / 压缩域名指针 / PTR/SRV/A/TXT 记录），malformed 报文跳过并保留原文到日志。输出 `StateFlow<List<MdnsService>>`（`serviceName` 形如 `adb-<serial>-XXXX` 时含真实 serial，可用于 Layer 4 身份匹配；`adb-unidentified` 按 IP 匹配）。已知设备（历史里 deviceId 匹配）→ 自动更新端口重连；未知设备 → 只进"发现的设备"列表不自动连（spec §4.5 后半为准）。
- **Layer 3 — 端口失效内联更新（desktop）**：无线设备重连失败且 adb 报 `PORT_STALE` → 行内提示「端口已变，请查看手机无线调试页」，IP 预填只读 + 5 位端口输入框 + 重连按钮。无模态弹窗（遵循「错误本地化，不弹模态打断」约定）。
- **Layer 4 — 真实 serial 去重（贯穿其余三层的设备身份）**：`connectWireless` 成功后 `runShellCmd(serial, "getprop ro.serialno")` 拿真实 serial（如 `af199bb4`）写入历史并触发合并；查询失败（unauthorized 等）不阻塞连接成功路径，deviceId 留空下次再学。对 adb server 自行连上的未知 `ip:port` 设备（tracker 观察到 online 且不在历史）：复用既有 autoName 的 getprop 懒加载路径顺带学习 deviceId（不额外加命令调用）。

**数据模型与合并规则（`DeviceHistoryStore`）**：schema 加 `deviceId: String?` 字段（`ignoreUnknownKeys` + 默认值天然向后兼容，零迁移成本——旧 `devices.json` 直接加载，deviceId 懒学习逐步填充）。原子 `mergeOnConnect(learnedDeviceId, serial, ip, port)` 一次完成：同 `deviceId` 多条 → 保留一条（吸收 alias/tag、更新 serial/ip/port/时间戳，其余删除）；serial == deviceId 的 USB 条目与无线条目 → 同一设备合并（插线与无线不再占两条）；同 IP 无 deviceId 的旧无线条目 → 视为残留删除（旧条目带不同非空 alias 则保留不动交用户手动删）。`DeviceRepository` 视图合并：`recompute` 分组键从 serial 改为 `deviceId ?: serial`，同组多条历史（迁移期过渡态）折叠为一条显示（取最新），存储层合并完成后自然消解。端口漂移的旧条目因此自动被合并，列表不再出现同 IP 多条。

**desktop UI**：(1) `ConnectDialog` 输入框支持整串粘贴 `10.0.5.221:37751` 自动拆分 ip:port；新增「发现的设备」区渲染 mDNS StateFlow：显示 `ip:port`（+ 已知设备的别名），一键连接/配对跳转。(2) 设置页 `autoReconnect: Boolean`（默认开）控制 Layer 1 重试循环，`SettingsStore` 照常持久化。(3) CompositionRoot 把 `MdnsScanner` + `WirelessReconnector` 接入应用生命周期（autoReconnect 关时不启动 L1；mDNS 长生命周期 scope 同 DeviceTracker）。

**测试（TDD）**：`:core` 新增 `MdnsResponseParserTest`（fixture 注释标明来源：手机 `_adb-tls-connect` 真实报文录制；TCL TV `_adb._tcp` 老式报文 fixture 待真实录制——现有 TV fixture 为手机 `_adb-tls-connect` 报文 shape，覆盖压缩域名指针与 TXT 解析，但 TV 默认 `ls` 同类的布局变体尚未真机录制，作遗留待办）、`MdnsScannerTest`（periodic 发射/expiry）、`DeviceHistoryStoreTest`（deviceId 字段、mergeOnConnect 合并/去重、并发 mutate 不丢写）、`DeviceMergeTest`（视图折叠）、`WirelessReconnectorTest`（退避/上限/scope 取消）、`DeviceRepositoryTest`（connectWireless 后学 deviceId + 合并；mDNS 已知设备自动触发 connect、未知设备只进 discovered）；`:desktop` 新增 `DeviceListViewModelTest` 端口失效行内更新的 ViewModel 状态机测试（`PortStaleFixture`）。

**实证结论引用**：spec §2 的现场实验数据（配对密钥长期有效 / adb mdns services 收不到 TV 广播 / 自建 mDNS 原始 socket 能收到 TV 广播 / 端口变化规律 / AS 自动回连间歇成功原因分析）全部落在本实现的四层兜底设计里——不依赖 adb mdns、不依赖手机 mDNS 持续广播、不依赖 IP/机型作设备身份。

### 待办（需真机录制）
- **TCL TV `_adb._tcp` 老式报文 fixture 真实化**（CLAUDE.md §4 要求 fixture 必须真实录制，不许手写）：当前 TV-shape fixture 实为手机 `_adb-tls-connect` 报文结构，需在 TCL 电视（Android 6.0.1，`_adb._tcp` 老式广播，无 serial）上录制真实 UDP 组播原始字节存 `core/src/test/resources/fixtures/mdns_tv_*.bin`（首行注释标设备+版本+日期+抓包命令），测试改读 fixture。若真实报文暴露 parser 漏匹配的变体（TXT 字段为空、serviceName 格式差异等），按 TDD 红→绿补修。

## v2 — 2026-10-18 应用页两处布局修复（busy 圆圈错位 / 小窗按钮被裁）

用户反馈两件事：① busy 小圆圈位置"奇怪"；② 小窗模式下右侧刷新/安装按钮完全看不到。

- **busy 圆圈错位**：Material `CircularProgressIndicator` 内部链是 `modifier.progressSemantics().size(40.dp)`（内部默认 40dp 挂在用户 modifier 内层）。原代码 `heightIn(max = 18.dp)` 只压了高度 → 实际占位 **40×18**，可见的 14dp 圆圈画在 40dp 盒子正中、左右各 ~11dp 隐形空白，视觉上向左漂且离刷新按钮间距异常；busy 切换时整行还额外多/少 40dp 宽度造成按钮跳动。改为 `size(18.dp)`（与本文件下方及 FileExplorerScreen 的兄弟写法一致）。依据为 material-desktop 1.7.3 jar 反汇编确认的 `CircularIndicatorDiameter = 40.dp`，非猜测。
- **小窗按钮被裁**：根因有两层——主窗口无最小尺寸约束（`Main.kt` 裸 `Window`）；应用页工具栏是单个 `Row`，标题 + 固定 220dp 搜索框 + 系统应用开关 + 两个按钮 ≈ 700dp 固定最小宽度，而可用宽度 = 窗口 − 280dp 固定侧栏 − 32dp 内边距，Compose Row 不换行不滚动，溢出子元素直接被裁。修复沿用项目已有 idiom：工具栏套 `BoxWithConstraints`（同 `DeviceOverviewScreen`）——≥800dp 维持原单行布局不变，窄窗拆两行（上行标题 + `weight` 可伸缩搜索框，下行系统应用开关 + 右对齐刷新/安装，按钮恒可见）；刷新/安装按钮体提取为局部 `@Composable` 复用，两个分支共享一份实现。安装 flags 行改 `FlowRow`（同 `RemoteScreen`，需 `@OptIn(ExperimentalLayoutApi)`）：宽窗仍一行，窄窗自动换行，每个 checkbox+文字用内嵌 Row 绑定防拆对。
- 纯布局修复，无 VM/`:core` 变化，无新增单测（项目约定 Compose 快照测试按需）；`:desktop:compileKotlin` 通过 + 真机窗口拖窄人工验证。
- 已知边界：280dp 侧栏固定宽，窗口 < ~680px 时内容区仍然很挤（侧栏收窄/可折叠属另一话题，未在本次处理）。

## v2 — 2026-10-16 清除按钮真正清设备 logd 缓冲区（logcat -c）

用户反馈：日志页点「清除」多次后开始手动录制，行数仍瞬间飞涨到 1M+。根因：`LogcatController.clear()` 只清了 App 内存里的 ring/filtered 视图，从未执行 `adb logcat -c`——设备 logd 环形缓冲区纹丝不动；而手动录制（`LogcatRecorder`）与实时流走的是裸 `logcat`（不带 `-d` 会先把设备缓冲区全部积压行吐出再跟流），于是 1M+ 积压一口气灌进录制文件。确认弹框文案「将清空当前缓冲区」也名不副实。

- **`CommandRunner.clearLogcat(serial)`**：`adb -s <serial> logcat -c`，非零退出抛 `AdbCommandException`。
- **`LogcatController.clear()`**：清内存视图之外，对当前 serial 尽力执行设备端 `logcat -c`（无设备时不发命令）；失败不回滚已清的视图，走既有 `error` StateFlow 内联展示 + WARN 日志，不打断用户。
- **弹框文案修正**：中英文均改为明确说明「清空设备日志缓冲区及当前视图」。
- 录制侧不自动 `-c`：录制定位是"行车记录仪"，积压历史正是价值；想要从零录，先点一次「清除」（现在真清设备）再开始录制。

**测试**（TDD）：`CommandRunnerTest` +2（argv 含 `-s serial logcat -c`；失败抛 AdbCommandException）；`LogcatControllerTest` +3（clear 同时清设备缓冲、设备失败时视图仍清空且 error 非空、无设备不发命令）。

## v2 — 2026-10-15 Logcat 高级过滤（AS 式）

分支：feat/logcat-advanced-filters。

### Logcat 过滤增强（AS 式）
- **包名/应用过滤**：下拉搜索选择（三方/系统可切），`pidof` 解析进程并每 5s 重解析（app 重启后旧进程日志保留）
- **Tag 下拉**：从当前缓冲按频次列出，单选过滤 + 逐项排除（可多排除）
- **日志行右键**：只看/排除此 tag、只看此 PID、清除 PID/应用过滤
- **过滤条件持久化**：重启恢复上次条件（pids 不存，恢复时重新解析）
- **全量导出同样过滤**：`logcat -d` 导出同样应用包名/tag/pid 过滤

## v2 — 2026-10-13 修复剪贴板被占用时复制闪退（SafeClipboard + CrashGuard）

真机反馈（2026-10-13）：系统信息页点「当前焦点窗口」后，选中右侧输出文字复制，弹框报 `cannot open system clipboard`，点确定后应用闪退。根因两层：① Windows 剪贴板被其他进程短暂持锁（剪贴板管理器/截图工具/输入法等）时 AWT 抛 `IllegalStateException("cannot open system clipboard")`，属环境竞争无法杜绝；② 该异常从 UI 事件逃逸后无任何兜底——app 没装全局未捕获异常 handler，JVM 直接退出，日志里连崩溃记录都没有。

- **`SafeClipboard`（`desktop/platform`）**：所有剪贴板写入的统一入口。`copyText()` 对 `IllegalStateException` 做 3 次尝试 × 50ms 重试（竞争通常是瞬时的），耗尽后返回 false 而非抛出；其他异常照常传播（真 bug 归 CrashGuard 记录）。`SafeClipboardManager` 包装 Compose `ClipboardManager`，覆盖 `SelectionContainer`/`SelectableText` 选中后 Ctrl+C 这条绕过应用代码的内部路径（读写均兜底，读失败回退 null/false）。主窗口与截图窗口均经 `LocalClipboardManager provides` 注入。
- **替换全部裸调用**：AppConsole（包名/代码路径/APK 路径复制）、CdpDebug（控制台导出、消息详情复制）、DeviceInfo（属性值复制，`copied` 现反映真实结果）、FileExplorer（路径复制）、Logcat（导出复制）、SystemInfo（原 `runCatching` 换 helper，保留 copied/copy_failed 内联反馈）共 6 屏 8 处；各屏 `Toolkit`/`StringSelection` import 一并清除。`ImageClipboard` 已有 `runCatching` 防护，不动。
- **`CrashGuard`（`desktop/platform`）**：进程级兜底。`Thread.setDefaultUncaughtExceptionHandler` + `sun.awt.exception.handler`（AWT 事件分发线程的反射契约，handler 类须 public 无参构造）双路把未捕获异常写入应用日志（自身失败退 stderr）。定位为诊断安全网而非恢复机制——这次崩溃在日志里零痕迹，排障全靠猜。
- 依据既有约定「错误本地化，不弹模态打断」：复制失败不再有系统弹框，最多静默失败（或既有内联 copy_failed 提示）。

**测试**（TDD）：`SafeClipboardTest` +9（成功直写、瞬时锁重试、持续锁 3 次后放弃、非竞争异常传播、manager 的 set/get/hasText 各路径）；`CrashGuardTest` +3（线程名与异常落日志、AWT handler 记录、注册 handler 类名）。

## v2 — 2026-10-13 录制文件命名兜底链（重试 + 历史别名）

真机排查（2026-10-12）：同一台 Hisense TV 一天内出现 `hisense_VIDAA_TV_Android9_*.log` 与 `192.168.88.240_5555_*.log` 两套命名。根因是 `deviceLabel()` 的回退太急——应用冷启动/断流重连的瞬间 getprop 常失败，直接落到 serial（IP）命名。

- **getprop 重试**：起录取 label 失败/unknown 时重试（3 次尝试 × 1s 间隔），覆盖 adb connect 未就绪的冷启动竞态。
- **历史别名兜底**：重试耗尽后回退 `devices.json` 里 auto-name 持久化的设备别名（如 `hisense VIDAA_TV`，fileSafe 化），连别名都没有（全新设备）才回退 serial 命名；别名兜底命中记 INFO 便于排查。`LogcatRecordingManager` 注入 `DeviceHistoryStore`（与 `DeviceRepository` 共享同一实例）。
- **修复既有隐患**：轮转续开路径先自取消 collector 再跑挂起代码——旧代码无挂起点侥幸成立，`deviceLabel` 引入 delay 后当场 `CancellationException` 使续开夭折。自取消挪到续开之后，语义不变（老 recorder 后续状态照旧进不了 UI）。
- **测试**（TDD）：`LogcatRecordingManagerTest` +3（getprop 两败一成重试后取 label、getprop 恒败回退历史别名、props unknown 回退别名）；构造签名加 `history` 参数，既有用例与 desktop 两处构造点同步更新。

## v2 — 2026-10-10 设置页日志分区：应用日志 vs 设备日志（Logcat）

用户反馈：设置页里「日志级别」（本应用日志的级别）紧挨着 logcat 三块设置（缓冲行数 / 自动录制 / 录制存储），而「日志」（打开/导出应用日志）又孤悬在这三块之后——两类"日志"交错，扫一眼分不清哪块管哪边。

- **「应用日志」组**（合并原「日志级别」+「日志」两节）：组标题 + 一行说明（"本应用自身的运行日志，用于排查应用问题（位于用户配置目录 logs/）"）；组内 = 日志级别选择器 + 打开日志文件夹 / 导出日志按钮（原在最底部，上移合并）。
- **「设备日志（Logcat）」组**：缓冲行数 / 自动录制 / 录制存储 三块收进同一组标题 + 一行说明（"查看与录制设备 logcat 的相关设置"）之下；原三块各自的节标题（subtitle1 + Divider）降为组内小标题（subtitle2），组内不再插 Divider。
- i18n：新增 `logs_app_section` / `logs_app_hint` / `logcat_section` / `logcat_section_hint`（zh/en）；删除仅此一处使用的旧 key `logs`。
- 纯布局/文案重排，无 VM / `:core` 变化，无新增单测；`:desktop:test` 通过 + 运行应用查看实际效果。

## v2 — 2026-10-10 Logcat 录制配置（目录可改 + 总量上限 + 按日合并）

分支：feat/logcat-recording-config。spec：docs/superpowers/specs/2026-10-10-logcat-recording-config-design.md（修订 2026-09-30 录制子系统）

- **录制目录可配置**：设置页「录制存储」节可更改目录（`FileDialogs.pickDirectory`），热切换自动迁移已有文件（旧目录 `auto/`、`manual/` 及根目录残留 `.log` 逐个移动到新目录对应位置，单文件失败跳过 + WARN）、正在录的 auto 自动重启、manual 以 `recording_dir_changed` 收尾（已写内容不丢）；「打开」按钮直达当前目录；「重置为默认」回到 `configDir/logcat-recordings`。
- **auto 录制总占用上限**：默认 500 MB，可设 50–100000；超出删 `auto/` 下最旧文件（`lastModified` 排序），正在写的文件与 `manual/` 不受影响；与既有 7 天保留双约束，谁先触发谁删。触发时机：启动清理、每次开新 auto 文件（含轮转续开）、设置里改上限后。
- **auto 文件按日合并**：同设备同天追加续写（当天文件存在则 append 模式，写 `--------- adbgui session start <ts> serial=<serial>` 标记行区分会话），重连不再碎片化；跨午夜靠重连/轮转自然分界。轮转文件命名改 `<label>_<yyyyMMdd>_<n>.log`（目录内最小未用 n），100 MB/文件封顶不变。
- **auto/manual 子目录布局**：`<录制目录>/auto/` 与 `<录制目录>/manual/`，文件名不再带 `auto_` 前缀；清理只扫 `auto/`，`latestRecordingFile()` 扫两个子目录取最新。首次启动旧文件自动归位：根目录 `auto_*.log` 挪进 `auto/`（保留前缀，7 天内自然清掉），其余 `.log` 挪进 `manual/`；挪不动的 WARN 跳过下次再试。
- **设置页录制管理 UI**：「录制存储」节显示当前有效路径（`SelectableText`）+ 更改/打开/重置默认按钮；总上限数字输入 + 应用（校验范围）；已用空间展示（经 `totalRecordingBytes()` 扫描两个子目录求和，目录/上限变化后自动刷新）。`SettingsViewModel` 注入 `LogcatRecordingManager` 转发，不越层。i18n 新增 zh/en 双语键（目录标签/更改/打开/重置默认、上限标签/校验错误、占用展示、迁移失败状态）。
- **清理增强**：`cleanupOnStartup()`（原 `cleanupOldAutoFiles`）依次做归位 → 7 天清理 → 0 字节清理（`auto/` 下 0 字节且 `lastModified` 超 1 天，正在录的新鲜 0 字节不删）→ `enforceSizeCap()`；全 `runCatching`，失败 WARN 不阻塞启动。
- **修复**：desktop `LogcatViewModelTest` 断言随新目录布局更新（文件路径从根目录改 `auto/` 子目录）。

**测试**（TDD）：`LogcatRecorderTest` +2（append 模式保留已有内容 + `bytesWritten` 起始 = 现有大小、append 起录制 session start 标记行）；`LogcatRecordingManagerTest` +8（按日命名追加、轮转续开 `_n` 最小未用、`enforceSizeCap` 删最旧跳过活动文件与 manual、目录热切换迁移序列、迁移单文件失败跳过、启动归位 `auto_*.log`/手动文件分别归位、0 字节超 1 天删除而新鲜不删、既有命名断言更新）；`SettingsStoreTest` +2（两新字段序列化默认值）；`SettingsViewModelTest` +2（目录/上限转发、占用加载）。

## v2 — 2026-10-10 纯图标按钮悬停提示（tooltip）

纯图标按钮（复制、删除、暂停/继续、导出等）此前只有无障碍 `contentDescription`，鼠标用户悬停无任何提示。本次统一补齐 hover tooltip。

- **`Tooltip` 共享组件**（desktop `ui/Tooltip.kt`）：包装式 composable——悬停 500ms 后在控件**正下方**弹非聚焦 `Popup`（不抢焦点、不挡操作），移开即隐；**禁用态同样显示**（用户往往正想知道灰掉的按钮是干什么的）。`text` 传 lambda（locale 切换即时生效），文案直接复用各图标 `contentDescription` 已有的 i18n key，仅新增 `close`（关闭）。配套 `TooltipIconButton`（IconButton + Tooltip 一体），各页 `IconButton` 调用点直接替换。
- **首版踩坑（真机反馈修）**：`Popup(alignment = BottomStart)` 的语义是把 tooltip 底边对齐到**锚点内部**底边——气泡实际画在按钮下半部分上，悬停到被气泡覆盖的区域时指针落入弹窗窗口，Enter/Exit 循环触发 → **气泡不停闪现，只有悬停图标正中心才稳定**。改 `TopStart` + `onSizeChanged` 取按钮高度把气泡整体下移到按钮下方（带 4dp 间隙），与指针区域不再重叠后消失。
- **覆盖范围**（按合理性，非全量）：Logcat / 应用管理 / CDP / 设备信息 / 设备列表（加号、标签管理、更多菜单）/ 文件浏览器返回 / 搜索框清空 ✕ 与 `.*` 正则开关 / 消息条关闭按钮。跳过：装饰性图标（文件类型、搜索前置放大镜）、导航项（自带文字标签）、Remote 方向键（箭头自解释）。
- 顺手补 3 处 `contentDescription = null` 的功能图标（Logcat/CDP 导出按钮内的 Download、scrcpy 选项折叠箭头）；消息条关闭按钮的 contentDescription 从语义不符的 `clear` 改为新增的 `close`。
- 纯 UI 展示行为，无 `:core`/VM 变化，无新增单测；真机悬停验证。

## v2 — 2026-10-09 标签管理（右键菜单 + 管理面板）

用户反馈：想"改"一个标签只能逐台设备重新设置，旧标签残留在其他设备上——等于只会新增标签，没有管理能力。本次补齐 rename/merge/delete。

- **`renameTag` 原子重命名**（core `DeviceHistoryStore.renameTag`）：单次 read-modify-write 把所有带旧标签的设备改到新标签（照 `clearTag` 的原子模式，避免逐台 setTag 的并发丢写）；**改名撞上已有标签 = 合并**（两组归一，旧标签消失）；空串 no-op（清除仍归 `clearTag` 管辖，防止误清）。`DeviceRepository` / `DeviceListViewModel` 同路径暴露。
- **标签分组右键菜单**（`DeviceListPane` `GroupHeaderRow`）：按标签分组时右键分组头弹出 重命名 / 删除 / 管理所有标签——**替换了原来的内联删除小图标**（所有标签操作收归一处，头部回归安静的行；右键检测复用 DeviceRow 的 `pointerInput` Secondary 模式）。
- **重命名对话框**：输入新名，目标撞上已有标签时内联提示"X 已存在（N 台设备），确认后两组合并"；名字为空或与原名相同禁用确认。草案按 tag 记忆（`remember(tag)`），换一个标签重开时重置。
- **管理所有标签对话框**：每行 = 🏷 标签名 + 设备数 + 重命名/删除按钮；空状态给引导文案（去设备行菜单"设置标签"）。从分组下拉菜单也能进（不必先切到"按标签"模式）。
- i18n 新增：`rename_tag` / `rename_tag_merge_hint` / `manage_tags`（带 … 的菜单项）/ `manage_tags_title` / `manage_tags_empty` / `tag_device_count`（中英）。

**测试**（TDD 全程先红后绿）：`DeviceHistoryStoreTest` +3（重命名保字段、合并入已有、空串 no-op）；`DeviceRepositoryTest` +1（rename 合并后视图与持久化都生效）；`DeviceListViewModelTest` +1（`renameTag` 后 items 流的分组头即时更新）。无 fixture/parser 变化。
## v2 — 2026-10-09 搜索框重构（IDE 风格 + 正则）与应用管理页按钮层级

用户反馈三连：工具栏搜索框丑、文字被裁、应用页按钮布置不合理。整体取向：工具栏搜索框统一为 IDE（Android Studio/VS Code）风格组件，应用管理页按操作语义重排按钮层级。

- **`SearchField` 共享组件**（desktop `ui/SearchField.kt`，Logcat / 应用管理 / CDP 三页统一替换裸 `OutlinedTextField`）：40dp 紧凑高 + 10dp 圆角 + `surfaceVariant` 填充底色（无灰描边）；前置放大镜、placeholder 提示、有内容时出现清空 ✕。第一版用 `OutlinedTextField` 强制 40dp 高，M2 装饰盒给浮动标签预留垂直空间导致**文字底部被裁**——改为 `Surface` + `BasicTextField` 自绘（Row 垂直居中，裁切从根上消失）；边框常驻绘制（未聚焦=透明色）避免聚焦瞬间布局抖动。注意 CMP 1.7.3 的 M2 没有 `OutlinedTextFieldDefaults`（Google M2 1.2 拆出来的 API），自定义颜色要走老的 `TextFieldDefaults.outlinedTextFieldColors`——本版已不依赖。
- **Logcat 正则匹配**（core `LogcatFilters.textIsRegex` + `matches`）：搜索框尾部 AS 式 `.*` 药丸开关（等宽字体、激活 primary 填充，toggleable + contentDescription 无障碍语义）；正则模式**大小写敏感**（`(?i)` 可切换）；无效模式：边框变错误红内联提示，core 侧降级为普通子串匹配（日志流不中断，DEBUG 记一条）。正则编译按模式文本缓存（`@Volatile` 双字段，matches 在 mutex 内单线程访问）——逐行 `toRegex()` 在日志洪流下会拖垮过滤。Logcat 搜索框改为填满工具栏（`weight(1f)`），三处 `setFilters` 调用点（级别下拉、输入、开关切换）都带上 `textIsRegex`。
- **应用管理页工具栏**：标题/搜索/checkbox 居左，刷新+安装 APK 移到右侧弹性分隔；刷新降级为描边按钮，**安装 APK 成为唯一实心主 CTA**；busy 转圈移到按钮旁。
- **应用管理页操作行**：启动=实心 / 停止、重启=描边同级；破坏性操作（清除数据、卸载）右对齐独立成组并染错误色——新增 `OutlinedDangerButton`（红描边，次要破坏性）与既有 `DangerButton`（红实心，确认弹窗/首要破坏性）配对。
- i18n 新增：`clear_search`（清空搜索）、`regex_match`（正则匹配）。对话框表单字段保持 `OutlinedTextField`（表单与工具栏是不同语境）。

**测试**：`LogcatControllerTest` +2（正则大小写敏感命中、无效模式降级为普通包含——首版实现 `return@let` 在无效分支也跳过兜底 contains，被测试当场抓出；另测试语义本身踩坑：降级是拿原始文本做字面子串，fixture 行必须含该字面文本）。

## v2 — 2026-10-09 修复：开启分组后侧栏头部"添加设备"按钮消失

真机现象：侧栏 280dp 宽，头部单行 Row 里分组下拉 + （`hasGroups` 时）展开/收起各 48dp + 配对 + 加号，非 weight 子项按声明顺序用剩余宽度测量，开启分组后总固有宽度 ~338dp 溢出，尾部的配对/加号被饿到 0 宽/裁剪，加号消失。

**改动**（`DeviceListPane`，纯 Compose 布局，无 VM/logic 变化）：头部保持单行，"全部展开/收起"从行内两个 IconButton 收进分组下拉菜单（列表视图操作与分组模式语义同族，走 overflow-menu 模式而非硬挤行宽）：菜单项 = 5 个分组模式（当前项带 ✓、固定勾选列对齐）+ 分隔线 + 全部展开/全部收起（无分组时置灰而非隐藏，菜单结构稳定）。行宽回到 NONE 模式的 ~242dp，配对/加号任何模式下都有空间。曾先试过两行布局（动作行 + 控件行），因占高且观感差改为本方案。

## v2 — 2026-10-08 Logcat 录制体验优化

分支：feat/logcat-recording（续 2026-09-30 节）。

- **文件名改品牌型号**：手动录制 `<brand>_<model>_Android<version>_<stamp>.log`（不再有 `manual_` 前缀、不用 serial/IP）；auto 文件保留 `auto_` 前缀（7 天清理与轮转依赖）但同样用品牌型号。getprop 失败或 brand/model 为 unknown 时回退 serial，起录不因此失败。`startManual` 改 suspend + mutex 串行（修复断连时 stopManual 在 recorder 未就位时 no-op 的竞态）。
- **停止后自动定位**：手动录制结束（用户停止/断连/写失败）立即在资源管理器中定位并选中该文件；原有 SavedFileBanner（打开/复制）保留。
- **常驻定位按钮**：Logcat 工具栏录制按钮旁 FolderOpen 图标，始终可点——点击时实时扫描录制目录，有文件则定位选中最新一个（含后台录制，跨重启有效，外部删/增立刻可见），目录空则直接打开录制目录。
- **文件删除 watchdog**（core，5s 周期，真实时间跑 io）：活动会话的文件被外部删除时原地重启换新文件，"后台录制中"提示不与实际脱节；手动会话重启绕过 Stopped 状态，不触发停止自动弹出。

## v2 — 2026-09-30 Logcat 录制（自动 + 手动）

分支：feat/logcat-recording。spec：docs/superpowers/specs/2026-09-30-logcat-recording-design.md

- **LogcatRecorder（core）**：独立 `adb logcat` 进程逐行把原始行（不解析/不过滤/无上限）tee 到文件；断流退避重连（重连处写 `--------- adbgui reconnect <serial>` 标记行）；单文件 100 MB 轮转；stop 保证已写行落盘。
- **手动录制**：Logcat 页 ●/■ 按钮，录制跨页面存活、设备断开自动停止；文件 `manual_<serial>_<stamp>.log`。
- **自动后台录制**（默认开，设置可关）：设备上线即录、下线即停，文件 `auto_<serial>_<stamp>.log`，7 天过期清理（manual 文件永不自动删）。应用需保持运行。
- 存放：`%APPDATA%/AdbGui/logcat-recordings/`，工具栏"后台录制中"chip 可直达。
- 已知边界：TCL 等 logd 被禁用的设备录出空文件（沿用页面 fix logd 流程）；页面显示 ring 上限与录制无关。

待办：无（PairResultParser fixture 遗留见既有 CHANGELOG 节）。

## v2 — 电视下载 APK 报错：盘根目录 pull + Android ≤9 源是目录 (2026-09-29)

真机现象：TCL 电视（Android 6.0.1，`192.168.1.138:5555`）导出 APK 到 `D:\` 报 `adb: error: cannot create file/directory 'D:\xxx.apk': No such file or directory`。取证（cmd.exe 纯净环境排除 shell 转义，platform-tools 37.0.1 = 内置 adb 同版本）确认是**两个独立问题叠加**：

1. **盘根目录**：Windows adb 无法在盘符根目录直接创建 pull 目标——盘根明明存在却报 ENOENT；同一命令拉到已存在子目录即成功；正/反斜杠、相对路径均不救（相对路径 + cwd 在盘根可以，但需要改进程 cwd，不动接口）。这是 adb 的已知行为，应用侧只能绕。
2. **源是目录**：Android ≤9 dumpsys 没有 `publicSourceDir` 字段，parser 回退取 `resourcePath`——实测该字段是**包目录**（`/data/app/<pkg>-1`，非 `base.apk`）。就算换个子目录保存，pull 整个目录会把 `lib/` + `oat/`（Android 6 上权限拒绝）一起拖下来。

**改动**：

- **core** `CommandRunner.pull`：目标是盘根直接子路径（`isDriveRootChild`：绝对路径且 parent 的 parent 为 null）时，在目标同级建临时目录（`Files.createTempDirectory`，我们的 JVM 不受 adb 该缺陷影响）→ pull 进去 → 同卷 `Files.move`（廉价 rename）到位 → finally 无论成败递归删临时目录。本地文件操作跑在注入的 `io` dispatcher 上（技术债规范 #1，测试传 `Unconfined`）。
- **desktop** `AppConsoleViewModel.exportApk`：源不以 `.apk` 结尾时补 `/base.apk`（Android 5+ 目录内固定叫 base.apk；更老版本的 `resourcePath` 本身就是 .apk 文件，不动）。
- `FakeAdbProcessRunner` 加 `runSideEffect` 钩子：脚本化的 `AdbProcessResult` 无法模拟 pull 在本地建文件，测试用它模拟 adb 的文件副作用。

**测试**：`CommandRunnerTest` +2（`isDriveRootChild` 判定表；端到端：盘根目标 → adb 收到的是临时目录内路径、文件 move 到位、临时目录清理干净——测试踩坑：C:\ 根目录 ACL 允许建目录但拒绝建文件，探根必须试"建文件"而非"建目录"；且测试目标文件名不能撞临时目录前缀 `adbgui-pull-`，否则清理断言把自己算进去）；`AppConsoleViewModelTest` +1（Android 6 形状的 dumpsys → pull 参数带 `/base.apk`），既有成功用例断言同步修正为 `<dir>/base.apk`。

## v2 — 设备自动命名根治：online 即命名 + 有界自调度重试 (2026-09-26)

真机现象：无线连接的小米电视（`192.168.10.92:5555`）在列表里只显示 serial，没有名字。取证（`devices.json` 的 `lastConnectedAt`/`lastUsedAt` 相差 10ms = `connectWireless` 成功路径指纹 + 对该设备手动 `getprop` 正常）定位到根因：**自动命名只在 `connectWireless` 里 fire-once**，连接成功后立刻 `getprop`，瞬时失败（adbd 握手未就绪等）被 `runCatching` 静默吞掉——无日志、无重试，设备从此永久无名。且设备列表此后不再变化，而 `DeviceTracker` 每 2s 往 StateFlow 塞**值相等**的列表会被合并（不唤醒 collector），`recompute` 永远不会再触发——即使想"下次 recompute 重试"也没有下次。另有同类缺口：USB 插入、app 启动时已连接的设备永远走不到命名分支。

**改动（`DeviceRepository`）**：

- 命名时机从「connect 后一次性」改为「观察到 ONLINE 且无别名」：`recompute` 里对 `isLive && alias == null` 的设备调度 `autoName`；`connectWireless` 保留 fast path（不等 2s 轮询）。覆盖 USB 插入 / app 启动时已连接 / 无线连接三条路径。
- **重试自调度**：失败记 WARN（旧版无任何日志，不可诊断）并 `delay(60s)` 后重试（设备仍在线才重试）；**有界**——每个 online epoch 最多 5 次（设备离线重置预算），防止永久不可命名的设备无限重试（也会让 runTest 虚拟时间无限快进）。
- 发射端去重：`namingLaunchLive` 记录上次调度过命名的 live 列表，值相等不再重复调度（init `recompute` 与 collector 处理初始值是同一列表，避免双跑 getprop）；并发执行用 `namingInFlight` + `Mutex` 去重。
- 命名协程挂独立 `namingScope`（`SupervisorJob` + 继承 scope 的 dispatcher），`stop()` 一并取消——不能做 runTest scope 的子 Job（测试结束时有活跃子 Job 会 UncompletedCoroutinesError）。
- `DeviceRepository` 移除从未使用的 `clock` 构造参数（技术债规范 #2：无引用即删；同步改 CompositionRoot + 全部测试调用点）。

**测试**：`DeviceRepositoryTest` +4：USB/启动即命名、offline 不命名、瞬时失败后虚拟时间推进 60s 重试成功、失败记 WARN。测试侧踩坑两则记档：① 测试里背靠背改 `MutableStateFlow.value`（OFFLINE→ONLINE）会被合并，collector 醒来时当前值==上次收集值则不再发射——这正是生产里"列表不变则无 recompute"的镜像；② `advanceUntilIdle` 会快进虚拟时间烧完整条重试链，轮询等待要用 `runCurrent`。

## v2 — 自定义更新源（本地 latest.json 测试）(2026-09-23)

升级体验修复后需要一个不发布 GitHub 就能本地验证"应用内升级"的通道。现有两个源（GitHub 官方 / gh-proxy 镜像）都是固定的，没法指向本地服务器。

**改动**：设置页"更新源"加第三个单选项"自定义…"，选中后展开一个 URL 输入框，填入 `latest.json` 的 URL（`http://127.0.0.1:8000/latest.json` 等）即生效。

- **core**
  - `UpdateSettings.customManifestUrl: String = ""`：默认空，旧 settings.json 兼容。
  - `UpdateSourceRegistry`：新增 `CUSTOM_ID = "custom"` 常量和 `resolve(id, customUrl): UpdateSource?`。内置 id 直接返回；`id == "custom"` 且 URL 以 `http://` / `https://` 开头则合成 `UpdateSource("custom", "自定义…", url)`（无 `proxyPrefix`）；其余返回 null，调用方 `?: default` 兜底。
- **desktop**
  - `UpdateViewModel`：4 处 `byId(sourceId)` 改 `resolve(sourceId, customManifestUrl)`（check / download / openDownloadPage / openPortablePage）；`selectSource(id, customUrl = null)` 同时持久化 URL——选回内置源时清零，避免下次切回 custom 时误用旧值。
  - `SettingsScreen`：单选列表后加"自定义…"项 + `OutlinedTextField`（输入即存）+ 提示文案。
  - i18n（zh+en）：`update_source_custom` / `update_source_custom_url` / `update_source_custom_hint`。

**测试**：`:core` `UpdateSourceRegistryTest` +7（resolve 四分支：内置/自定义合法/自定义非法/未知 + 自定义空/https/ftp/file 校验）；`SettingsStoreTest` +1（customManifestUrl 持久化往返）；`:desktop` `UpdateViewModelTest` +3（自定义源拉清单 + 下载 URL 无代理 + 持久化；切回内置清空 URL；空 URL 兜底 github-official）。

**本地验证用法**：`python -m http.server` 在目录里放 `latest.json` + `AdbGui-<ver>.msi`；manifest 的 `url` 填 `http://127.0.0.1:8000/...`；设置页选"自定义…"填 `http://127.0.0.1:8000/latest.json` → 应用内点"立即安装"走完整链路。

## v2 — 升级体验修复：记忆安装目录 + 防同版本重装 1926 风暴 (2026-09-22)

发布 1.2.1 后真机走升级流程踩出的两个问题，根因全部实测取证（事件日志 MsiInstaller + jpackage WiX 模板源码 + MSI 数据库 Property 表）：

**问题 A — 升级不记忆自定义安装目录**。jpackage 生成的 MSI 模板（`main.wxs`）只有 `JpSetARPINSTALLLOCATION` 把本次安装路径写进卸载表，**没有 RegistrySearch 回读旧安装位置**；且升级走 `RemoveExistingProducts Before=CostInitialize`（先卸后装、全新 cost），`INSTALLDIR` 无人赋值就回落默认——`perUserInstall` 下默认 `%LocalAppData%\AdbGui`（C 盘）。这是 jpackage MSI 的能力缺失，不是 bug。
**修复**：`MsiUpgrader.buildCommand` 把当前安装目录（打包运行时 Compose 启动器设的 `compose.application.resources.dir` 的父目录；`desktopRun` 下为 null → 不传）作为公共属性 `INSTALLDIR=` 传给 msiexec，目录选择页会预填、装回原目录。

**问题 B — 同目录重装弹 25 个 Error 1926 模态框**。jpackage 的 `ProductCode` 由 应用名+版本 确定性生成 → 同版本 MSI 对已装同版本产品再跑 msiexec 是"**维护重装**"：每个被覆盖的文件先备份成 `<盘符>\Config.Msi\*.rbf` 并逐个设置安全描述符；若先前是提升安装（ARP 卸载项在 HKLM——per-user 产品 + 提升安装的特征）而本次非提升，每个文件弹一个 `Error 1926. Could not set file security ... Error: 5`（2026-09-22 实测 25 连弹，Esc 全关掉后安装仍能完成）。触发场景：旧实例还运行时新版已手动装好（用户自测必踩；真实用户"手动装完再点升级"也会踩）。
**修复**：`installNow()` 先探测本机已装版本（`InstalledAppVersionProbe` → `RegInstalledAppVersionProbe` 走 reg.exe 查 HKCU/HKLM64/WOW6432Node 三个卸载表根，`RegQueryParser` 纯函数解析、fixture 录制自本机 zh-CN reg.exe 输出、无视本地化汇总行）；若 `已装版本 ≥ manifest 版本`（复用 `:core` `UpdateVersionComparer.isAtLeast`，新增）→ 跳过安装器，直接从 ARP `InstallLocation`（兜底本实例 `resources.dir` 父目录）启动已装 `AdbGui.exe` 并退出旧实例；找不到 exe / 启动失败 → 内联 Error（`update_already_installed_no_exe` / `update_already_installed_launch_failed`，zh+en）。真正的大版本升级（ProductCode 不同 → `RemoveExistingProducts` 路径，无逐文件备份）不受影响，走原 msiexec 路径。
**installNow 顺带协程化**：探测是 IO（reg.exe 子进程 + exe 存在性检查），整个 install 移入 `scope.launch` + `withContext(io)`，`Installing` 状态覆盖探测间隙。测试里 exit 用 `CancellationException`（真实 `RuntimeException` 会把 runTest 打挂）。

**测试**：`:core` `UpdateVersionComparerTest` +6（isAtLeast 相等/更新/更旧/release≥prerelease/prerelease<release/非法串）；`:desktop` 新增 `RegQueryParserTest`（8 条，fixture 注释标明录制命令）+ `MsiUpgraderTest`（传/不传 INSTALLDIR，@AfterTest 还原系统属性）+ `UpdateViewModelTest` +5（已装同版本→启动已装 exe 且不跑 msiexec / 已装更新→跳过 / 已装更旧→走 msiexec / 找不到 exe→Error / 启动失败→Error 含原因）。

**运维注记**：勿以管理员身份运行 MSI（会留下 HKLM ARP + 上下文不一致，为 1926 风暴埋雷）；升级统一走应用内非提升路径。现场已有锁死的 `<盘符>\Config.Msi` 残留时需管理员删除。

## v2 — 页面驱动加载 + logcat 增量发布 (branch `feat/page-driven-loading`, 2026-09-16)

排查"启动后不做任何操作，任务管理器占用涨到约 1250MB"得出的四项修复。完整实测数据见 `docs/superpowers/specs/2026-09-16-page-driven-loading-and-logcat-publish-design.md` §1.1。

**根因**：`Main.kt` 启动时把第一台在线设备自动填入 `selectedSerial`，而 6 个 ViewModel 都在 `application{}` 里 `remember{}` 提前构造、且各自在 **init 块**挂了长生命周期 collector → 启动瞬间就开出 `adb logcat` 持续流 + CDP 会话（forward + 两个 ws，启用 `Runtime/Page/Network/Log` 四域）+ 4 条一次性查询，而这些页面用户一个都没打开过。其中 logcat 最致命：`LogcatController.onLine` 每行 `_lines.value = filtered.toList()`，环里约 3.8 万行 → 约 7 亿次元素复制全落 young gen。
（注：实测 30s 时堆提交 1160MB，而 full GC 后存活对象仅约 45MB —— **不是泄漏，是"提交了不还"**。未设 `-Xmx` 时 JVM 按 31.3GB 物理内存自选 Initial 504MB / Max 7.8GB / MaxNewSize 4.8GB，而 `G1PeriodicGCInterval` 默认 0。）

- **A — 页面驱动加载（6 个 VM）**：`AppConsole` / `DeviceInfo` / `FileExplorer` / `PortForwarding` / `Logcat` / `CdpDebug` 的长生命周期 collector 从 init 块挪到 `onPageEntered()`，由各 Screen 顶层 `LaunchedEffect(Unit) { vm.onPageEntered() }` 挂载——`AppShell` 的 `when(page)` 保证"页面可见 ⇔ 该页 Screen 在组合树里"，页面生命周期本身就是加载生命周期。`selectedSerial` 是 StateFlow，collect 会立即发当前值 → 进页面即加载，不需要额外补调；守卫 `if (pageJob?.isActive == true) return` 防重复进入叠加 collector。`PortForwarding` / `CdpDebug` 的 `collectLatest`（快速 A→B 切换取消 in-flight refresh）语义原样保留。
  - CDP 保留"离开即停"（`CdpDebugScreen` 的 `DisposableEffect.onDispose { vm.stop() }`）——离开页面要收掉建在设备上的 9222 forward。顺带修掉一个既有 bug：旧 `stop()` 会**永久** cancel collector，而 CDP VM 是应用级单例 → "访问过 CDP 页 → 离开 → 再回来"之后不再自动连（代码注释自己承认"recreate the VM"，但不存在 recreate 的路径）。现在 `onPageEntered()` 是重建而非只挂一次。
  - 顺带修掉既有债：logcat 的 `it?.let{}` 跳过 null → 取消选中不停流；现在 serial→null 显式 `controller.stop()`。
- **B — `LogcatController` 增量节流发布**：每行 O(N) 的全量 `_lines` 赋值改为 `publishOnce()` 唯一发布路径 + conflated channel 固定间隔节流（`publishIntervalMs = 100`，构造参数可注入）。**刻意用节流而非防抖**：`collectLatest { delay() }` 在持续洪流下 delay 会被每行取消 → 永不发布（饿死）；`for (signal in flushSignal) { delay(); publishOnce() }` 保证洪流下每 100ms 必发一次。`clear()` / `setFilters()` 是用户显式动作，绕过节流直接 `publishOnce()`（publisher 挂在 stream job 下，流停时已随 `stop()` 取消）。这同时把 `2026-08-17-logcat-design.md` §2 的"每行 O(1) 增量进视图"拉回实现——旧的每行发布是**既有 spec 违约**。附带收益：`collectAsState` 的 Compose 重组从约 1300 次/秒降到 ≤10 次/秒（旧实现是每行一次重组，本身也是 CPU 灾害点）。
- **C — `CdpController._net` 补环形上限**：`_net.value = (_net.value + e.req.copy(...)).takeLast(netRingCap)`。原先只有 `_console` 有 `takeLast`，网络条目无限累积且每次追加都是全量复制（实测 30 分钟 452 条，速率慢、**不是**本次 1.2GB 的主因，但确是无上限增长）。新增构造参数 `netRingCap: Int = ringCap`（默认继承）。
- **D — 打包 JVM 堆参数兜底**：`desktop/build.gradle.kts` 的 `compose.desktop.application` 加 `jvmArgs += listOf("-Xms64m", "-Xmx512m")`。`-Xmx512m` 同时把 `MaxNewSize` 压到约 307MB（G1 强制 ≤60%×max heap）。实测连续运行 30+ 分钟的堆提交从 1160MB 降到 **140MB**。

**测试**：`:core` 按 TDD 先红后绿——`CdpControllerTest` 加 `net_ring_caps_dropping_oldest`；`LogcatControllerTest` 加 burst 节流发布 / 持续流不被饿死（锁死"节流而非防抖"）/ 环形截断语义不被批量发布破坏 三条，既有 6 条（start/ringCap/pause/clear/stop/setFilters）作回归网。`FakeAdbProcessRunner` 新增 `emitStreamLine`（给流"配速"，而非一次性灌完）。`:desktop` 每个 VM 加"未进入页面不触发任何 adb 调用"+"进入页面触发一次"两条状态机测试，另加 `LogcatViewModel` serial→null 停流、`CdpDebugViewModel` "离开再回来仍会连"两条针对性断言。既有断言旧自动行为的用例按计划改成先调 `vm.onPageEntered()`。

**待办（需真机验收）**：spec §10.2 的 7 步手工验收未在本会话跑，其中最关键的三条——① 启动后 60s 内 `adb` 进程列表**不应出现 `logcat`**；④ 选中设备后断开，`adb logcat` 子进程应消失（今天不会）；⑥ 离开 CDP 页后 `adb forward --list` 里 9222 应消失、再进入应能重连。

## v2 — gap-analysis roadmap (2026-08-24)

按 `docs/superpowers/specs/2026-08-21-gap-analysis-and-roadmap.md` 逐项推进。

### G2 — 系统信息查询页
- **新独立页「系统信息」**（导航 6→7，加在 System Ops 与 File Explorer 之间）：左侧分组命令列表（应用/显示/系统/网络四组，16 条）+ 右侧 `SelectableText` 输出区（等宽字体）+ 复制 + 导出（`FileDialog`，`sysinfo_<ts>.txt`，复用 DeviceInfo 导出模式）。顶部包名下拉（懒加载 `pm list packages -3`），需选包的命令（`pm path {pkg}` / `dumpsys package {pkg}` / `dumpsys meminfo {pkg}`）在选中包前禁用。命令清单数据驱动（`List<InfoCommand>`，加命令只改数据不改 UI）。
- **`:core` `CommandRunner.runShellCmd(serial, cmd): String`**：通用 `adb -s <serial> shell <cmd>` 执行器，整个 `cmd` 作为单个 `shell` 参数传给设备 `/system/bin/sh`（管道/重定向由设备 shell 解释，host 不做 shell 解析），返回原始 stdout **不 trim**（spec「原样返回」；与 `adbVersion` 的 `.trim()` 区分），非零退出抛 `AdbCommandException`。无新 Parser（输出给人看，原样返回，同 `deviceDetailReport`）。`DeviceRepository.runShellCmd` 一行透传。
- **命令模板细节**：grep 命令（`dumpsys package {pkg} | grep ...` / `dumpsys window | grep mCurrentFocus`）与 MAC 命令内嵌 `|| true` / `2>/dev/null`（grep 无匹配 exit 1、`eth0` 可能不存在 → fallback `wlan0` → `|| true` 保 exit 0，避免 `runShellCmd` 抛困惑错误）。
- **`SystemInfoViewModel`**：状态机 busy/result/error/currentCommand + packages/selectedPackage/packagesBusy/packagesError。`{pkg}` 替换前过 `^[A-Za-z0-9._]+$` 正则守卫防 shell 注入（包名来自设备自身 `pm list packages`，本就合法，守卫为纵深防御）。包列表懒加载（下拉首次展开时），无 collector → 无 `stop()`（守无死代码红线）。错误格式对齐 AppConsole（`AdbCommandException` 折叠 `--- adb stderr ---`）。
- TDD：`:core` 2 测试（`runShellCmd` 返回原始 stdout 含尾随 `\n` 证明不 trim + 非零抛异常）；`:desktop` InfoCommand 4 数据不变性测试 + SystemInfoViewModel 7 状态机测试（成功/失败含 stderr/需包守卫/替换/非法包名/包加载成败）。
- i18n：`nav_system_info` + 4 分组标题 + 16 命令名 + 状态串（zh+en）。
- 子代理驱动开发（SDD）执行：4 任务逐任务实现+审查（每任务 sonnet 实现+审查，opus 终审），终审后一波修复（删 `packagesLoaded` 死字段 + 删未引用 `si_running` key + `loadPackages` catch 对齐 runCommand 折叠 stderr），范围性复审干净。
- **待办（需真机验证）**：计划 Step 4 的 5 个真机场景（getprop 输出/复制/导出；需包命令未选包显红；选包后替换；MAC fallback；失败命令显红 + adb stderr）未在本会话跑（环境不便），合并前请用户在连接的设备上验证。

### G3 — adb 版本信息
- **Settings 页底部显示 adb 客户端版本**：`CommandRunner.adbVersion()`（host 命令 `adb version`，无 `-s serial`、不依赖 adb server）→ `DeviceRepository.adbVersion()` 委托 → `SettingsScreen` 首次组合时 `LaunchedEffect` 拉取，显示版本文本（`SelectableText`）；失败内联红字 + 原因；loading 转圈。i18n key `adb_version` / `adb_version_loading` / `adb_version_unavailable`（zh+en）。
- TDD：`adbVersion_returns_stdout_trimmed`（stub 用真实 platform-tools 37.0.1 输出）+ `adbVersion_nonzero_throws_adb_command_exception`。
- 期间发现并修复：上周一次中断会话直接改文件回退了一批已提交修复（LsParser Mon DD/reTcl、pair 配对码脱敏、test-d `\r\r\n` 过滤、大小写不敏感排序）+ 起了 G3 头但漏写 `CommandRunner.adbVersion()` 致 `:core` 编译不过。已 `git stash` 隔离那批乱改，干净重做 G3（HEAD 全部修复保留不动）。

## v2 — adb pair 完善 (2026-08-21)

`adb pair`（Android 11+ 无线调试配对）功能已存在，但有多处缺口，本轮修复：

- **配对码泄露进 DEBUG 日志**（`CommandRunner.pair`）：原日志行 `adb ${cmd.joinToString(" ")}` 把 6 位配对码写进 `%APPDATA%/AdbGui/logs/adbgui.log`，违反 CLAUDE.md「不记敏感数据」。改为 `adb pair <ip:port> <code-redacted>`。补 `pair_does_not_log_pairing_code` 单测（InMemoryLogger 断言不含配对码）。
- **「配对成功但连接失败」错误硬编码中文**（`DeviceListViewModel.pair`）：违反 i18n 约定。新增 `pair_success_connect_failed` i18n key（zh+en，`{0}` 占位），VM 改走 `Strings.t(...).replace("{0}", ...)`。补 `pair_success_connect_failed_uses_i18n_for_error` 单测（EN locale 区分 i18n 与硬编码）。
- **PairDialog 视觉/行为不一致**：唯一用 bare `TextField`（无 outline）的 dialog；端口/配对码无数字过滤、无 Number 键盘；无 `CircularProgressIndicator`；错误色硬编码 `Color(0xFFC62828)`；busy 时可点外部关闭中断配对。重写对齐 `ConnectDialog`：`OutlinedTextField` + 数字过滤（端口 5 位、配对码 6 位）+ Number 键盘 + padding 布局 + spinner + `MaterialTheme.colors.error` + busy 禁用 dismiss。纯 UI 重构，无行为变更。

### 待办（需真机录制）
- **PairResultParser fixture 真实化**（CLAUDE.md §4 要求 fixture 必须真实录制，不许手写）：当前 `PairResultParserTest` 用字面量字符串断言。需在开启无线调试的 Android 11+ 设备上录制 `adb pair <ip:port> <code>` 的成功/失败真实输出，存 `core/src/test/resources/fixtures/pair_*.txt`（首行注释标设备+版本+日期+命令，**不含配对码**），测试改读 fixture。若真实输出暴露 parser 漏匹配的变体，按 TDD 红→绿补修。

## v2 — scrcpy 投屏 (branch `feat/scrcpy`, merged to `master` 2026-08-20)

### scrcpy 投屏
- **EXTERNAL 投屏**：内置 scrcpy-win64 v4.1（自动解压到 `%APPDATA%/AdbGui/scrcpy/`）；`ScrcpyLocator`（override > 内置 > PATH）；`ScrcpyLauncher` 启动外部 SDL 窗口。EMBEDDED（JNA `SetParent`）预留禁用（"开发中"）。
- **启动选项面板**：`ScrcpyArgsBuilder`（纯函数 TDD）构建 CLI 参数；8 选项（分辨率限制/保持唤醒/息屏/置顶/全屏/最大帧率/关音频/录制）；MOD+key 快捷键对话框。
- **录制**：显式「录制」开关 + 选文件夹（JFileChooser）+ `scrcpy_<ts>.mp4`；**优雅停止**（WM_CLOSE 让 scrcpy finalize mp4，按进程 PID 找窗口，不强杀致损）+ 兜底强杀；停止后显示文件路径 + 打开/打开文件夹。
- **截图独立窗口**：`ScreenshotWindow`（真 Compose Window）；点击 → loading → 截图完成弹窗（`captureDone` 信号）；底部复制/保存（保存默认焦点）；`ContentScale.Inside` 不放大（清晰）；复制到剪贴板 + 状态反馈。
- **选项持久化**：`ScrcpyLaunchProfile` 存 `settings.json`，重启回填，开始投屏时保存。
- **按钮状态同步**：`proc.onExit()` 回调，scrcpy 窗口关闭后 Start/Stop 自动归位。
- **Settings**：scrcpy 路径覆盖（Browse=JFileChooser 支持粘贴 + 显示「当前使用」实际路径）；失败错误红底醒目透传（非零退出码 + scrcpy 输出尾部）。

### 基础设施修复
- **composable VM 必须 remember**：`Main` 的 `application{}` 里 root + 全部 VM/controller 用 `remember{}`（之前每次重组重建 → 丢实例态 + 泄漏 track 流；截图 bug 查多轮才定位）。`root.start()` 用 `LaunchedEffect(Unit)` 只跑一次。
- **adb start-server 缓存**：`AdbServerController` 缓存 `@Volatile started`，不再每命令 fork `adb start-server`（之前 5k+ 日志行/会话）；tracker 失败时 `invalidate()` 自愈（~2s 重启）。
- **runBinary 超时**：`JvmAdbProcessRunner.runBinary` 尊重 `timeoutMs`（async 读 + `withTimeoutOrNull` + 强杀）；截图 30s 兜底。
- **日志时间戳**：`FileLogger` 每行前缀 `[MM-dd HH:mm:ss.SSS]`。
- **run.bat**：项目根启动脚本（`run.bat clean` 强制重建 core/desktop jar，避免 stale-jar 假象）。


## v1 (branch `feat/adb-gui-v1`, 2026-08)

### 已交付功能
- **连接管理核心**：USB + 无线（`adb connect`）连接；多设备并存；设备历史持久化（`%APPDATA%/AdbGui/devices.json`：serial / 别名 / 类型 / 无线 IP:Port / 最后连接时间）；重连历史无线设备一键即连。
- **设备发现**：每 2 秒轮询 `adb devices`（见下方"真机修复"——`track-devices` 不可用）。设备插拔最多 2s 延迟反映到 UI。
- **应用管理**：列三方包（`pm list packages -3`）、安装（`install -r`）、卸载、清数据；失败内联显示 + adb 原文折叠。
- **设备信息**：`getprop` 解析型号 / Android 版本 / SDK / 序列号 / ABI / 分辨率。
- **截屏**：`adb -s <serial> exec-out screencap -p`；剥设备 shell 初始化 banner 后交 Skia 解码显示；Save 对话框默认文件名带时间戳（`screenshot_yyyyMMdd-HHmmss.png`）；Save 后提供 **Open image**（默认看图软件）+ **Open folder**（资源管理器选中该文件）两个可点击链接。
- **设置**：adb 路径覆盖（override > 内置 > PATH；v1 不内置 adb）；日志级别切换（INFO/DEBUG，默认 INFO）；打开日志文件夹；导出日志。
- **日志**：`%APPDATA%/AdbGui/logs/adbgui.log`，滚动 5 文件 × 2MB；记 adb 命令调用、设备轮询、server 生命周期、重连、未捕获异常。
- **打包配置**：jpackage MSI + 便携 AppImage（`desktop/build.gradle.kts` nativeDistributions + `packaging/README.md`）。

### 真机测试发现并修复的问题
- **`adb track-devices` 输出不是纯文本，是 adb 线协议帧**（`0017` = 4 位十六进制长度前缀 + 负载，无分隔符）——`TrackDevicesParser` 把 `001710.0.6.100:5555` 当成 serial，导致所有 `adb -s <serial>` 报 "device not found"。
  - 修复（`133d856`）：`DeviceTracker` 改为每 2s 轮询 `adb devices`（干净文本，`DevicesListParser.parse` 解析），不再维持 track-devices 流。代价：设备变化 ≤2s 延迟（v1 可接受）。**注意：spec §5.3 原写的是 track-devices 流方案，实际已改为轮询——spec 与实现在此处不一致，以本 CHANGELOG + 代码为准。**
- **`adb exec-out screencap -p` 的二进制流被设备 shell 初始化 banner 污染**（VIDAA 安卓电视会在 stdout 前面吐 "Init wrapper sys mutex successful. Pid:NNNN\n"），导致 Skia `Image.makeFromEncoded` 解码失败（"Failed to decode image"）。
  - 修复（`0adb784`）：`CommandRunner.screenshot` 扫描 PNG 签名 `89 50 4E 47 0D 0A 1A 0A`，从签名处截取到末尾，剥掉前置 banner；找不到签名抛 `AdbCommandException`。
- **错误路径三处缺口**（spec §7 要求命令失败内联显示）：(1) `DeviceListViewModel.connect` / `DeviceInfoViewModel.load` / `ScreenshotViewModel.capture` 失败后 `_error` 未清空，重试成功后旧错误残留；(2) `AppManagerViewModel.uninstall`/`clearData` 缺 try/catch，失败抛到 SupervisorJob 被吞、无内联提示；(3) `CommandRunner.screenshot` 对空字节未报错（离线设备 → 空图无提示）。
  - 修复（`e54440d`）：三处 VM 在方法入口清 `_error`；`uninstall`/`clearData` 补 try/catch 镜像 `install()`；`screenshot` 空字节 → 抛 `AdbCommandException`；各加回归测试。

### 后续增强
- **截屏文件名带时间戳 + Open image / Open folder 链接**（`7c6b0e6`）：Save 默认文件名 `screenshot_yyyyMMdd-HHmmss.png`；Save 成功后显示路径并提供两个可点击链接（Windows 上 Open folder 用 `explorer.exe /select,<path>` 选中文件）。
- **自动选中首个在线设备**（`d3df964`+`4743234`）：应用启动/当前选中无效时自动选第一个**在线**设备；选中要求设备在线——设备变 offline 即视为无效，自动清空旧数据（不再残留上一台设备信息）。永不抢走用户已选且仍在线的设备。
- **选中行高亮 + 切换设备自动刷新**（`b27bd59`）：侧栏选中行加浅色主色调背景；DeviceInfo/AppManager 的 VM 加 `selectedSerial.collect { load() }`，切设备即刷新（不用手点）。
- **重连已断开设备 + 右键上下文菜单**（`1fa94fd`）：`DeviceListViewModel.reconnect(ip,port)` 走 `repo.connectWireless`；设备行右键（`PointerButton.Secondary`）或点 ⋮ 弹菜单：Reconnect（仅无线+已断开）/ Rename / Disconnect / Forget。
- **导出设备详细信息 + Forget 确认弹窗**（`4ab6933`+`8d3c21a`）：DeviceInfo 加 Export 按钮，跑 getprop / wm size / wm density / meminfo / cpuinfo / dumpsys battery / df /data 拼成 .txt（每段独立、单段失败不中断），顶部带 Summary 概要段；Save 文件名 `deviceinfo_yyyyMMdd-HHmmss.txt`；存完给 Open/Open folder 链接。Forget 改为确认弹窗防误删。
- **多语言 i18n**（`02fa1c7`+`1eeb871`+`b8c5479`）：`ui/i18n/Locale.kt`（enum ZH/EN，可扩展）+ `Strings.kt`（Compose-state-backed，`t(key)` 查表，68 个 key 的 zh/en）；默认中文；Settings 页可切换语言、存进 `Settings.locale`；启动时在 UI 线程（`Main` 里 `runBlocking { settings.load() }` + `Strings.set`）设初始语言（不能在后台 scope 设——会在线程外创建 Compose state，首帧读取抛 "state created after the snapshot was taken"）；`Strings.set` 用 `Snapshot.withMutableSnapshot` 保证跨线程写安全。所有 UI 文案走 `Strings.t(...)`；`:core` 不含用户文案（异常信息保留 adb 原文）。导出报告的段标题随当前语言翻译。
- **测试修复**（`1eeb871`）：i18n 任务跑全量 desktop 测试时暴露 3 个遗留失败——DeviceInfo/AppManager VM 的自动刷新 collector（`init` 里 `selectedSerial.collect`）在测试 scope 上永不完成 → `UncompletedCoroutinesError`（改为 tracked `refreshJob` + `stop()`，测试调 `vm.stop()`）；Screenshot 测试因 banner 剥离修复后要求 PNG 签名而喂了无签名字节 → NPE（测试改喂 `0x89...` 签名前缀）。教训：后续功能改动后**只编译不跑测试**会漏这类回归——以后 UI 改动一并跑 `:desktop:test`。

### 已知技术债（不影响 v1 使用）
- `DeviceHistoryStore` / `SettingsStore` 用 `Dispatchers.IO`，`runTest` 下需轮询规避竞态——正经做法是给 store 注入 dispatcher，留作后续。i18n 任务的测试批量运行是第一个因此实际挂掉的场景。
- `DeviceRepository` 构造里 `runBlocking` 读首帧历史（毫秒级，可接受）。
- `NoDeviceSelectedException` 成了死代码（守卫移到 UI 层）；`DeviceTracker.clock` 参数未用；`DeviceRepository` 有空的 `scope.launch{}`；`JvmAdbProcessRunner.run` 大输出下 readText-before-waitFor 有死锁风险（v1 adb 输出都小，无影响）；`AdbProcessRunner.startStream` 已无调用方（DeviceTracker 改轮询后），保留为接口死代码；`DeviceTracker` FAILED 分支日志写 "backoff" 实为固定 2s 轮询。
- 镜像配置（`settings.gradle.kts` 的 Aliyun + `~/.gradle/init.gradle` + wrapper 的 Tencent）针对中国网络；Aliyun 是公开的、全球可达，非中国网络也能用（只是 Aliyun 优先）。若有非中国贡献者/CI，可条件化或回退到 canonical 源。
- **打包构建需完整 JDK 21**（含 jpackage + jmods）：Android Studio 的 JBR **不含** jpackage/jmods，只能运行/编译；要出 MSI/便携版需另装 Temurin/Zulu 并设 `JAVA_HOME`，MSI 还需 WiX 3.11。

### v1 范围外（后续阶段）
Shell 终端页 / Logcat 实时流 / 文件 push-pull / 投屏（scrcpy）/ 调试与系统操作（端口转发、`adb pair`、reboot/recovery、root/remount、monkey 压测）。见 spec §11。

---

## v2: Logcat 实时流 (branch `feat/logcat`, 2026-08-17)

### 功能
- **实时 logcat 查看器**：长驻 `adb logcat -v threadtime` 子进程，逐行流入 `:core` `LogcatController`（~10000 行环形缓冲，溢出最旧）。
- **过滤**：级别下拉（V/D/I/W/E/F 多选）+ 一个文本输入框（子串匹配整行 = tag+消息+时间戳+pid）。（tag/msg/pid 分字段 + package 过滤留后续——logcat threadtime 无 package 字段，package 过滤需 `pidof` 解析，较复杂，暂不做。）
- **控制**：暂停/恢复（暂停丢新行不积压）、清空、导出为 `logcat_<stamp>.txt`（+ Open/Open-folder 链接）、复制可见行。
- **流式自愈**：子进程死亡/异常 → 指数退避重启（1s→…→30s），3 次失败置 `FAILED` 继续尝试。
- **设备切换自动重起**：`LogcatViewModel` `selectedSerial.collect { controller.start(it) }`。
- **UI**：按级别着色（V/D 灰、I 黑、W 橙、E/F 红）、自动滚底（向上滚后右下角浮动 ↓ 跳回最新）、内联错误。

### 真机测试发现并修复的问题
- **`LogcatController` 最初用 `limitedParallelism(1)` 串行化 deque 变更 → 阻塞 `readline()` 占着单线程，把 `setFilters`/`clear` 饿死**（过滤/清空无反应）。改用 `Mutex`：runLoop 跑在多线程 `scope`（阻塞 readline 只占一个 Default 线程、不持锁），`onLine`/`clear`/`setFilters`/`start`-clear 用 `mutex.withLock` 串行化。教训：单线程 dispatcher confinement 不能给"含阻塞 I/O 的 runLoop"用，会饿死同 dispatcher 的控制调用。
- **过滤输入框绑定 controller 异步 StateFlow → 复选框不能取消、文本框不能打字**：`setFilters` 异步（mutex/serialDispatcher 路由），输入读旧快照。改为屏幕**本地 Compose 状态**驱动输入（同步），`setFilters` 异步只管过滤。
- **`LazyColumn key={it.raw.hashCode()}` → 重复行同 key 运行时崩溃**（`IllegalArgumentException`）→ 改 `itemsIndexed`（位置 key）。
- **自动滚底 `isScrollInProgress` 判定只覆盖"正在拖"**，用户静止向上滚仍被拽到底 → 改 `derivedStateOf` sticky-bottom（按最后可见 item 判定）+ 浮动 ↓ 跳回按钮。
- **导出 `runCatching` 静默吞 IO 错误** → 加内联 `exportError` 红条。
- **`catch(Throwable)` 吞 `CancellationException`** → 重抛（`stop()` 的 cancel 干净退出 runLoop，无瞬态 RECONNECTING）。

### 已知技术债（logcat）
- `stream: AdbStream?` 跨 `stop()`/`runLoop` 未同步 → stop-during-reconnect 边缘下一瞬子进程泄漏（非崩溃）。
- 暂停测试仅断言 status-toggle（channel 在 pause 前已 emit 完，文档化）。
- `Color.Black`/`Gray` 在暗色主题下 I/V/D 可读性差（v1 可接受）。
- tag/msg/pid 分字段过滤 + package 过滤未做（见上"功能"注）。

---

## v2: Shell 终端页 (branch `feat/shell`, 2026-08-17)

### 功能
- **一键开系统终端**跑 `adb -s <serial> shell`——侧栏 Shell 页一个 "Open Shell" 按钮，选中设备后启用。点击 → 拉起 OS 原生终端（Windows 优先 `wt.exe`，无则 `cmd.exe /K`），直接看到 `MTK9632:/ $` 真提示符。
- OS 终端原生处理 PTY / ANSI / 命令历史 / vim/top/less——app 不做 in-app 终端模拟。
- adb 路径用 `AdbLocator` 解析（override > bundled > PATH），含空格加引号；进程 detached（不 `waitFor`）。

### 实现要点
- `:desktop/platform/ShellLauncher` 接口 + `WindowsShellLauncher`（`buildArgs` 纯函数可测：wt-vs-cmd + 引号；`open` detached 起进程）+ `FakeShellLauncher`（测试捕获）。
- `ShellScreen` 无 VM（纯 UI + 回调）；`onOpenShell` 在 Main 接驳：`runBlocking { root.locator.locate() } → launcher.open`。`ShellScreen` 包 `runCatching` + 内联红条（IOException / AdbNotFoundException 不崩、spec §5 内联错误）。
- `CompositionRoot.locator` 由 `private` 改 `val`（供 Main 调）。
- `:core` **零行改动**——复用 v1 的 `AdbLocator`。

### 已知技术债（shell）
- 错误条硬编码 `Color(0xFFFFCDD2)`（应 `MaterialTheme.colors.error`，暗色主题可读性）。
- SHELL nav 按钮无 `if (vm != null)` 守卫（总是渲染——安全，Main 总接驳）。
- `runBlocking` 在 UI 线程解析 adb 路径（极小读取；可启动时缓存）。
- adb-not-found 点击时内联报错（非 spec §5 "置灰"——需 eager locate 才能预置灰，可接受）。
- 无 VM/Compose 测 ShellScreen（无状态；launcher 由 S1 测；真机冒烟手动）。

---

## v2: 系统操作页 (branch `feat/debug-ops`, 2026-08-17)

### 功能
- **System Ops 页**：6 个按钮——4 个重启（正常 / 到恢复 / 到引导 / 到侧载）+ root + remount。
- 重启类**弹确认框**（会断连设备）；root/remount 直接执行（生产版无害失败）。
- **成功显示 adb stdout**（绿色信息条，如 `adbd is already running as root`）；失败红色错误条（含 adb 原文折叠）。
- `:core` 加 `RebootMode` enum + `CommandRunner.reboot/root/remount`（返回 stdout）+ Repository 暴露 + 4 单测。

### 实现要点
- `RebootMode` enum（`com.adbgui.core.domain`），`CommandRunner.reboot(serial, mode)→String` / `root(serial)→String` / `remount(serial)→String`（走 `runCmd`，失败抛 `AdbCommandException`）。
- `SystemOpsViewModel`（`error`/`message`/`busy` StateFlow；success → `message`=stdout，failure → `error`；clear on op start）。
- `SystemOpsScreen`（6 按钮 + 确认 AlertDialog + 绿/红信息条 + 空状态）。
- i18n：`system_ops`/`nav_system_ops`/`reboot*`/`root_op`/`remount_op`/`reboot_confirm_*`（zh+en）。

