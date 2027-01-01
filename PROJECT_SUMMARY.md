# HondaLink 最终版（双端 1.5）项目介绍、总结与复用指南

> 本文是 HondaLink 项目的“总说明书 + 可复用模板手册”。前半部分讲清它是什么、怎么工作；
> 第 7 章讲清怎样把它改造成下一款双端 App（一键克隆脚本 + 手动改造清单）。

---

## 1. 一句话定位

一套 **无 Gradle、离线可构建** 的 Android 双端实时数据同步应用：

- **车机端**（Android 4.2.2 / API 17）：读取车机车辆数据（文件通道 + Binder 服务 + GPS），每秒通过局域网 UDP 发给手机；
- **手机端**（API 21+）：配对接收、实时仪表盘、离线保留最后数据、自定义裁剪背景图、里程累计、定位随数据同步、后台保活。

| 项 | 值 |
|---|---|
| 车机端 APK | `out/HondaLink-Head-1.5.apk`（v1.5，versionCode 5，包名 `com.workbuddy.hondalink.head`，minSdk/targetSdk 17/17，~95 KB） |
| 手机端 APK | `out/HondaLink-Phone-1.5.apk`（v1.5，versionCode 6，包名 `com.workbuddy.hondalink.phone`，minSdk/targetSdk 21/28，~305 KB） |
| 传输层 | UDP 47811（局域网广播发现 + 单播数据），UTF-8 JSON 明文 |
| 规模 | Java 源码 21 个文件约 4700 行 + 构建/工具脚本 7 个约 1000 行 |
| 签名 | 本地自动生成的调试 keystore（`keystore/` 与 `local.properties` 均不入库；正式发布请换 release keystore） |

双端版本号规则：**主功能版本保持一致**（当前 1.5）；versionCode 各自独立递增，保证覆盖升级。

> **1.5 实测修正（2026-01-01 实车核对）**：
> - **续航里程**：`DISTANCE_TO_EMPTY` 原值就是整数 km（原值 155 → 实际 155 km），1.4 及以前误按 `/10` 显示成 15.5；1.5 起车机端原样发送、手机端直接显示整数（核心大卡与续航卡片两处）。
> - **冷却液温度**：`ENG_COOLANT_TEMP` 原始值带 **+40 偏移**（OBD 口径），实际 ℃ = 原始值 − 40（原始 61 → 实际 21℃）；1.5 起在车机端 `collectOnce()` 统一 −40 校正后再发送，原始值 0 视为无效丢弃。

---

## 2. 架构总览

```
┌──────────────────────── 车机端 (Android 4.2.2 / API 17) ────────────────────────┐
│  SyncService (前台常驻服务)                                                    │
│   ├─ 采集线程 1Hz:  SharedFilesReader ── /data/local/tmp/shared_files/*(9 个int)│
│   │                  AidlVehicleClient ── Binder 事务 98/101 (电压/挡位)        │
│   │                  GpsWatcher        ── LocationManager (GPS 状态/方位角)     │
│   │                  → VehicleState(最后值保留) → JSON d{}                      │
│   ├─ UDP 接收: 47811  → DISC/pair/hello 处理                                    │
│   ├─ UDP 发送: 每 1s 单播已配对手机 + 每 5 包额外广播兜底; 未配对每 2s 广播 offer│
│   ├─ 保活: startForeground 通知 + 3 把锁(每秒巡检) + 5s 看门狗闹钟 + START_STICKY│
│   └─ GuardService (:guard 独立进程) bind 主服务, 断开即拉起, 3s 心跳/8s 超时重绑  │
│  HeadActivity (仅首次配对显示) → 配对成功后禁用自身 Launcher 组件并关闭          │
│  BootReceiver / WatchdogReceiver → 开机与周期拉起                               │
└───────────────────────────────────────────────────────────────────────────────┘
                     │  局域网 UDP 47811：offer / pair / paired / hello / data
                     ▼
┌──────────────────────── 手机端 (Android 5.0+ / API 21+) ───────────────────────┐
│  LinkService (前台接收服务)                                                    │
│   ├─ UDP 47811 接收: 校验 id+tk → LinkState(内存) + 5s 持久化快照              │
│   ├─ 里程积分: 1Hz 车速 → 本次行驶距离(km), 同 seq 去重, dt>6s 丢弃             │
│   └─ 保活: 通知 + 3 把锁 + 60s 看门狗(KeepAliveReceiver) + onTaskRemoved 重排   │
│  MainActivity (300ms 刷新, 三页签)                                             │
│   ├─ 实时仪表: 核心区(续航大卡, 可换背景图) + 11 张卡片(可勾选显示) + 停车定位  │
│   ├─ 匹配车机: 状态/解绑/后台保活设置入口                                      │
│   └─ 显示设置: 11 项开关 + 核心图裁剪 + 总里程手动校准 + 关于(免责声明)        │
│  PairActivity (搜索车机/手填 IP/输入配对码)   CropActivity+CropView (自定义裁剪)│
│  Store / LinkState (SharedPreferences 持久化)                                 │
└───────────────────────────────────────────────────────────────────────────────┘
```

