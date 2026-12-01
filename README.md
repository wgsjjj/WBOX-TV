# WBOX TV

WBOX 的**电视端专用**工程。只出电视包，手机端界面已整体移除。

| 项 | 值 |
|---|---|
| 包名 | `com.wbox.tv`（与手机版 `com.libretv.tv` 独立，可共存） |
| 应用名 | WBOX |
| 当前版本 | `1.0.7` / versionCode `8` |
| 签名 SHA-256 | `cc66c9268c8e2adb22d37cd9f2a07f8e47fa134b0551ee08b8c4b91d9cfa67e2` |
| 播放内核 | 官方 media3（**无 mpv**） |
| 来源 | 由 WBOX（LibreTV-Native）裁剪而来，非 FongMi fork |

> 签名与手机版是同一份 debug keystore，所以**能覆盖升级**同包名旧版。

---

## 一、当前状态（2026-12-01）

| 位置 | 用哪套源 |
|---|---|
| 首页推荐分类 | 采集源（豆瓣），**未改动** |
| 搜索 | 只走 TVBox/jar 站，并行（Semaphore 6） |
| 详情 | 只走 TVBox/jar 站 |
| 详情「换源」 | 串行找，最多 5 条 |
| 设置里的「点播源」入口 | 已移除 |

内置订阅地址（用户指定，各只留一条）：

| 类型 | 地址 |
|---|---|
| 点播 | `https://ghfast.top/https://raw.githubusercontent.com/wgsjjj/tvbox-spiders/main/WBOX.json` |
| 体育 | `https://ghfast.top/https://raw.githubusercontent.com/wgsjjj/tvbox-spiders/main/k88-1.json` |
| VIP | 复用上面两条 |

内置 jar（`app/src/main/assets/spider/`，md5 与配置声明逐一核对）：

| 文件 | 大小 | md5 | 用途 |
|---|---|---|---|
| `allspider.jar` | 2,604,633 | `299782822a331e4f69310337039aea9b` | 点播顶层引擎 |
| `gs14.jar` | 20,333 | `47d3c9a4a7a11946986c113a3fedce4b` | 88看球 |
| `kfzb8.jar` | 17,115 | `08e3ff131a114a5bd3c9a68736ca9752` | 咖啡直播 |

---

## 二、已知问题（接手先看这里）

### 1. 正式版开 VIP 后搜索/详情崩溃 —— **未定位**

**现象**：开启 VIP 订阅后，进详情页（显示「加载站点」时）直接崩溃，搜索同样崩；调试版不崩。

**已排除**：

- 不是 R8/混淆：`minifyEnabled false`，release 根本没开混淆
- 不是缺 native 库 / JS 引擎：`gs14.jar`、`kfzb8.jar` 只依赖 `org.json` 与 catvod 基础类，
  无 QuickJS/Rhino 引用、无 so 依赖（已用 `dexdump` 查过）
- 不是崩溃日志代码没生效：`Application` 已在清单注册，`setDefaultUncaughtExceptionHandler` 已安装

**关键线索**：崩溃后 `filesDir/crash/` **完全没有文件** → 异常没走到 Java 层，
最可能是 **native 崩溃（SIGSEGV）或 OOM**，进程被系统直接干掉。

**1.0.7 已做的缓解（待验证）**：

1. `SpiderBridge.site()` 全程 try/catch + 日志（原来没接，站点 init 抛异常直接闪退）
2. `isSports` 加名字兜底（防止体育订阅被当普通点播订阅，让 k88/咖啡直播进搜索池）
3. `android:largeHeap="true"`
4. 运行快照：启动后 6 秒、`onTrimMemory(CRITICAL)` 各写一份 `filesDir/crash/snapshot-*.txt`

**验证方法**：

```bash
# 崩后重启，看是否弹崩溃恢复页；再执行：
adb shell run-as com.wbox.tv ls -l files/crash/
adb shell run-as com.wbox.tv cat files/crash/snapshot-xxxx.txt
```

判读：快照「已用堆 / 上限」接近 1:1 → OOM；堆宽松仍崩 → native，看 `adb logcat | grep "Fatal signal"`。

### 2. 详情页加载慢

未定位，需要日志里 `[详情]` 的时间线。

### 3. TV banner 缺失

`aapt2 dump badging` 显示 `banner=''`，部分电视启动器上图标偏空。

---

## 三、为什么不用 FongMi（蜂蜜）源码

尝试过 fork `FongMi/TV`，**失败**，原因是构建输入不可得：

- `app/libs/lib-mpvplayer-release.aar`、`lib-decoder-ffmpeg-release.aar` 是私有构建产物
- 工程里**没有任何 media3 的 maven 依赖**（`grep -rn media3 *.gradle *.toml` 为空），
  整套魔改 media3（`mpvplayer` / `libass` / `danmaku` / `decoder.ffmpeg`）全在这两个 AAR 里
- 四处查找均无果：Release 只有运行时模块 APK（仅 so 无 Java 类）、
  5.9.0 参考 APK 的 dex 查不到 mpvplayer 类、runtime-mpv 模块无 dex、
  `FongMi/media` 两个分支都没有 `mpvplayer` 模块
