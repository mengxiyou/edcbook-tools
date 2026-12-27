# EDCBook NFC 0.9.6 · Android

不依赖 AndroidX 的 Java 工具，通过 `NfcA`、`NfcF` 和 BLE GATT 向 PaperMono 上传文件。
界面跟随 Android 的深浅色设置。首页和上传页共用状态图与操作区，图片在独立页面编辑。

## 使用

1. 在 Mono 的连接服务中开启“NFC 推送”。右上角的 NFC 指示灯显示手机开关状态，点按可打开系统设置。橙色表示 NFC 不可用，蓝色表示准备或传输中，青绿色表示已感应设备或保存成功，红色表示失败。图标和短标题同步变化。
2. 点底部横排的“图片”“书籍”或“字体”选择文件。书籍支持 TXT、EPUB、MOBI、AZW3、AZW、PRC、FB2 和 FB2.ZIP，字体支持 EDB-BIN（`.bin`）、TTF 和 OTF。
3. 图片可拖动边角或移动选区。点“旋转”顺时针转 90°，点“翻转”将当前画面左右镜像，再点一次恢复。点“还原”重置选区和方向。点“自由”切换 3:5 屏幕比例，点“3 : 5”恢复自由裁剪。选区输出为 480 × 800。锐化和均衡都按裁剪后的成图自动拉伸对比度，输出固定 16 灰阶的 PNG8。默认的锐化模式将更多暗色和亮色归入纯黑和纯白，不加抖动。均衡模式先量化为 64 级灰阶，再按 Mono 的 4 × 4 矩阵抖动到 16 级。原色保留 RGB/RGBA，不拉伸对比度。点“预览”查看实际编码效果，点图片或“裁剪”回到编辑。
4. 编辑页默认开启“关机保活时显示”，这项设置用于 Mono 关机保活时接收图片。点“发送”进入等待状态，开始传输前可点铅笔重新编辑。
5. 选好文件后让手机贴近 Mono，即可自动上传。建立连接期间自动重试仍显示“正在连接”。Mono 确认开始接收后，传输中断才显示“等待重连”。圆环内百分比下方显示已传和总大小。NFC 传输需始终贴紧 Mono，蓝牙传输时保持在附近即可。写完后等待 Mono 确认保存。成功时首页显示对勾和结果，可直接选择下一个文件。断线或从后台返回会尝试续传。点“取消”或返回可中止尚未提交的传输。失败时可重试、重新编辑图片或返回。
6. 点右上角“信息”查看 App 版本和使用说明。Release 不记录或导出会话日志。Debug 在信息窗口中点“保存日志”，可用系统文件选择器导出本次会话 TXT。日志记录文件准备耗时、页面生命周期、ReaderMode、标签回调、连接尝试、无进展计数、用户取消、慢收发（WRITE/STATUS ≥100ms）、向前超时、按需补片、STATUS、BUSY 和恢复偏移；包含文件名、URI 与 UID，不包含上传文件正文。每次连接结束或中断时另记录分片协商、手机单帧上限及速率汇总：有效字节数、分片数、I/O 次数、重试次数、有效吞吐量、平均/最大/P95 收发耗时及 ≥20/50ms 次数。

文件不超过 32 KiB 时继续走 NFC v4。超过 32 KiB 时，NFC 先唤醒 Mono 并交换 BLE 地址、地址类型、随机会话令牌和上传 ID，App 再按地址直接连接 GATT。Android 12 及以上需要 `BLUETOOTH_CONNECT` 权限，不需要 Wi‑Fi 权限或热点对话框；BLE 不可用或权限被拒绝时回退 NFC，中断则按同一上传 ID 和真实偏移续传。Debug 日志头记录 App 版本，令牌不写入日志。

Mono 开机时，开始传输的握手会让设备从当前页面切换到 NFC 推送页。图片保存后全屏预览，不更改关机图。推送页和预览都忽略触摸，按任意实体键返回原页面。传输中按键会取消当前上传，保存成功后按键会保留文件并重新扫描书库、字体和图片。关机保活接收期间按电源键会取消上传并正常开机。手机收到“Mono 已取消上传”后停止自动续传，点“重试”会从头发送。

Mono 处于 NFC 关机保活时，书籍、字体和关闭“关机保活时显示”的图片只保存，屏幕保持原关机画面；旧文字和 1bpp 内容也不会刷新屏幕。只有图片上传成功且开启“关机保活时显示”，才跳过 Logo/启动页并进入本次图片的关机图流程。

保存位置：