### 配对与数据时序

```
手机                             车机
 │  UDP 广播 "HHLINK1:DISC"        │
 │ ──────────────────────────────▶ │  每 2s 也主动广播 offer(未配对时)
 │ ◀─────────────── offer{id,name} │  (不含配对码)
 │  pair{code, tk, id, name}       │  6 位配对码在车机屏幕显示
 │ ──────────────────────────────▶ │  校验码 → 保存 tk + 手机 IP
 │ ◀───────────── paired{ok:true}  │  车机广播 PAIRED → 禁用 Launcher → 关界面
 │  hello{tk} 每 5s                │
 │ ──────────────────────────────▶ │  刷新手机 IP
 │ ◀────────────── here{id,name}   │
 │ ◀────────── data{id,tk,seq,ts,d}│  1Hz; 每 5 包额外广播一份兜底
 │  (手机只收 id+tk 都匹配的包)     │
```

---

## 3. 功能清单

### 车机端
1. 首次启动显示配对界面：6 位配对码、设备 ID、车机 IP、服务状态（800×480 横屏适配）。
2. 配对成功后**只在第一次显示界面**：禁用 `HeadActivity` 的 Launcher 组件（桌面图标消失），1.8s 后关闭界面。
3. 之后静默后台运行：开机自启（`BOOT_COMPLETED`/`QUICKBOOT_POWERON`）、看门狗拉起、独立进程守护；再次被拉起时检测已配对直接 `finish()`。
4. 1Hz 采集 11 个字段（车速/冷却液温度/小计里程 A/距离单位/续航里程/平均油耗+单位/平均油耗 A+单位/电压/挡位/GPS 状态/方位角），带值域过滤与“最后值保留”。
5. 通知栏常驻：`已配对 · 手机 x.x.x.x · AIDL 已连接/不可用`。
6. 重新配对：车机“设置→应用→清除数据”。

### 手机端
1. 配对页：自动搜索车机列表（也可手填 IP）+ 输入配对码；`配对连接` 后进入主界面。
2. **实时仪表**页签：核心区大卡片显示续航里程（可换背景图）；下方两列 11 张卡片网格（按顺序：车速/电瓶电压、冷却液温度/平均油耗、平均油耗 A/续航里程、小计里程 A/本次行驶距离、GPS 状态/方位角、总行驶里程）；底部停车定位卡片。
3. **离线保留**：4s 无包判离线，显示“离线 · 最后数据”，数值保留最后一次收到的内容；最后快照每 5s 持久化，进程重启先展示旧快照；取不到值的项显示 `——`。
4. **本次行驶距离**：`LinkService` 按 1Hz 车速积分（`v(km/h)×dt(h)/3600`），同 `seq` 去重、`dt>6s` 丢包区间不计，持久化累计。
5. **总行驶里程**：手动校准初始值（主界面卡片点击或设置页按钮），之后按本次行驶距离自动累加：`基准 = 输入值 − 当前本次距离`，显示 `基准 + 本次距离`。
6. **显示设置**：11 项卡片显隐开关（隐藏项不占位，自动重排）；核心展示区图片“选择并裁剪 / 恢复默认”；“总行驶里程”校准区块（位于核心图片与关于之间）；最下方“关于”——个人开发者-Pluto + 免责声明。
7. **核心图自定义裁剪**：系统文档选择器选图（采样解码防 OOM，EXIF 方向校正）→ 裁剪页（裁剪框宽高比 = 主界面核心区实际宽高比；单指拖动、双指缩放 1×~6×、遮罩+三分线；重置/恢复默认/完成）→ 输出 1080px 宽 JPEG 存私有目录 `files/core_custom.jpg`，不依赖相册 URI 权限。
8. **停车定位随数据同步**：车机在线时随新数据包刷新定位（同一 `seq` 不重复，最快 2.5s 一次，12s 兜底），GPS 优先；车机离线立即停止监听并丢弃迟到回调，仅保留最后位置；“在高德地图中打开”优先 `androidamap://viewMap`，回退 `geo:`。
9. **后台保活**：前台服务+常驻通知、3 把锁每秒巡检、60s 看门狗闹钟、`onTaskRemoved` 1.5s 重排、开机/更新自启、电池优化白名单入口。
10. 解除配对：取消看门狗并清配对信息。

