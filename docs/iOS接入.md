# iOS 接入

SomaLoop 2 SDK 0.2.5 / build 47 支持 iOS 15 及以上。主模块为 `SomaLoopSDK`；限时原始 ECG 等研究入口使用 `SomaLoopExperimental`。

## 安装

1. 保持交付包 `ios/SomaLoopSDK-Package` 完整，在 Xcode 的 **Add Package Dependencies → Add Local** 中选中该目录，添加 `SomaLoopSDK` 产品；需要研究入口时另加 `SomaLoopExperimental`。
2. 在 `Info.plist` 设置 `NSBluetoothAlwaysUsageDescription`。需要后台蓝牙时启用 **Background Modes → Uses Bluetooth LE accessories**，并按下述生命周期接入。
3. 为 SDK 提供可写会话目录。SDK 文件在设备首次解锁后可访问；系统重启后首次解锁前不能保证恢复。
4. 安装完整 Xcode，并在 Xcode Settings 中选择 Command Line Tools；安装 Homebrew 后执行 `brew install xcodegen`。运行 Demo 时，先在 `ios/SomaLoopSDKDemo` 执行 `xcodegen generate`，再打开生成的 `SomaLoopSDKDemo.xcodeproj`，并配置签名团队。

XCFramework 包含设备及模拟器架构。已发布 0.1.11/build27 使用 Apple Swift 6.1.2 构建；包清单 tools-version=5.10 是清单解析要求，不是已验证的最低 Xcode 版本承诺。当前制品验证摘要见随包 release-report.json。升级时替换完整 Package，保持主库与研究库版本一致。`SomaLoop.version` 为版本号，`SomaLoop.buildRevision` 为源码与构建输入指纹；数字构建号见随包 `build-identity.json` 的 `buildNumber`。

## 蓝牙配置：状态恢复与纯前台

从 0.1.16 / build 33 起，推荐使用可抛错的显式模式初始化。先在 **App target** 的 Info.plist 配置使用说明；启用状态恢复时还必须包含后台蓝牙模式：

```xml
<key>NSBluetoothAlwaysUsageDescription</key>
<string>连接您选择的手环并读取设备数据。</string>
<key>UIBackgroundModes</key>
<array>
    <string>bluetooth-central</string>
</array>
```

Xcode 对应 **Background Modes → Uses Bluetooth LE accessories**。把这段配置放在 SDK framework 的 plist 中不生效。状态恢复标识必须非空，对同一逻辑控制器保持稳定，不同存活控制器使用不同标识。

```swift
// 状态恢复：要求上面两项配置。
let client = try SomaLoopClient(
    storageRoot: root,
    bluetoothMode: .stateRestoration(identifier: "your.app.somaloop.central")
)
// 或纯前台：只要求 NSBluetoothAlwaysUsageDescription，不传系统恢复选项。
let foregroundClient = try SomaLoopClient(storageRoot: otherRoot, bluetoothMode: .foregroundOnly)
```

上面是两种可选接入方式，通常只创建一个客户端；不同客户端不能共用同一个 storageRoot。`.foregroundOnly` 不启用系统蓝牙状态恢复，不承诺后台采集或进程终止后的自动恢复；离开前台时由 App 停止任务，并继续转发已有生命周期接口。

可在创建客户端之前调用 `try BluetoothMode.foregroundOnly.validateConfiguration()`，它不创建蓝牙控制器、不弹权限请求。配置错误抛 `BluetoothConfigurationError`：`missingUsageDescription`、`missingBackgroundCentral` 或 `invalidRestorationIdentifier`，`localizedDescription` 指明需要补充的 plist 字段。这与权限拒绝 `permissionDenied`、蓝牙关闭 `bluetoothUnavailable` 不同。

旧的非抛错 `SomaLoopClient(storageRoot:restorationIdentifier:)` 保持兼容，默认仍启用状态恢复。无效配置不会创建 `CBCentralManager`；可立即检查 `client.bluetoothConfigurationError`，后续扫描或连接也会抛相同配置错误。不要传空字符串来关闭恢复，改用 `.foregroundOnly`。这里校验 iOS 主 App 的配置，不替代用户授予蓝牙权限，也不验证签名或后台运行效果。

## 发现与连接

