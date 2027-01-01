# HondaLink

[![License](https://img.shields.io/badge/license-MIT-blue.svg)](./LICENSE)
[![Platform](https://img.shields.io/badge/platform-Android%204.2.2%2B-3ddc84.svg)](#)
[![Protocol](https://img.shields.io/badge/transport-UDP%20LAN-6cf.svg)](#协议)

**车机端 + 手机端车辆数据实时同步**：在 Android 4.2.2 老车机上后台采集车辆数据，每秒通过局域网 UDP 发给手机；
手机端实时展示仪表盘、离线保留最后数据、支持总里程累计、停车定位与后台保活。

> **免责声明**：本项目为个人学习与技术研究作品（个人开发者：Pluto），**与本田（Honda）官方及其关联公司无任何关系**，
> 未获得其授权或认可。所有数据仅供参考，不得作为行车决策依据；使用本项目产生的任何后果由使用者自行承担。
> `Honda` / `HondaLink` 仅作描述性指代，相关商标归其权利人所有。

---

## 界面预览

<p align="center">
  <img src="./docs/screenshots/main.jpg" width="300" alt="实时仪表主界面" />
  &nbsp;&nbsp;
  <img src="./docs/screenshots/pair.jpg" width="300" alt="匹配车机页" />
  &nbsp;&nbsp;
  <img src="./docs/screenshots/settings.jpg" width="300" alt="显示设置页" />
</p>

<p align="center"><sub>实时仪表 ｜ 匹配车机 ｜ 显示设置（v1.5 实车联调截图）</sub></p>

---

## 特性

### 车机端（minSdk 17 / Android 4.2.2）
- 首次启动显示 6 位配对码、设备 ID、IP；配对成功后**禁用自身 Launcher 入口并关闭界面**，之后不再显示。
- 开机自启、静默后台常驻：前台通知 + 唤醒锁 / WiFi 锁每秒巡检 + 5s 看门狗闹钟 + 独立进程 `:guard` 守护服务 + `onTaskRemoved` 立即拉回 + `START_STICKY`。
- 1Hz 采集并发送 11 个字段：车速、冷却液温度、小计里程 A（+单位）、续航里程、平均油耗 / 平均油耗 A（+单位）、电瓶电压、挡位、GPS 状态与方位角。
- 采集通道：
  - 文件通道：读取 `/data/local/tmp/shared_files/*`（由车机已安装的 Honda Hack 7.4.7 Xposed 模块写入的 4 字节大端整数）；
  - Binder 通道：原始 Binder 对接 Mitsubishi `VehicleInfoManagerApService`（事务码 98 电压、101 挡位）；
  - 定位通道：`LocationManager`（GPS 状态 / 方位角）。
- 取不到的数据不发，取到后保留最后值；配对界面按 800×480 横屏适配。

### 手机端（minSdk 21）
- 配对页：局域网自动发现车机（或手填 IP）+ 输入车机屏幕 6 位配对码；配对后生成随机令牌。
- **实时仪表**：顶部核心区显示续航里程（可自定义背景图）；下方两列 11 张仪表卡片（可勾选显示/隐藏）：
  车速 / 电瓶电压、冷却液温度 / 平均油耗、平均油耗 A / 续航里程、小计里程 A / 本次行驶距离、GPS 状态 / 方位角、总行驶里程。
- **离线保留**：4 秒无数据判离线，数值保留最后一次收到的结果并标明离线；快照每 5 秒持久化，重启后先展示旧快照。
- **本次行驶距离 / 总行驶里程**：手机端按 1Hz 车速积分累计本次里程；手动校准一次仪表总里程后自动累加（`基准 = 输入值 − 当前本次里程`）。
- **核心图自定义裁剪**：系统文档选择器选图 → 裁剪页（裁剪框宽高比自适应展示区、单指拖动、双指缩放 1×~6×、遮罩 + 三分线）→ 输出 1080px 宽 JPEG 存私有目录。
- **停车定位随数据同步**：车机在线时随新数据包刷新定位，离线立即停止刷新并保留最后位置；一键跳转高德地图。
- **后台保活**：前台服务 + 常驻通知 + 三把锁每秒巡检 + 60s 看门狗闹钟 + `onTaskRemoved` 重排 + 开机/更新自启 + 电池优化白名单入口。
- 显示设置页：显示项开关、核心展示区图片、总行驶里程校准、关于（开发者与免责声明）。

---

## 架构

```
┌──────────────────────── 车机端 (Android 4.2.2 / API 17) ────────────────────────┐
│  SyncService (前台常驻服务)                                                    │
│   ├─ 采集线程 1Hz:  SharedFilesReader ── /data/local/tmp/shared_files/*        │
│   │                  AidlVehicleClient ── Binder 事务 98/101 (电压/挡位)        │
│   │                  GpsWatcher        ── LocationManager (GPS 状态/方位角)     │
│   │                  → VehicleState(最后值保留) → JSON d{}                      │
│   ├─ UDP 47811 接收 DISC/pair/hello   发送 1Hz data(单播+每5包广播兜底)         │
│   └─ 保活: 通知 + 锁巡检 + 5s 看门狗 + GuardService(:guard) + BootReceiver      │
│  HeadActivity: 仅首次配对显示 → 配对后禁用 Launcher 组件并关闭                   │
└───────────────────────────────────────────────────────────────────────────────┘
                     │  局域网 UDP 47811：offer / pair / paired / hello / data
                     ▼
┌──────────────────────── 手机端 (Android 5.0+ / API 21+) ───────────────────────┐
│  LinkService (前台接收服务): UDP 47811 → 校验 id+tk → LinkState + 快照持久化    │
│                             里程积分(同 seq 去重, dt>6s 丢弃) + 保活            │
│  MainActivity: 实时仪表(核心区 + 11 卡片 + 停车定位) / 匹配车机 / 显示设置       │
│  PairActivity: 搜索车机 + 配对码        CropActivity + CropView: 自定义裁剪     │
└───────────────────────────────────────────────────────────────────────────────┘
```

更完整的机制说明、协议时序、版本演进、踩坑记录与“复用本工程做其他双端 App”的指南见 [PROJECT_SUMMARY.md](./PROJECT_SUMMARY.md)。

---

## 目录结构

```
.
├─ build.py / build.bat          离线构建脚本(aapt2 + javac + d8 + zipalign + apksigner)
├─ run_selftest.bat              Windows 协议回环自测
├─ assets/                       仓库自带素材(icon.ico 应用图标源图, core_default_src.png 默认核心图源图)
├─ docs/screenshots/             实机截图(main.jpg 主界面 / pair.jpg 配对页 / settings.jpg 设置页)
├─ tools/
│  ├─ make_icons.py              由 assets/icon.ico 生成双端多密度图标与通知栏剪影
│  ├─ make_core_default.py       由 assets/core_default_src.png 生成核心区默认背景图
│  ├─ new_project.py             一键克隆为新双端工程(换包名/应用名/端口/前缀/版本)
│  ├─ sim_head.py                PC 模拟车机端(无车机验证手机 App)
│  ├─ sim_phone.py               PC 模拟手机端(验证车机 App / 打印 1Hz 数据 JSON)
│  └─ selftest.py                本机协议回环自测(sim_head + sim_phone)
├─ headunit/                     车机端工程 (AndroidManifest.xml + res/ + java/)
│  └─ java/com/workbuddy/hondalink/head/   14 个类
├─ phone/                        手机端工程 (AndroidManifest.xml + res/ + java/)
│  └─ java/com/workbuddy/hondalink/phone/  10 个类
├─ .github/workflows/build.yml   GitHub Actions: 推送自动构建双端 APK 并上传产物
├─ PROJECT_SUMMARY.md            最终版介绍 / 总结 / 复用指南
├─ CHANGELOG.md                  版本更新日志
├─ LICENSE                       MIT
└─ .gitignore / .gitattributes
```

---

## 快速开始

### 1. 环境要求

- Python 3.8+
- JDK 17
- Android SDK：`platforms/android-34`、`build-tools/34.0.0`
- 无需 Gradle、无需联网；`build.py` 按顺序查找工具链：
  1. 环境变量 `ANDROID_HOME`（或 `ANDROID_SDK_ROOT`）与 `JAVA_HOME`
  2. 仓库根目录 `local.properties`（本机文件，**不提交**）：
     ```properties
     sdk.dir=/path/to/Android/Sdk
     jdk.dir=/path/to/jdk-17
     ```
     （Windows 路径示例：`sdk.dir=C:/Android/Sdk`）
  3. 常见默认安装路径

### 2. 构建

```bash
git clone https://github.com/<your-name>/HondaLink.git
cd HondaLink

python build.py            # 构建车机端 + 手机端
python build.py headunit   # 只构建车机端
python build.py phone      # 只构建手机端
```

流程：`aapt2 compile` → `aapt2 link`（生成 `R.java`）→ `javac -source 8 -target 8` →
`d8` → 写入 `classes.dex` → `zipalign` → `apksigner sign` → `apksigner verify` + `aapt2 dump badging`。

产物在 `out/`：`HondaLink-Head-1.5.apk`（vc 5）、`HondaLink-Phone-1.5.apk`（vc 6）。这两枚当前发布版 APK 已随仓库提交（`.gitignore` 仅放行它们，其余构建产物不入库）。

**签名说明**：仓库不包含任何密钥。`keystore/hhl-debug.jks` 不存在时，`build.py` 会用随机口令新建调试签名，
并把口令/alias（`ks.pass` / `ks.alias`）写入 `local.properties`（已被 `.gitignore` 忽略）；也可用环境变量
`HHL_KS_PASS` / `HHL_KS_ALIAS` 覆盖。**正式发布请使用自己的 release keystore。**

### 3. 图标与默认图

```bash
python tools/make_icons.py          # 由 assets/icon.ico 生成双端多密度图标 + 通知栏剪影
python tools/make_core_default.py   # 由 assets/core_default_src.png 生成核心区默认图(1.7:1 中心裁剪)
```

两个脚本都接受自定义源路径参数；替换 `assets/` 下的源文件即可更换默认素材。

### 4. 安装与配对

```bash
# 车机端（车机开启 ADB 调试后）
adb connect <车机IP>:5555
adb install -r out/HondaLink-Head-1.5.apk
adb shell am start -n com.workbuddy.hondalink.head/.HeadActivity
adb logcat -s HHLinkHead        # 采集 / 配对 / AIDL 日志（守护进程日志: HHLinkGuard）

# 手机端
adb install -r out/HondaLink-Phone-1.5.apk
```

1. 车机需已安装并激活 Honda Hack 7.4.7 的 Xposed 模块（否则只有 AIDL 电压/挡位 + GPS，没有文件类数据），并授予本应用 su 权限。
2. 车机与手机连接同一 Wi-Fi（或手机连车机热点；路由器 AP 隔离 / 访客网络会阻断 UDP）。
3. 首次打开车机端 → 屏幕显示 `配对码` 与 `车机 IP`。
4. 打开手机端 → 搜索并点选车机（或填 IP）→ 输入配对码 → 配对连接。
5. 配对成功后车机端关闭界面、桌面图标消失；之后重启自动后台运行。重新配对需在车机“设置 → 应用”中清除 HondaLink 车机端的数据。

---

## 车辆数据与来源

| 手机端展示 | 车机端采集方式 | JSON 字段 | 缩放 / 单位 |
|---|---|---|---|
| 车速 | 文件 `SET_SPEED` | `spd` | km/h 整数 |
| 冷却液温度 | 文件 `ENG_COOLANT_TEMP`（原始值 − 40） | `cool` | 实际 ℃（原始 61 → 21℃；原始 0 丢弃） |
| 小计里程 A / 单位 | 文件 `TRIP_A_DISTANCE` / `TRIP_A_UNIT` | `tripA` / `tripU` | 整数；0=km 其它=mi |
| 续航里程 | 文件 `DISTANCE_TO_EMPTY` | `dte` | 整数 km，单位随 `tripU` |
| 平均油耗 / 单位 | 文件 `AVG_FUEL_EFF` / `AVG_FUEL_EFF_UNIT` | `avgF` / `avgFU` | 原值/10；0=km/l 1=mpg 2=mpg(UK) 其它=L/100km |
| 平均油耗 A / 单位 | 文件 `AVG_FUEL_EFF_A` / `AVG_FUEL_EFF_A_UNIT` | `avgFA` / `avgFAU` | 同上 |
| 电瓶电压 | AIDL 事务 98（`BatteryAndVspPulse`） | `volt` | 原值/100 V |
| 挡位 | AIDL 事务 101（`GearInformation`） | `gear` | 原始挡位码（仅发送，不上屏） |
| GPS 状态 / 方位角 | `LocationManager` | `gps` / `brg` | 0/1；0..359° |
| 本次行驶距离 / 总行驶里程 | 手机端派生 | — | km |

- 文件格式为 4 字节大端 int；直读失败时用一次 `su chmod 644` 兜底（15 秒冷却；目录不存在不尝试）。
- 取不到的字段不会出现在 JSON 中，手机端显示 `——`。
- 点火状态无真实数据来源，未纳入展示。

## 协议

UDP 47811，UTF-8 JSON；配对码只显示在车机屏幕，不出现在任何广播中。

| 方向 | 报文 | 格式 |
|---|---|---|
| 手机 → 广播 | 发现 | `HHLINK1:DISC`（纯文本） |
| 车机 → 手机 | offer | `{"t":"offer","v":1,"id":"HU-xxxx","name":"…","paired":false,"port":47811}` |
| 手机 → 车机 | pair | `{"t":"pair","code":"123456","tk":"<32位hex>","id":"PH-xxxx","name":"…"}` |
| 车机 → 手机 | paired | `{"t":"paired","ok":true,"id":"…","name":"…"}` / `{"t":"paired","ok":false,"why":"code"}` |
| 手机 → 车机 | hello | `{"t":"hello","tk":"<令牌>"}`（每 5s，刷新手机 IP） |
| 车机 → 手机 | here | `{"t":"here","id":"…","name":"…"}` |
| 车机 → 手机 | data | `{"t":"data","v":1,"id":"…","tk":"…","seq":n,"ts":<epochMs>,"d":{…}}`（1Hz，每 5 包额外广播一份兜底） |

- 手机只接受 `id` 与 `tk` 均匹配已保存配对的 `data`；手机用来源 IP 更新车机 IP，车机用合法 `hello` 更新手机 IP，双向抗 DHCP 换址。
- 数据示例 `d`：`{"spd":42,"cool":21,"tripA":128,"tripU":0,"dte":155,"avgF":123,"avgFU":0,"avgFA":131,"avgFAU":0,"volt":1260,"gear":2,"gps":1,"brg":135}`。

## 验证与调试

```bash
# A. 无车机时验证手机端：PC 充当车机
python tools/sim_head.py --code 123456 --name SIM-HEAD
#    手机端列表出现 SIM-HEAD(HU-SIM001)，输入 123456 配对；停止后约 4 秒手机显示离线并保留最后数据

# B. 验证车机端：PC 充当手机，打印每包 JSON
python tools/sim_phone.py --code <车机配对码> --seconds 20
python tools/sim_phone.py --code <配对码> --ip <车机IP> --seconds 20

# C. 本机协议回环自测（发现 → 配对 → hello → data）
python tools/selftest.py        # 或双击 run_selftest.bat
```

> `selftest.py` 依赖本机 UDP 端口复用行为，仅建议在本机运行；GitHub Actions 仅执行构建与签名校验。

## 已知限制

1. 文件类数据（车速、冷却液温度、里程、油耗、续航）依赖车机已安装并激活 Honda Hack 7.4.7 的 Xposed 模块；`shared_files` 无新写入时持续发送最后值。
2. AIDL 绑定使用隐式 Intent；Android 5+ 作为车机端需补 `setPackage("com.mitsubishielectric.ada.appservice")`。服务若仅对系统应用开放，电压/挡位不可用，文件与 GPS 不受影响。
3. 挡位接口返回原始码，未做语义映射，界面不展示；点火状态未接入。
4. 车速积分为手机端按收包时刻计算，1Hz 下误差很小；超过 6 秒的丢包区间不计入。总里程与本次里程统一按 km 累计。
5. 停车定位仅在车机在线且手机端主界面处于前台时刷新（渲染循环驱动），离线立即停止并保留最后位置。
6. 后台保活已包含前台服务、锁巡检、看门狗、开机自启与电池优化入口；部分国产 ROM 仍需手动将应用加入自启动/后台白名单。
7. 协议为明文 JSON（无加密/防重放），仅适用于可信局域网。
8. 手机端核心区裁剪页按竖屏设计；车机端配对界面按 800×480 横屏适配。

## 隐私说明

应用不收集、不上传任何数据；车辆数据仅在车机与手机之间通过局域网 UDP 传输。手机端定位仅用于展示停车地点，地理编码调用系统服务。

## 参与贡献

欢迎提交 Issue / PR。本项目刻意保持“零 Gradle、纯脚本构建”，改动请遵循：

- 新增 Activity / Service 必须同时登记到对应 `AndroidManifest.xml`；
- 车机端需兼容 Android 4.2.2（API 17）：高版本 API 放到独立类并用反射访问，避免 Dalvik 类校验失败；
- 改动后请运行 `python build.py` 并确认 `apksigner verify` 通过；可再运行 `python tools/selftest.py`；
- 保持双端主版本号一致。

## 许可

[MIT](./LICENSE) © 2027 Pluto