---

## 4. 数据与协议

### 4.1 车辆数据表（与 Honda Hack 7.4.7 字节码分析一一对应）

| 手机端卡片 | 车机端采集方式 | JSON 字段 | 缩放/单位 |
|---|---|---|---|
| 车速 | 文件 `SET_SPEED` | `spd` | 原值 km/h |
| 冷却液温度 | 文件 `ENG_COOLANT_TEMP`（原始值 − 40） | `cool` | **实际 ℃**（原始 61 → 21℃；原始 0 丢弃） |
| 小计里程 A | 文件 `TRIP_A_DISTANCE`（+`TRIP_A_UNIT`） | `tripA`/`tripU` | 原值整数；单位 0=km 其它=mi |
| 续航里程 | 文件 `DISTANCE_TO_EMPTY` | `dte` | **原值整数**（km，单位随 `tripU`；原值 155 → 155，不再 /10） |
| 平均油耗 | 文件 `AVG_FUEL_EFF`（+`_UNIT`） | `avgF`/`avgFU` | 原值/10；0=km/l 1=mpg 2=mpg(UK) 其它=L/100km |
| 平均油耗 A | 文件 `AVG_FUEL_EFF_A`（+`_UNIT`） | `avgFA`/`avgFAU` | 同上 |
| 电瓶电压 | AIDL 事务 98（`BatteryAndVspPulse`） | `volt` | 原值/100 V |
| 挡位 | AIDL 事务 101（`GearInformation`） | `gear` | 原始挡位码（仅发送，不上屏） |
| GPS 状态 / 方位角 | `LocationManager.getLastLocation` | `gps`/`brg` | 0/1；0..359° |
| 本次行驶距离 / 总行驶里程 | 手机端派生（车速积分 + 手动基准） | — | km |

文件通道为 4 字节大端 int；直读失败时 `su chmod 644` 兜底（15s 冷却，目录不存在不尝试）。
**点火状态**无真实数据来源，已在 1.4 从卡片与显示开关中剔除。

**1.5 数值口径修正说明**：`cool` 在车机端已做 −40 偏移还原（字段语义 = 实际摄氏度，手机端原样显示）；`dte` 为原始整数，手机端不再除以 10（车机端 `VehicleState.dteTenth` 更名为 `dteKm`）。其余字段口径不变：`avgF/avgFA` 原值/10、`volt` 原值/100。

### 4.2 协议报文（UDP 47811，UTF-8）

| 方向 | 报文 | 格式 |
|---|---|---|
| 手机→广播 | 发现 | `HHLINK1:DISC` |
| 车机→手机 | offer | `{"t":"offer","v":1,"id":"HU-xxxx","name":"…","paired":false,"port":47811}` |
| 手机→车机 | pair | `{"t":"pair","code":"123456","tk":"<32hex>","id":"PH-xxxx","name":"…"}` |
| 车机→手机 | paired | `{"t":"paired","ok":true,…}` / `{"t":"paired","ok":false,"why":"code"}` |
| 手机→车机 | hello | `{"t":"hello","tk":"<令牌>"}`（每 5s，刷新 IP） |
| 车机→手机 | here | `{"t":"here","id":"…","name":"…"}` |
| 车机→手机 | data | `{"t":"data","v":1,"id":"…","tk":"…","seq":n,"ts":ms,"d":{…}}` |

安全模型：配对码仅车机屏幕可见、不出现在任何广播里；配对后手机生成随机令牌，车机只向已配对 IP 单播，手机只收 `id+tk` 匹配的包；双向用合法包来源 IP 刷新对端地址，抗 DHCP 换址。

---

## 5. 构建、安装与验证

```bash
cd HondaLink

python build.py                 # 构建双端（aapt2 → javac → d8 → zipalign → apksigner → 自校验）
python build.py headunit        # 仅车机端
python build.py phone           # 仅手机端
python tools/make_icons.py      # 由 assets/icon.ico 生成双端图标
python tools/make_core_default.py  # 由 assets/core_default_src.png 生成核心区默认图
python tools/selftest.py        # 本机协议回环自测（sim_head + sim_phone）
```

