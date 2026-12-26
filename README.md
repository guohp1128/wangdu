# 网渡

**同一网络，设备间文件互传**

支持 **Windows ↔ Windows、Android ↔ Android、Windows ↔ Android**。两台设备要在同一局域网，例如同一 Wi-Fi、手机热点，或电脑接网线但仍与另一台设备同网。不需登录账号，不经云端中转。

## 下载与安装

- **Windows 10 / 11（64 位，需 .NET Framework 4.8）**：运行 [Wangdu.exe](dist/Wangdu.exe)，无需安装。EXE 未作 Windows 代码签名。
- **Android 6.0 及以上**：安装 [Wangdu.apk](dist/Wangdu.apk)。应用 ID 为 `cn.wangdu.transfer`，自 v1.2.2 起使用新的 `Wangdu` 开发签名。使用原应用 ID 的旧版可与新版并存；如果已装过同一应用 ID、旧签名的测试版，则需先卸载再安装新版。卸载前，请到旧版的「本机接收箱」另存需要保留的文件。尚未上架应用商店。

## 配对

1. 在任意一台设备上点「开启连接」。若有多个网络地址，选择与对方相通的 Wi-Fi、热点或以太网地址。Windows 如提示防火墙权限，仅在可信的专用网络放行。
2. 加入方在 Windows 点「加入对方设备」，或在 Android「传输」页找到「加入对方设备」。只需输入开启方当前显示的 **6 位配对码**，无需手填 IP 或端口。Android 也可点「扫码加入」。
3. 配对码只用一次，只向要连接的可信设备出示配对码或二维码。如果失败，按提示中的「发现」「TCP」「TLS」「配对请求」「验码」或「确认」判断连接停在哪一步。

## 双向传文件

| 方向 | 怎么操作 | 文件去哪儿 |
| --- | --- | --- |
| 加入方 → 开启方 | 加入方点「发送文件」或「选择文件发送」，可多选。 | Windows 开启方收到「文档\网渡接收」或自选目录；Android 开启方收到「接收箱」；点顶部「打开接收箱文件夹」可用系统文件界面查看原件，不用另存。 |
| 开启方 → 加入方 | 开启方点「添加文件」或「添加本机共享文件」；加入方刷新列表（Windows 在「对方共享」区顶部点「刷新列表」；Android 在「传输」页的「对方共享」右侧点「刷新列表」），再选择下载。 | Windows 加入方保存到接收目录；Android 加入方点文件即下载到「接收箱」，无需选保存位置；下载成功后，在底部点「查看接收箱」。如需保存到其他目录，可在接收箱点文件 →「另存文件」。 |

Android 通过系统文件界面只读浏览「网渡接收箱」，不迁移、不复制原件。部分系统需要在文件位置菜单选择「网渡接收箱」；也可在网渡里点文件 →「打开文件」。另存、删除仍可在网渡的接收箱中操作。接收目录和接收箱不会自动共享。Windows 和 Android 接收箱遇到同名文件会追加编号，不覆盖原文件；Android 通过系统文件选择器另存时，以系统返回的保存位置为准。Android 开启方添加共享文件会暂存在应用缓存，关闭连接时清理共享副本；不会动源文件。接收箱保留已收文件，但卸载应用会清除接收箱，请先另存。Windows 首次运行时默认使用「文档\网渡接收」；如已有旧版「一网间接收」或「同网传接收」目录，则优先沿用已有目录（若「网渡接收」已存在，则用新目录）。旧文件不会自动迁移或删除。

## 使用限制与排查

- 本版仅支持同一局域网内互传，不支持 iPhone/iPad、公网远程传输、文件夹直接发送、断点续传或后台常驻服务。请保持两端应用运行，传完再关闭连接。文件夹可先压缩成 ZIP。
- 单文件上限 20 GiB（界面标为 20 GB），实际可传大小还受磁盘、系统文件提供方及 Android 暂存空间限制。
- 连不上时，检查两端是否同网、选中的地址是否属于该网络。来宾 Wi-Fi 或路由器 AP 隔离可能阻止设备互访。换网后，请关闭连接并重新配对。
- Windows 仅在信任的专用网络上为程序放行入站连接；不需要关闭防火墙或在路由器做端口转发。
- Windows 共享的源文件若被移动、删除或大小发生变化，请移除后重新添加。传输失败时，程序尝试清理部分文件；若 Android 文档提供方不允许删除，请根据界面提示检查保存位置。

## 构建与验证

```text
windows/   C# WinForms 界面，Windows 监听端及连接端
android/   原生 Android Java 界面、扫码、系统文件选择器及双角色传输
tests/     C# 与 Java 两端四种组合的本地联网测试
build.ps1  构建 EXE 与 APK
```

二维码配对与传输沿用 `LT1` 协议。6 位码配对先通过局域网 UDP 广播发现等待配对的设备，再建立连接；两端使用 Bouncy Castle 的 J-PAKE 验证短码并绑定 TLS 证书，短码尝试次数有限。二维码配对使用二维码中的证书指纹。传输使用 TLS 1.2，接收完整后才提交文件。Android 每次开启连接生成临时 TLS 证书和仅在内存中的私钥；这与 APK 安装签名无关。

构建需要 .NET Framework 4.8、JDK 17、Android SDK Platform 35 与 Build-Tools 35.0.0。可设置 `JAVA_HOME` 和 `ANDROID_SDK_ROOT`，也可让构建脚本使用项目中已有的工具。

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\get-dependencies.ps1
powershell -NoProfile -ExecutionPolicy Bypass -File .\build.ps1
powershell -NoProfile -ExecutionPolicy Bypass -File .\tests\run.ps1
```

构建脚本也支持 `-Target windows` 或 `-Target android`。保留 `.build-tools/wangdu-dev.p12` 和 `.build-tools/wangdu-dev.pass` 以延续新版 APK 的 `Wangdu` 签名（密钥别名 `wangdu`）；旧密钥已停用。不要提交或发布签名密钥库及密码，也不要打包 `.build-tools/`。

Windows 图标位于 `windows/wangdu.ico` 和 `windows/wangdu-brand.png`；Android 图标位于 `android/res/drawable/wangdu.xml`。

联网测试在本机网卡上验证 C# 与 Java 的四种客户端／服务端组合，包括 UDP 发现、TLS 握手、错误短码拒绝、配对后停止应答发现、邀请单次使用、双向文件字节比对、中文文件名、空文件、同名防覆盖，并对两种监听端验证截断上传清理。Java 监听端使用与 APK 相同的临时 TLS 身份代码，覆盖只启用 AES-256-GCM 的客户端；另测 Windows 能否识别尚未生效的对方证书。JVM 测试不覆盖 Android 真机上的 TLS 提供程序、扫码、文件选择器、接收箱文件夹和文件打开、接收箱另存或安装流程。实机验收时，建议使用两台 Windows 和两台 Android，按上方步骤分别选一台开启、一台加入，每组都测试两个方向；Windows 与 Android 建议互换开启方各测一次。

## 许可证

「网渡」项目代码采用 [MIT 许可证](LICENSE)，版权署名为 `Copyright (c) 2026 guohp1128`。

第三方依赖继续按各自的许可证授权；随应用分发的 ZXing 组件采用 Apache License 2.0，Bouncy Castle 组件采用其 MIT 风格许可证，详见 [THIRD-PARTY-NOTICES.txt](THIRD-PARTY-NOTICES.txt)。构建产物内附有两份许可文件，`dist/` 也保留可直接阅读的副本。