```swift
import Foundation
import SomaLoopSDK

let root = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
    .appendingPathComponent("SomaticAISessions")
let client = SomaLoopClient(
    storageRoot: root,
    restorationIdentifier: "your.app.somaticai.central"
)

// 先注册事件流，再开始扫描；宿主持有观察任务并处理任务结束。
let events = await client.events()
let observation = Task {
    do {
        for try await event in events {
            switch event {
            case .discovery(let device):
                print(device.id, device.name ?? "未命名设备", device.discoveryKind)
            case .error(let code, let detail):
                print(code, detail)
            default: break
            }
        }
    } catch {
        print("事件订阅结束", error)
    }
}
try await client.scan()
```

扫描没有“所有设备已返回”的完成通知。列表按 `DiscoveredDevice.id` 更新，名称不能用作数据库身份键或功能准入依据。设备选择完成后调用：

`discoveryKind` / `discoveryEvidence` 是 0.1.13/build29 新增的候选提示。`candidate` 表示广播信息匹配，`unknown` 表示尚无识别依据；两者都应在连接后检查分项能力。候选提示不代表已建立当前客户端连接或完成身份核对。

```swift
func connectSelected(_ device: DiscoveredDevice, client: SomaLoopClient) async throws {
    await client.stopScan()
    try await client.connect(device)
    let capabilities = await client.capabilitySnapshot()
    print(capabilities)
}
```

`retrieveConnectedDevices()` 可查询同一宿主当前已连接的兼容服务外设，返回列表本身不会建立本客户端连接，仍需 `connect(_:)`。`scan()` 也合并这份系统列表。系统查询得到的 `rssi == 127` 表示未知，应排除出信号强弱排序。此查询不是已配对列表，也看不到仅连接在另一台手机上的设备。

## 读取

以下代码由宿主在连接就绪、客户端空闲时调用：

```swift
func readTemperature(client: SomaLoopClient) async throws -> HistoryBatch {
    let batch = try await client.readHistoryBatch(.temperature)
    // 这是单页查询；完整原文保存与续页使用下方 saveHistoryPages 示例。
    print(batch.records.count, batch.notificationCount, batch.complete)
    return batch
}

func readSport(client: SomaLoopClient) async throws -> HistoryBatch {
    try await client.readHistoryBatch(.sport)
}
```

`complete` 与 `interruption == nil` 必须同时检查。需要续页时，仅在原连接、同类未结束读取中使用 `continuation: true`；跨连接恢复使用带 checkpoint 的 `synchronizeHistory`。详细字段和时间规则见[数据语义](数据与时间语义.md)。