- 工具链：JDK 17、Android SDK Build-Tools 34.0.0、Platform android-34；通过环境变量 `ANDROID_HOME`/`JAVA_HOME` 或`
  local.properties`（`sdk.dir=` / `jdk.dir=`，不入库）指定；无需 Gradle、无需联网。
- 安装：

```bash
adb connect <车机IP>:5555
adb install -r out/HondaLink-Head-1.5.apk
adb shell am start -n com.workbuddy.hondalink.head/.HeadActivity
adb logcat -s HHLinkHead            # 采集/配对/AIDL 日志；HHLinkGuard 为守护进程日志

adb install -r out/HondaLink-Phone-1.5.apk
```

- 调试模拟器：`python tools/sim_head.py --code 123456 --name SIM-HEAD`（PC 扮演车机验证手机端）；
  `python tools/sim_phone.py --code <配对码> --seconds 20`（PC 扮演手机验证车机端并打印每包 JSON）。

---

## 6. 版本演进与踩坑记录（复用时的避坑清单）

| 版本 | 内容 |
|---|---|
| 1.0 | 双端首版：配对、1Hz 同步、11 项展示、离线保留 |
| 1.1（手机） | 主界面改版：续航核心区、显示开关、总里程手动校准、关于 |
| 1.1 / 1.2（车机/手机） | 换图标 `h_128x128.ico`；核心图自定义裁剪；定位随数据同步；免责声明；手机端保活 |
| 1.3 | 修复选图后无法裁剪；默认图换 `8787.png`；车机端退后台掉线修复（5s 看门狗 + `:guard` 独立进程 + `onTaskRemoved` + `moveTaskToBack` + socket 重建）；双端版本号统一 |
| 1.4 | 剔除“点火状态”（无数据来源）；设置页新增总行驶里程校准区块 |
| 1.5 | **实测数值修正**：续航里程不再 /10（原值 155 显示 155，修复显示 15.5）；冷却液温度按“原始值 − 40”换算（原始 61 显示 21℃，修复显示 61℃）；双端同步 1.5（vc 5/6） |

关键踩坑与根因：

1. **`CropActivity` 未在 Manifest 注册** → `startActivityForResult` 抛 `ActivityNotFoundException` 被 catch 吞掉，表现为“选图后没反应”。凡新增 Activity 必须同时进清单。
2. **API 17 类校验**：Dalvik 会在类加载时校验引用类型，`SyncService` 直接引用 `NotificationChannel`/`startForegroundService` 会在 4.2.2 崩。做法：高版本 API 单独放进 `NotifyHelper26`，主类用 `Class.forName` 反射触达。
3. **车机退后台掉线**：单一 `AlarmManager.setRepeating` 60s 太慢且会被清。做法：5s 看门狗 + 独立 `:guard` 进程互相拉起 + `onTaskRemoved` 立即重启 + 返回键 `moveTaskToBack(true)` 保留进程优先级 + 锁每秒巡检 + UDP socket 失效重建。
4. **沙箱回环测不到单播**：模拟器加 `--bcast-always` 每包广播；真机仍是单播为主、每 5 包广播兜底。
5. **dexdump 拆类大小写冲突**（`Hb` 与 `hb` 互相覆盖）：拆分脚本对大小写敏感命名。
6. **图标一致性**：从 ICO 提取内嵌 128×128 PNG 生成多密度资源 + 通知栏白色剪影，并在 APK 内逐字节核对。
7. **照抄 Honda Hack 显示换算导致两处实测偏差（1.5 修复）**：Honda Hack 的 `DISTANCE_TO_EMPTY` 实际是整数 km，并非 0.1 单位（1.4 及以前 /10 → 显示 15.5 而非 155）；`ENG_COOLANT_TEMP` 原始值带 +40 OBD 偏移（未减 40 → 显示 61℃ 而非 21℃）。教训：逆向得到的缩放/偏移必须用实车数据核对一次，修正放在车机端采集层（数据源口径），不要在 UI 层打补丁。

构建后固定校验（每次发版都跑）：
`apksigner verify`（v1/v2/v3）→ `aapt2 dump badging` 核对 versionCode/versionName/minSdk → `aapt2 dump xmltree` 核对 Manifest/布局节点 → 解包 dex 与 `resources.arsc` 检索关键类名/字符串。