- 书籍：`/book/原文件名`。
- 字体：`/font/原文件名`。
- 图片：编辑后的标准 PNG，`/pic/原文件名.png`。
- 重名文件自动追加 ` (1)`、` (2)` 等序号，不覆盖旧文件。写入完成并校验通过后才会发布到目标目录。

首页、图片编辑和上传页在前台时使用 ReaderMode 接管标签并关闭平台 NFC 提示音。读卡重启期间仍注册前台分发。系统会通过应用内显式广播把标签交给当前前台页，迟到的事件不会把首页或编辑页重新置顶。ReaderMode 已接管时忽略旧分发，只有符合 Mono 特征的 NFC-A 或 NFC-F 标签会触发感应提示或上传。上传完成或失败后仍接管标签，不自动开始新任务。

从系统设置返回、收起快捷面板或收到 NFC 开关广播后，App 会读取实际开关状态。前台在读卡未启动时每 500 ms 复核一次，正常读卡时每 2 秒复核一次。开关和接管状态未发生变化时，检查不会重启读卡或打断传输。

切到系统文件选择器、其他应用或后台时，Android 接管 NFC。选文件和页面切换前，App 会请求系统暂时忽略已经感应到的 Mono，返回后恢复发现。系统文件选择器中首次贴近的新标签仍可能触发系统提示。

## 构建环境

- JDK 17
- Android Gradle Plugin 8.13.2
- Gradle 8.13
- Android SDK Platform 35、Build Tools 35.0.0、Platform Tools

在 Linux 或 WSL 中运行 `./scripts/setup-sdk.sh` 安装 SDK，按提示审阅并确认 Android SDK 条款。在 Windows 上可以使用 Android Studio 的 SDK Manager 安装对应组件，然后打开本目录。命令中的 `./gradlew` 在 PowerShell 里换为 `.\gradlew.bat`。

```bash
export ANDROID_SDK_ROOT="${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}"
export ANDROID_HOME="$ANDROID_SDK_ROOT"
./gradlew :app:assembleDebug
```

生成 `app/build/outputs/apk/debug/app-debug.apk`，可用
`adb install -r app/build/outputs/apk/debug/app-debug.apk` 安装。

使用 `./gradlew :app:assembleRelease` 构建 Release。该变体开启 R8，移除日志记录和导出路径。
产物 `app/build/outputs/apk/release/app-release-unsigned.apk` 需要在仓库外用应用签名密钥签名。
同包名覆盖升级须沿用原签名。Debug 和 Release 使用不同签名时不能直接覆盖安装。

连接 Android 模拟器或测试手机后，运行 `./gradlew :app:connectedDebugAndroidTest` 可验证裁剪手势、照片方向、量化抖动与原色预览、文件类型与文件名检查。测试还会模拟 NFC 开关、页面恢复、前台分发和握手重试。系统标签弹窗和射频传输需在 NFC 手机上验证。

## 手机与 PaperMono 实测

使用已授权 ADB 的 Android 实体手机，保持亮屏、解锁并开启 NFC。通过 USB 连接运行配套 Debug-E2E v2 固件的 PaperMono，确保 TF 卡可写。测试固件只在本次启动时跳过开机防误触，原设置保留。普通发行固件缺少控制接口。脚本不会自动刷机。

在工具仓库根目录执行以下命令。将示例串口和固件目录换成实际值。`--edcbook` 需要指向含 `test/e2e/protocol.py` 的可信工程。多台手机同时连接时用 `--phone` 选择。

```powershell
python -m pip install pyserial==3.5
python scripts/nfc_e2e.py --mono-port COM7 --edcbook ../edcbook --preflight
# 保持手机 NFC 感应区对准 Mono
python scripts/nfc_e2e.py --mono-port COM7 --edcbook ../edcbook
```

预检只读取状态。完整测试会构建并安装 `cn.edcbook.nfc.e2e` 及其测试包，按需启用 NFC 推送，分片上传测试文本，核对提交回执和 TF 卡文件的长度、SHA-256，并恢复推送开关。手机测试包和 Mono 的 `/book/EDC_E2E_<随机编号>.txt` 会保留以供复查。请勿公开串口或手机原始日志。

## 主机测试

在本目录运行 `python tests/host/verify.py`。使用 Python 3.10 以上及 JDK 17 即可验证 NFC 引导、BLE 会话、分片、续传和超时。模拟系统 API 的测试桩在临时目录编译，不会打进 APK。

## 协议与边界