`nil`、零和字段缺失分别保存；不要把无效心率的空值改成 0，也不要把有效的零步数丢弃。保存方式见[数值与缺失](数据与时间语义.md#数值单位与缺失)，再次读取及事务保存见[增量同步示例](数据与时间语义.md#增量同步与-clockepoch)。

SDK 支持有效四字节 BCD 固件版本 ≥0.0.8.8，全部 15 类历史（包含 alarms）及独立闹钟设置读取为 C，默认直接读取。闹钟入口为 `readSettings(.alarms)`，只有完整列表才返回；需要保留部分结果时使用历史批次入口。各接口的固件范围和读取选项见 [API 与错误码](API与错误码.md)。

## 完整分页：先保存原文，再判断结束

下面的循环适用于一次连接中的一个历史类型。每次调用新建目录，按页保存完整 `HistoryBatch`，不会把 `complete == false` 直接判为失败：

```swift
enum HistoryExampleError: Error { case pageLimitReached }

func saveHistoryPages(client: SomaLoopClient, kind: HistoryKind,
                      exportRoot: URL) async throws -> URL {
    let directory = exportRoot.appendingPathComponent(UUID().uuidString, isDirectory: true)
    try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
    var continuation = false
    for page in 1...1000 {
        try Task.checkCancellation()
        let batch = try await client.readHistoryBatch(kind, continuation: continuation)
        let file = directory.appendingPathComponent(String(format: "page-%04d.json", page))
        try JSONCoding.encoder().encode(batch).write(to: file, options: .atomic)
        // 原文保存成功后才允许续读。类型化转换应另存，失败不能替换为空成功。
        if let interruption = batch.interruption { throw interruption }
        if batch.complete && !batch.continuationAvailable { return directory }
        guard !batch.complete && batch.continuationAvailable else { throw SDKError.protocolMismatch }
        continuation = true
    }
    throw HistoryExampleError.pageLimitReached // 本地上限，不是设备结束标记。
}
```

| 返回状态 | 示例处理 |
| --- | --- |
| complete=false、无 interruption、continuationAvailable=true | 正常待续页；保存后继续 |
| interruption 非空，即使同时 complete=true | 保留当前页，标记不完整，不再请求下一页 |
| complete=true、无 interruption、continuationAvailable=false | 保存后标记本次传输完成；0 条也可以是合法空结果 |
| 无中断但结束/续页标志矛盾 | 保留原文，报 protocolMismatch，不猜测完成 |

示例循环运行期间，App 应独占该客户端的历史读取，禁用切换类型、重连或启动另一读取的入口。断连、换类型、重新开始后不复用旧 continuation；重新调用从第一页开始，保存到新目录，不把两轮结果简单相加。持久化失败立即停止续页；目录中的已存页面仍保留。上述函数抛错时也不要删除原文目录。

交付 Demo 的 `HistoryPageExport.swift` 是完整可运行版本：支持选择 15 类历史，保存 `page-NNNN.json`、可选 `typed-NNNN.json` 和 `report.json`（页数、记录数、SHA-256、类型转换错误、传输完成/中断状态、设备与构建身份）。每页原文和报告先保存，再进行下一次读取。类型化失败不写空数组冒充成功；文件写入失败不继续请求。导出按钮使用系统文件选择器复制这次目录，不自动上传。原文保留设备日期、空值和零值，不自动校时、清除或改写异常年份。

“本次传输完成”只说明这次读取正常结束，不保证包含设备整个使用周期的全部历史，也不代表所有单位、时间与业务语义已验证。


## 限时原始 ECG

```swift
import SomaLoopExperimental

func recordRawECG(client: SomaLoopClient) async throws -> ECGRecording {
    let recording = try await SomaLoopResearch(client: client).recordECG(seconds: 60)
    print(recording.packets.count, recording.stopConfirmed, recording.interruption as Any)
    // 保存 packets；frames 和 receptionSummary 提供帧及接收统计。
    return recording
}
```

合法时长为 30 至 300 秒。raw ECG 在支持范围内默认可用，调用时客户端须已连接且空闲。`recording.frames` 提供类型化原始帧，包括设备原始计数与序号；`recording.receptionSummary` 统计实际接收样本数和相邻序号不连续次数。

保存完整或部分结果，并分别处理 `interruption` 和 `stopConfirmed`：前者描述录制中断，后者表示停止是否得到确认。请求时长与接收样本数应分别保存。字段定义见 [ECG 返回语义](数据与时间语义.md#原始-ecg)。

## 生命周期

每个逻辑蓝牙控制器长期持有一个客户端。正常断连和重连复用它；不同存活客户端使用不同且稳定的 `restorationIdentifier`，同一控制器跨进程沿用原标识。

每个实际 `storageRoot` 只供一个客户端使用，多个客户端使用不同目录。交接同一目录前，先等待原客户端的 `shutdown()` 完成；`shutdown()` 完成本轮停止尝试及会话存储关闭后释放目录；交接前也要等待宿主发起的其他 SDK 调用结束。目录被占用或失效时操作返回 `storageFailure`。保留 `.somatic-storage.lock`、会话目录及待停止记录，不通过删除文件解除占用；锁文件存在本身不表示仍被占用。目录保护独立于蓝牙控制器标识和设备身份核对，交付状态见[版本记录](../CHANGELOG.md)。

需要继续本地待处理采集时，在启动初期调用 `resumePendingSession()`；多条待处理会话返回 `busy`，应明确选择 `resumeSession(directory:)`。恢复可能重连设备并继续尚未请求停止的会话，宿主界面应展示相应采集状态。

选择会话时，`storageRoot` 必须对应原会话的父目录，会话须为它的直接子目录；符号链接别名按实际目录核对。待停止意图由恢复流程处理，恢复继续核对原设备 MAC、固件及日期。

界面前后台切换调用 `setHostBackground(_:)`。用户停止时立即调用 `stopCapture()`；即使设备离线也会先保存停止意图，身份匹配后处理关闭。不要在普通前后台切换时调用 `shutdown()`。

整体结束使用时调用 `shutdown()`，结束观察任务并释放引用。蓝牙管理器释放和物理断链回调可能晚于方法返回。强制退出、禁用蓝牙、没电及系统后台调度可能中断会话；宿主应保存停止意图并处理恢复结果。会话文件与恢复流程见 [采集与马达节拍](采集与马达节拍.md)。

## 独立 ACC、电量与接触状态

连接就绪且客户端空闲时读取电量或短时检查接触状态；完成后再开始采集：

```swift
let battery = try await client.readBattery()
let contact = try await client.readWearState(timeoutSeconds: 5)
let session = try await client.startCapture(mode: .accOnly, durationSeconds: 60)
// 用户停止或完成业务采集后：
let stop = try await client.stopCaptureWithResult()
print(stop?.outcome as Any, stop?.cleanupPending as Any)
let export = try await client.exportSession(to: root.appendingPathComponent("Exports"))
print(export)
```

独立 ACC 会话支持保存、导出及同身份恢复，最多七天；Demo 提供独立 ACC 按钮和包数/样本数。`readWearState` 会短暂启动 PPG 接触检测，其观察时长不含写入与关闭确认时间。采集中读取电量或主动检查接触状态会返回 `busy`；电量充电码、物理单位及未确认的佩戴事件保持未知。升级须补齐新增枚举分支，并按[API 与错误码](API与错误码.md)处理停止未确认。

0.1.13/build29 的实时保存入口为 `.ppg(PPGRecord)` / `.accRecord(ACCRecord)`，直接使用 `record.frame` 和 `record.receive`。旧 `.acc` 同时保留，不能把两个事件重复上传；接收时间及原始文件/行定位已由 SDK 关联，详见[实时帧](数据与时间语义.md#实时帧与接收记录)。App 单元测试可使用[公开值构造器](数据与时间语义.md#应用单元测试)，不需自行解析原始通知。

## PPI RMSSD（0.1.11 正式算法）

新接入可使用 `let results = try PPIHRV.fromSyncResult(ppiSyncResult, readIdentifier: readID)`，从完整 PPI 同步结果绑定设备、读取和时钟纪元上下文，默认启用 `screened` 质量策略。仅有 `ppiBatch` 时使用 `try PPIHRV.fromBatch(ppiBatch, qualityPolicy: .screened)` 并自行保存来源上下文。结果为窗口 RMSSD 或 null／原因；满足宿主测量场景和聚合规则后才参与个人基线、评分和提醒。原入口省略质量参数时保持兼容门槛。质量诊断、版本与迁移见[数据与时间语义](数据与时间语义.md)。采用对应候选构建或后续正式二进制包，并重新编译应用。

`readWearState` 和独立 ACC 持久采集适用于有效 BCD ≥0.0.8.8 的固件。佩戴检查观察 1–10 秒。`durationSeconds` 必须有限、>0 且 ≤604800，省略为 86400。

`stopCaptureWithResult` 的 `acknowledged`、`quiescent` 均释放本地会话；`unconfirmed` 保留待清理，最多两次停止尝试。只在 `acknowledged` 时 `stopConfirmed=true`。需要人工结束本地待处理时，按[采集与马达节拍](采集与马达节拍.md)调用 `abandonPendingCapture`；不要删除会话目录。

## 读取与修改设备名称

下例中的改名仅用于低于 0.1.2.8 的准入固件。新协议可读名称，写入前请检查 deviceNameWrite。

```swift
let reading = try await client.readDeviceName()
print(reading.name ?? "编码未确认") // 设备字段；不保证是广播名
let receipt = try await client.setDeviceName("TBSoma")
print(receipt.requestedName, receipt.advertisementVerified) // false：尚未重扫验证
try await client.disconnect()
try await client.scan() // 从 discovery 事件取得实际名称，再连接核对身份
```

名称限定为 1–12 个可打印 ASCII 字符（不能全为空格）。固件可能自动添加 `V5 `；`readDeviceName` 可能继续读到旧字段。发生超时或断连后先重扫，不自动重发。字段和应答语义见[API 与错误码](API与错误码.md#设备名称读取与改名)。

## 恢复出厂

`factoryReset` 适用于有效 BCD ≥0.0.8.8 的固件。App 操作前提示用户准备已通电的充电底座、保存所需数据；请求后需取下再放回底座唤醒，名称和部分设置会恢复，部分历史可能保留。按[恢复出厂](恢复出厂.md)完成一次性确认、单次请求、持久结果查询、只读核验及显式校时，不自动重发。

## 扫描与选择设备的 App 状态

`scan()` 在扫描启动后返回，不会等待用户选择设备。把 App 的 busy 标记限定在这次启动调用内；`.scanning` 期间保持已发现设备可选。选择时先 `await client.stopScan()`，再 `try await client.connect(device)`；`.connecting` / `.identifying` 期间禁用重复选择，并展示进度，到 `.ready` 后读取新的能力快照。扫描没有“全部设备已返回”的完成通知。

系统或原生 App 显示“已连接”，不代表这个 SDK 客户端已经连接、发现服务并核对身份。当前 Demo 按设备 ID 更新列表，支持扫描中选择、先停扫再连接，并在断连后清除旧能力状态。


## 蓝牙状态与恢复诊断

`await client.bluetoothStateSnapshot()` 返回 SDK 自有 central 的最近原生观察。`state` 区分 `unknown`、`resetting`、`unsupported`、`unauthorized`、`poweredOff`、`poweredOn`，`nativeRawValue` 保留原生整数。Replay 和配置未创建 central 时返回 nil。关闭后的查询保留最后观察，结合诊断中的 `closing` 判断生命周期。

```swift
let diagnostics = await client.bluetoothDiagnostics()
for try await event in await client.events() {
    switch event {
    case .bluetoothState(let snapshot):
        print(snapshot.state, snapshot.sequence)
    case .bluetoothRestoration(let restoration):
        print(restoration.peripheralCount)
    default:
        break
    }
}
```

每个新订阅先接收已有状态，再刷新原生快照。同一管理器代际的 `sequence` 单调递增，重复或迟到查询不会覆盖新状态。`observedAtUnixMilliseconds` 为墙钟观察时间，`observedAtUptime` 为主机单调时钟秒，均描述宿主观察时间。`managerGeneration` 在该 central 生命周期内固定。

`bluetoothDiagnostics()` 同时返回客户端与连接代际、连接状态、当前操作、采集及恢复活动、关闭状态和最近系统恢复观察。查询跨越原生队列和客户端 actor，属于诊断观察。`poweredOn` 后仍须等待连接 `ready` 及设备身份核验。`bluetoothRestoration` 记录系统回调，后续连接结果继续通过连接事件观察。

`SDKEvent` 新增两个分支，宿主的穷尽 switch 需补充分支或 default 并重新编译。普通断连恢复继续使用 `setConnectionRecoveryTarget(id:expectedMAC:)`，退出账号或撤销绑定时清空目标，释放客户端时调用 `shutdown()`。关闭后新事件订阅立即结束。

原生连接入口等待蓝牙就绪时最多进行 50 次、每次间隔 100 毫秒的状态检查，另计队列调度时间。`unauthorized` 返回 `permissionDenied`，`unsupported` 返回 `bluetoothUnavailable`，`unknown`、`resetting`、`poweredOff` 在等待结束后仍未恢复时返回 `bluetoothUnavailable`。等待期间支持任务取消。宿主应结合实际状态显示提示，并在 poweredOn 后恢复获授权的工作。

系统蓝牙恢复启动时，App 应在启动流程尽早使用原来稳定且唯一的 restoration identifier 创建客户端，并订阅事件。启用 `UIBackgroundModes` 的 `bluetooth-central`，将前后台变化传给 `setHostBackground`。SDK 在重连流程中设置 peripheral delegate、发现服务及通知特征、启用通知，再进行设备身份和固件核验，完成后发出 ready。持久采集由恢复会话入口和监督器协调，避免多个客户端争用同一设备或目录。

iOS 决定何时重新启动应用。用户从多任务界面强制退出通常会抑制蓝牙后台重启，需要再次打开 App。系统终止后的恢复取决于当时注册的蓝牙任务和系统条件，恢复回调与 ready 分别记录。本轮具体手机覆盖以验收记录为准。[Apple TN3115](https://developer.apple.com/documentation/technotes/tn3115-bluetooth-state-restoration-app-relaunch-rules)