- 其他公开 fork（`webhtv/webhtv`、`motao123/webtv`）也拿不到，它们改成
  「官方 media3 + 自己 vendor mpvplayer 源码（42 个文件）」，等于另起炉灶

结论：复刻蜂蜜底层需先重建整个媒体层，以天计。当前选择官方 media3，无 mpv。

---

## 四、构建

环境：JDK 17、Android SDK Platform 34 + build-tools 34.0.0、Gradle 9.7.1（wrapper）。

```bash
export JAVA_HOME="<jdk17 路径>"
./gradlew assembleRelease   # app/build/outputs/apk/release/app-release.apk（已用 debug keystore 签名）
./gradlew assembleDebug     # 调试包，抓日志用
```

`local.properties` 写 `sdk.dir=<SDK 路径>`（已被 .gitignore 忽略）。

---

## 五、改动清单

### 结构性（相对原手机版工程）

1. **删除手机端**：`phone/` 包 19 个文件全删，只留电视界面
2. **抽出共享工具**：`shared/Shared.kt`（`appVersion`、`OthersCache`、`PhonePrefs`），纯逻辑无 UI
3. **`MainActivity` 恒为电视形态**：不再判设备
4. **设置移除「界面形态」**：自动判定 / 强制电视 / 强制手机 整块删除
5. **设置移除「点播源」入口**；点影片无源时跳 `tvbox` 而非 `vod`

### 功能与修复

| 改动 | 说明 |
|---|---|
| 订阅地址统一 | 点播/体育/VIP 各只留一条 ghfast 地址 |
| 三个 jar 内置 | 启动时后台铺到 `filesDir/spider/jars/c_<md5>.jar`，同版本只铺一次 |
| 删除 `spider_666.jar` | 2MB 老兜底 jar；`bundledJar()` 资产不存在时安静返回 null |
| 搜索崩溃修复 | Lazy 列表 key 重复（`站点|vodId`）触发 `Key was already used`；改为站点去重 + key 带序号 |
| 搜索结果一页一站 | 去掉「全部」，默认第一个有结果的站；站内 6 列纵向网格；外层 LazyColumn 改 Column |
| 站名显示中文 | 用 `site.displayName`（含 emoji），不再用 `site.key`（`amj4k` 这种内部 id） |
| 搜索只走 TVBox | 停用采集源那轮并发请求；无站点时提示去 TVBox 订阅页 |
| 详情换源按钮 | `换源（N 个可用）`，原位置展开（非弹窗），可收起 |
| 启动黑屏 6-8 秒 | 内置 jar 铺设移到 daemon 线程 + 版本号标记短路 |
| 崩溃日志不记录 | `CrashLog.install()` 从未被调用，`dir` 恒为 null，`write()` 直接 return；已接入 `Application.onCreate` 首行 |
| 导出日志没内容 | `exportText()` 只读内存环形缓冲；改为合并磁盘最近 3 份崩溃报告 |
| VIP 订阅拆分 | 内部点播 + 体育两条；**只补体育，绝不改名点播订阅**；含自动迁移 |
| 建站防护 | `SpiderBridge.site()` 加 try/catch + 日志 |
| 内存快照 | 见「已知问题」 |

---

## 六、踩过的坑（别重复踩）

1. **不要把「地址等于内置点播地址」的订阅改名**。点播与 VIP 共用同一份 `WBOX.json`，
   改名成 VIP 后它会被隐藏、不计入可用源 → 首页「需要点播源」、搜索空白。
2. **`LazyVerticalGrid` 不能放进 `LazyColumn` 里并 `fillMaxSize()`**，会拿到无限高度约束，
   测量阶段直接崩。站内网格要给 `Modifier.weight(1f)` 且有有界父容器。
3. **`assets` 的 `noCompress` 不能写 `'dex'`**：对所有同名后缀生效，
   `classes*.dex` 不压缩会让 APK 从 31.5MB 涨到 77.5MB。
4. **删了 asset 必须同步改引用**：`SpiderRuntime` 里硬编码 `spider/spider_666.jar`，
   删文件不改代码会抛异常。
5. **`DebugLog.kt` 的包名是 `com.libretv.tv.data`**，不是 `com.libretv.tv`。

---

## 七、待办

- [ ] 定位并修复「开 VIP 后搜索/详情崩溃」（最高优先）
- [ ] 详情页加载慢
- [ ] TV banner
- [ ] 采集源死代码（`SourceManager` / `VodApi` / `VodNav` / `VodSearch` / `DoubanBrowseCache`）
      仍在，因为首页推荐依赖它；彻底删除需先把首页换成 TVBox 站列表
- [ ] 版本发布（目前只有本地包，未上 GitHub Release）

---

## 八、许可证与来源

本工程衍生自 WBOX（LibreTV-Native）自有代码；播放器使用 AndroidX Media3（Apache-2.0）。
内置的三个 spider jar 来自 `wgsjjj/tvbox-spiders`，版权归原作者，仅作运行所需的内置分发。