单开推送时使用 NFC-A。与有效门禁模拟同时开启时，门禁保留在 NFC-A，推送自动切到 NFC-F。手机发现阶段从 F 开始，分时扫描 A 和 F，切换前先释放旧 ReaderMode，前台分发始终接管。选中设备后按当前技术及完整 UID/IDm 续传，不向门禁身份发送推送命令。NFC-F 外层依次为含自身的长度、请求 CA 或响应 CB、8 字节 IDm 和 v4 帧。单帧上限扣除 10 字节外层。NFC-F 的系统在场检查间隔设为 600ms，避开保存和蓝牙引导时 150ms 的查询间隔。系统明确报告标签失效后，关闭旧连接并按原 IDm 重新发现。设备显示「已暂停」时，先退出 U 盘模拟、在线配置或互动投屏，等待主机归还 TF 卡或热点关闭。仍开启的 NFC 项目会自动恢复。

v4 协议使用 NFC-A 原始帧或 NFC-F 封装，不使用 MIFARE Classic 密钥，须配套使用 v4 App 和 Mono 固件。BEGIN 携带文件名、类型、长度、CRC、尺寸和本次选项；WRITE 默认按 96 B 分片（旧端为 24 B，手机单帧能力不足时继续下调）并按确认偏移续传，COMMIT 在完整校验和落盘后才返回成功。图片选区始终拉伸为 480×800；锐化和均衡输出 16 色调色板 PNG8，原色输出 RGB/RGBA 彩色 PNG，预览与实际上传内容一致。大文件分片写入，不在 Mono 内存中缓存整本书或整份字体。

书籍和字体在 App 中先以 16 KiB 缓冲流式计算长度和 CRC，再按 BEGIN 返回的偏移重新打开或定位输入流，不把整份文件读入内存。图片仅额外生成 PNG；三类内容都使用同一 `Content.read()` 分批读取。

WRITE/STATUS 单次超时 100ms，不在当前 Tag 上盲重发同一帧。WRITE 超时后向后续帧探测，Mono 在 4 片 RAM 窗口内缓存乱序片，并回复最早的连续缺片；只有 Mono 请求旧片时 App 才补发，补齐后才连续落盘。尾包和窗口满使用 STATUS 查询。连续 4 帧无有效响应，或同一缺片补发/查询连续 4 次无进展时重连；断线后沿用上传 ID 和实际断点。整次上传连续 6 次连接无进展才终止，真实偏移前进会重置计数。HELLO 单次超时 1 秒，独立握手窗口最长 30 秒；BEGIN/COMMIT 单次超时 2 秒，COMMIT 最长轮询 120 秒。Mono 在 SD 保留连续内容的临时文件和会话元数据，服务停止或待机重启后按实际连续长度恢复；显式中止和最终提交会清理断点。

关机推送时，Mono 唤醒会使原标签失效。首次握手起的 6.5 秒内保持同一读卡通道，收到同一设备的新标签就立即继续。无回调时才主动重启读卡，传输阶段掉线仍在 350 毫秒后尝试恢复。蓝牙连接就绪后才请求系统忽略当前标签，蓝牙断开时解除并等待新标签。系统是否震动仍取决于手机实现。

BLE 通道使用 Mono 外围 GATT Server，手机为中央设备。订阅事件后才发送 BEGIN；控制帧带响应，数据帧使用 Write Without Response。初始 MTU 247、单帧不超过 244 字节，以 8192 B 窗口发送；Mono 用 Notify 或 STATUS 返回真实连续偏移，窗口满、乱序和断线按偏移恢复。GATT 回调只入有界队列并唤醒主循环，主循环分批写盘，提交由后台完成完整 CRC 后发布；COMMIT 期间不触发空闲停止。NFC 引导遇 BUSY 最长等待 15 秒。BLE 写入逐帧等待系统写回调（最长 3 秒）。BEGIN 遇 BUSY 每 150ms 重试，最长 10 秒。COMMIT 遇 BUSY 等待异步通知，最长 120 秒。显式取消时尽量在当前连接上发送 ABORT，断线或切后台保留续传断点。蓝牙和 Wi-Fi 翻页可与 NFC 同时工作。使用 BLE 传输文件时，翻页器暂时让出无线连接，传输结束后按当前开关自动恢复。

文字最大 4 KiB，书籍最大 128 MiB，字体最大 32 MiB，PNG 最大 512 KiB。文件名最多 96 个 UTF-8 字节，只允许单文件名称和上述格式，禁止路径穿越。帧定义见 [NfcContentProtocol.java](app/src/main/java/cn/edcbook/nfc/NfcContentProtocol.java)，NFC-F 封装见 [NfcFFrame.java](app/src/main/java/cn/edcbook/nfc/NfcFFrame.java)。