---

## 7. 复用指南：把这套工程套到下一款软件

### 7.1 一键克隆（推荐）

```bash
cd HondaLink
python tools/new_project.py ../my_new_app \
    --package com.example.mynewapp \
    --app "MyNewApp" \
    --port 47900 \
    --prefix MYNEW1 \
    --version 1.0
```

脚本会：复制源码与 `assets/`（排除 `build/`、`out/`、旧 README/总结、旧 keystore；仅继承源 `local.properties` 的 `sdk.dir`/`jdk.dir`）→ 重排 Java 包目录 →
批量替换包名、应用名、协议前缀、端口、日志 tag、资源前缀、签名别名 → 重置版本号 →
首次构建时自动生成新 keystore（随机口令写入新工程自己的 `local.properties`）→ 立即构建并校验，最后打印待手工替换的清单。

克隆完成后仍需人工改的 4 处（脚本只保证能编译运行）：
1. **图标**：`python tools/make_icons.py <新图标.ico>`；
2. **默认核心图**：`python tools/make_core_default.py`（改脚本里的源图路径与目标宽高比）；
3. **数据源**：第 7.3 节；
4. **关于/免责声明**：`phone/res/values/strings.xml` 的 `about_*`。

> 说明：克隆出的新工程不带任何现有密钥；首次构建会重新生成 `keystore/<slug>-debug.jks`，随机口令自动写入其 `local.properties`（不入库）。
> 已实测：`com.example.fleet` + `FleetLink` + 端口 47910 克隆后一次构建通过，`selftest.py` 回环通过（offer→pair→hello→data 6 包，seq 连续）。

### 7.2 手动改造对照表

| 要改什么 | 位置 |
|---|---|
| 包名 | `headunit/AndroidManifest.xml`、`phone/AndroidManifest.xml` 的 `package=`；`headunit/java/...`、`phone/java/...` 目录路径与全部 `package/import` |
| 应用名 | 两端 `res/values/strings.xml` 的 `app_name`、`about_version`、`phone/.../MainActivity` 里 `showAbout` 文案 |
| 版本号 | `build.py` 的 `APPS`（name/vc/vn）+ 两端 Manifest 的 `versionCode/versionName` |
| 协议端口/魔数 | 两端 `Protocol.java` 的 `PORT`/`DISC` |
| 采集字段 | 车机端：`VehicleState.java`（字段+JSON）、`SyncService.collectOnce()`（赋值）、`Protocol.java` 注释；手机端：`MainActivity.CARD_DEFS` + `renderCard()` 分支 |
| 卡片显示/隐藏 | `phone/.../MainActivity.CARD_DEFS` 数组（设置页开关按它自动生成，删一项即全局少一项） |
| 显示项默认单位/格式 | `MainActivity.renderCard()` 中对应 `key` 分支 |
| 主题配色 | `phone/res/values/colors.xml` + `drawable/bg_*.xml`；车机端 `headunit/res/values/strings.xml` 里的 `head_*` 颜色 |
| 后台保活参数 | 车机 `SyncService`（`WATCHDOG_MS`、Guard 心跳）、手机 `KeepAlive.PERIOD_MS`、`LinkService` |
| 裁剪框 | 运行时自动取 `core_wrap` 宽高比，一般无需改；输出尺寸在 `CropActivity` |
| 城市/高德跳转 | `MainActivity.openAmap()`（可换其它地图 scheme） |

### 7.3 换数据源（车机端采集层）

车机端“协议/保活/配对”是通用的，只有 3 个采集类与业务绑定，替换即可：

- `SharedFilesReader.java`：读文件型数据源（当前 9 个 4 字节 int 文件）→ 换成你的寄存器/串口/本地数据库/其它应用的 ContentProvider。
- `AidlVehicleClient.java`：原始 Binder 对接系统服务（事务码 98/101）→ 换成你的 AIDL/Service/SDK。
- `GpsWatcher.java`：系统定位 → 可保留或替换。

改法固定三步：
1. 在 `VehicleState` 增加字段（`Integer/Double`，方便表达“没取到就不发”）；
2. 在 `SyncService.collectOnce()` 里做值域过滤后赋给 `state`（保留“最后值”，取不到时不覆盖）；
3. 在 `SyncService.tick()` 组包 `JSONObject d` 里加 `put("字段", 值)`，并在手机端 `renderCard()` 加对应 `key` 分支。
   （`d` 里字段缺省时手机端显示 `——`，所以“无来源字段”直接不发即可。）

