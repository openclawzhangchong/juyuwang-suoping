# 电脑遥控锁（PCRemoteLock）

手机一键控制局域网内 Windows 电脑：**锁屏 / 睡眠 / 关机 / 重启**。

- 电脑端：Windows 10 / 11（64 位），单文件 `PCRemoteLock.exe`，**无需安装任何运行库**，后台无窗口运行，开机自动启动
- 手机端：安卓 APP（支持 Android 5.0 ~ 16，targetSdk 34），打开后自动扫描局域网内所有装了服务端的电脑；内置**检查更新**、**电脑端下载引导**和**链接一键复制**
- 免配对：同一局域网内直接可用（按需求设计，未加配对码，请勿在公共网络使用）

> 📦 **在线官网**（功能介绍 + 界面图 + 直链下载）：<https://openclawzhangchong.github.io/juyuwang-suoping/>

## 交付文件

```
dist/
├── PCRemoteLock.exe          电脑端服务（放到电脑固定目录）
├── install.cmd               一键安装（自启动 + 防火墙）
├── uninstall.cmd             一键卸载
├── PCRemoteLock.apk          手机端 APP
└── 电脑遥控锁-手机端.apk      同上（中文文件名副本）
```

## 电脑端安装（每次只需 3 步）

1. 把 `PCRemoteLock.exe`、`install.cmd`、`uninstall.cmd` 三个文件放到一个**固定目录**（建议 `D:\PCRemoteLock\`，不要放桌面或下载文件夹， exe 移动位置后需重新运行 install.cmd）
2. 双击 `install.cmd` —— 会弹出一次 UAC 提权窗口，点"**是**"；看到"PCRemoteLock 配置完成"弹窗即安装成功
3. 完事。程序已在后台运行，无窗口、无托盘图标，开机自动启动

> 说明：双击 `PCRemoteLock.exe`（不带参数）也能直接后台运行，但 `install.cmd` 才会注册开机自启和防火墙放行。
> 防火墙规则缺失时程序每次开机最多弹一次 UAC 提示补配，建议还是运行一次 `install.cmd`。

**验证是否在运行**：任务管理器 → 详细信息 → 找到 `PCRemoteLock.exe`
**查看日志**：`%APPDATA%\PCRemoteLock\log.txt`（资源管理器地址栏粘贴 `%APPDATA%\PCRemoteLock` 回车）

## 手机端安装

1. 把 `电脑遥控锁-手机端.apk` 传到手机（微信/QQ/数据线均可）
2. 点击安装，系统提示"未知来源"时选择允许
3. 打开 APP，手机和电脑连**同一个 WiFi**

## 使用方法

1. 打开 APP，几秒内自动列出局域网里的电脑（绿色 ● = 在线；每 5 秒自动刷新）
2. **点击**列表中的电脑 → 顶部显示"当前选择：xxx"
3. 按按钮：
   - **锁屏**：立即锁定（等同 Win+L），不弹确认框
   - **睡眠 / 关机 / 重启**：弹确认框，点"确定"执行
4. 长按列表中的电脑可以"忘记"它；点"添加IP"可手动输入电脑 IP

## 扫不到电脑？（常见问题排查）

| 现象 | 原因与解决 |
|---|---|
| APP 列表一直为空 | 1) 电脑端没运行（任务管理器确认）；2) 首次没弹防火墙授权——在电脑上重新运行 `install.cmd` 点"是"；3) 路由器开了"AP隔离/访客网络"——点 APP 右上角"添加IP"手动输入电脑 IP |
| 能看到但点了没反应 | 电脑防火墙拦截 TCP——电脑上运行 `install.cmd`；或电脑正在锁屏/关机中 |
| 换了 WiFi 后扫不到 | 正常现象，两台设备必须在同一网段；或用"添加IP" |
| 睡眠后叫不醒 | 网卡唤醒需在电脑设备管理器 → 网卡属性 → 电源管理中开启（与本工具无关） |

## 卸载

电脑上双击 `uninstall.cmd`（弹 UAC 点"是"）——自动停止后台进程、移除开机自启、删除防火墙规则。
手机上直接卸载 APP 即可。

## 安全提醒

按你的要求**未加配对码**：同一局域网内任何安装了此 APP 的手机都能控制电脑。
因此：家里/办公室可信网络使用没问题；公司大网络、公共 WiFi 下请勿使用。
（后续如需加配对码/加密，可以在现有协议上加一层校验，改动不大。）

## 技术细节（给想自己改的人）

- 通信协议：UDP **47474** 端口广播发现（手机发 `PCREMOTELOCK-DISCOVER-V1`，电脑回 JSON：电脑名/用户/IP）；TCP **47475** 端口收命令（JSON：`{"cmd":"lock|sleep|shutdown|reboot|ping"}`）
- 自启动：注册表 `HKCU\Software\Microsoft\Windows\CurrentVersion\Run` 键 `PCRemoteLock`
- 防火墙：netsh 添加程序放行规则 `PCRemoteLock`（所有配置文件）
- 源码位置：
  - 电脑端：`server/PCRemoteLock.cs`（C#，双击 `server/build.cmd` 重新编译）
  - 手机端：`android/`（原生 Java 无依赖；完整工具链在 `downloads/`，运行 `android/build.sh` 重新出 APK）
- 电脑端日志、防火墙标记在 `%APPDATA%\PCRemoteLock\`