**字段缩放约定**：两端只保留一种口径，且**数据源校正放在车机端、单位换算放在手机端**。当前口径：车机端 `cool` 已完成 −40 偏移还原（发实际℃）、`dte` 发原值整数；手机端只做 `avgF/avgFA ÷10`、`volt ÷100`、`dte`/`cool` 原样显示。新增字段务必用实车值核对后再写进协议。

### 7.4 新增一张手机端卡片（三步）

1. `MainActivity.CARD_DEFS` 追加 `new CardDef("key", "中文名", "单位")`；
2. `renderCard()` 加 `else if ("key".equals(key)) { … }`；
3. 车机端 `SyncService.tick()` 的 `d` 里加对应字段。
设置页开关、两列重排、离线保留全部自动生效。

### 7.5 可直接搬用的“万能积木”

以下模块与业务解耦，换任何“一端采集、一端展示”的场景都能原样拷走：

- `Protocol.java` + 配对/令牌模型 + `PairActivity`（UDP 发现/配对/防 DHCP 换址）
- 手机端离线保留（`LinkState` + `Store` 快照 + 4s `STALE_MS`）
- 车机端全部保活组件（`GuardService`、`WatchdogReceiver`、`BootReceiver`、前台通知、锁巡检）——尤其适合老 Android 车机
- 手机端保活（`KeepAlive`、`KeepAliveReceiver`、`LinkService` 的锁与 `onTaskRemoved`）
- `CropActivity`/`CropView` 自定义裁剪（自带比例适配）
- `build.py` 离线构建链（换 `APPS` 配置即可构建任意数量的 Android 应用）
- `make_icons.py`（ICO→多密度 PNG + 通知剪影）
- `sim_head.py` / `sim_phone.py` / `selftest.py` 协议回环测试思路

### 7.6 迭代节奏（每个需求照抄即可）

1. 改源码/资源 → 调版本号（双端同步升主版本，各自 vc+1，APK 文件名同步）→ `python build.py`；
2. 固定四查：签名校验、badging 版本、Manifest/布局 xmltree、dex/arsc 关键词；
3. 改 `README.md`（版本表、功能段、注意事项）与本总结；
4. 追加 `.workbuddy/memory/<日期>.md` 工作日志（改动、校验证据、遗留项）。

---

## 8. 已知限制

1. 文件型数据依赖车机已装并激活 Honda Hack 的 Xposed 模块（否则只有电压/挡位/GPS）。
2. 挡位只发原始码、不上屏；点火状态已剔除。
3. `AidlVehicleClient` 隐式 Intent 绑定服务，Android 5+ 作为车机端需加 `setPackage("com.mitsubishielectric.ada.appservice")`。
4. 总里程/本次里程按 km 累计，车速积分以手机收包时刻为准，长丢包不计。
5. 定位仅车机在线且主界面在前台时刷新（渲染循环驱动）。
6. 部分国产 ROM 的省电/自启动策略仍可能杀后台，需手动加白名单。
7. 仓库不包含密钥：首次构建自动生成调试签名（口令存于不入库的 `local.properties`）；正式发布请换自己的 release keystore。
8. 协议为明文 JSON（无加密/防重放），仅适用于可信局域网。

---

## 9. 交付清单

```
honda_link/
├─ README.md                     开源首页：特性 / 架构 / 快速开始 / 协议 / 已知限制
├─ PROJECT_SUMMARY.md            本文件：介绍/总结/复用指南
├─ CHANGELOG.md                  版本更新日志（1.0 → 1.5）
├─ LICENSE                       MIT
├─ .gitignore / .gitattributes   构建产物与密钥不入库（仅放行 out/ 下当前发布版两枚 APK）；文本 LF、.bat CRLF
├─ .github/workflows/build.yml   GitHub Actions：自动构建并上传双端 APK
├─ build.py / build.bat          离线构建（工具链自动定位；keystore 自动生成）
├─ run_selftest.bat              回环自测
├─ assets/                       图标源图 icon.ico、默认核心图源 core_default_src.png
├─ tools/                        make_icons / make_core_default / new_project / sim_head / sim_phone / selftest
├─ headunit/                     车机端（14 个 Java 类 + 资源 + 清单）
└─ phone/                        手机端（10 个 Java 类 + 资源 + 清单）
```

本地生成、不入库的文件：`build/`、`out/`（当前发布版两枚 APK 除外）、`keystore/`、`local.properties`。
