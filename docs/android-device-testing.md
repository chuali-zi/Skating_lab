# Android 设备调试与回归

本项目使用 **Android Emulator + Mobile Next Mobile MCP + ADB**。Mobile MCP 是开发辅助工具，运行于开发机，不属于用户 APK 或后端运行依赖。

## 工具选择与连接方式

| 工具 | 本项目用途 | 官方资料 |
| --- | --- | --- |
| Android Emulator / ADB | API 36 虚拟设备、APK 安装、服务端口转发、日志和显示配置 | [Emulator](https://developer.android.com/studio/run/emulator)、[硬件加速](https://developer.android.com/studio/run/emulator-acceleration) |
| Mobile Next Mobile MCP | 用 MCP 读取原生界面、点击、输入、滑动、截图 | [项目](https://github.com/mobile-next/mobile-mcp) |
| Maestro | 已调研的候选，适合后续独立 YAML 流程；本轮未安装或声称执行 | [官方安装文档](https://docs.maestro.dev/maestro-cli/how-to-install-maestro-cli) |

`tools/mobile-testing/mobile.mjs` 使用 MCP SDK 建立真实 stdio 连接。调用 `initialize / tools/list / tools/call`，无需修改全局 IDE 配置，也不会开启网络监听端口。连接仅在测试进程内存在，不能等同于已经在 Codex 插件目录安装全局插件。

固定版本：`@mobilenext/mobile-mcp` 1.0.17、`@modelcontextprotocol/sdk` 1.32.2，传递依赖由 package-lock 固定。MCP 包为 Apache-2.0；其 mobilecli 二进制依赖使用 FSL-1.1-ALv2，不能将整个工具链统一称作 Apache-2.0。遥测关闭，未连接云设备账号。测试截图、界面文本、日志和模拟器数据均写入 Git 忽略目录。

## 准备与运行

需要 Node.js 20+、JDK 17、Android Platform Tools、Emulator 和 `system-images;android-36;default;x86_64`。SDK 默认位于 `android/.tools/sdk`，也可通过 `ANDROID_HOME` 指定。AVD 存储于 `android/.tools/avd`。

```powershell
# 项目根目录，先按 README 启动本机数据库与 Java 服务。
$env:JAVA_HOME = 'C:\path\to\jdk-17'
& android/.tools/sdk/cmdline-tools/latest/bin/sdkmanager.bat --sdk_root=android/.tools/sdk 'emulator' 'system-images;android-36;default;x86_64'
& scripts/start-android-test-device.ps1
npm.cmd ci --prefix tools/mobile-testing --ignore-scripts
node tools/mobile-testing/mobile.mjs mobile_list_available_devices
node tools/mobile-testing/mobile.mjs mobile_install_app --device skating_api36 --path D:/path/to/app-debug.apk
node tools/mobile-testing/mobile.mjs mobile_launch_app --device skating_api36 --packageName com.skatingcoach.android
node tools/mobile-testing/mobile.mjs mobile_list_elements_on_screen --device skating_api36
node tools/mobile-testing/mobile.mjs mobile_take_screenshot --device skating_api36
```

SDK manager 在本机曾出现下载停滞。实际安装回退为从 Google 的 `dl.google.com/android/repository` 下载原始 ZIP，并逐个比对 Google repository XML 的 SHA-1 后解压。使用 Emulator 37.2.13 / build 16740729、API 36 默认 x86_64 镜像 revision 2；没有改用第三方镜像。

`start-android-test-device.ps1` 检查硬件加速、创建专用 AVD、后台启动模拟器，并建立 `adb reverse tcp:8080 tcp:8080`。App 调试版服务地址为 `http://127.0.0.1:8080`，空访问凭据只适用于本机开发会话。

Mobile MCP 在本机返回的设备 ID 是 AVD 名 `skating_api36`；ADB serial 是 `emulator-5554`，不能混用。脚本可通过 `MOBILE_DEVICE` 和 `ADB_SERIAL` 指定另一台专用测试设备，执行前会核对两者是否指向同一设备。系统文件选择器脚本按本轮默认英文 AOSP 系统的 `Show roots / Downloads` 操作。

安装 APK 并在 App 连接本机服务后，顺序执行，不能同时操作同一台模拟器：

```powershell
npm.cmd run test:plan --prefix tools/mobile-testing
npm.cmd run test:profile --prefix tools/mobile-testing
npm.cmd run test:resilience --prefix tools/mobile-testing
npm.cmd run test:upload --prefix tools/mobile-testing
```

`test:resilience` 会在专用模拟器中停止并重启本 App、临时移除服务端口转发、旋转屏幕、修改字号/显示大小/深色模式，结束时恢复。`test:upload` 额外需要 PATH 中有 FFmpeg，本轮使用 8.1.1 生成一秒纯色测试视频，测试后删除本次产生的资料和模拟器文件；Java 测试使用仓库内同源 Base64 小样本，不依赖 FFmpeg。不要对个人日常手机或生产账号执行这些脚本。

测试报告、UI 树、MCP 截图和 ADB 全屏截图位于被 Git 忽略的 `tmp/mobile-testing/`。文件名带 `-mcp` 的是 MCP 截图，不带此后缀的是实际 ADB 全屏截图。编排自测会留下带 `MCP-` 唯一名称的开发方案供检查；资料/记忆测试只操作它自己创建的记录。

脚本不会清理已有真机或其他模拟器数据。自动化只应指定本项目专用测试设备。界面操作每次先获取当前可访问性节点，再按节点引用或实际位置操作；截图用于核对布局。ADB 用于日志、显示配置、文件推送和端口转发。

本轮发现 Mobile CLI 1.0.23 的快照可能省略 Android 系统软键盘和剪贴板浮层。Unicode 输入借助系统剪贴板，临时浮层会拦截应用按钮的点击。因此 `ui.mjs` 通过 `dumpsys input_method / window` 检查状态、等待浮层消失，再重新读取节点位置；用 `adb exec-out screencap -p` 检查完整屏幕。不能仅凭 MCP 返回“点击成功”就认定功能已执行，关键流程还核对真实 Java/PostgreSQL 状态。

## 验证边界

编译、单元测试、lint、设备界面流程和真实云端模型质量是不同的验证层。没有云端模型凭据时，只能检验推荐入口、状态与错误恢复；不能把它报告为教练建议质量已验证。设备结果与修复记录见本文件后续实测记录。

## 2026-11-14 实测与修复

环境：Windows、WHPX 硬件加速、Pixel 7 配置的 `skating_api36`，默认 1080×2400 / 420 dpi。兼容性用例临时改成 720×1280 / 320 dpi、字体 1.5 倍、深色模式并打开实际系统键盘。使用真实 Java HTTP 服务及 PostgreSQL/pgvector，没有用本地假数据代替 App API。

| 发现的问题 | 修复和验证方式 |
| --- | --- |
| Kotlin 默认 `SINGLE` 未序列化，单跳到服务端变成未知动作类型 | `PlanElement.type` 显式编码；契约测试及模拟器保存后读取真实方案确认 |
| 从列表打开已存预案时停留在主编排，可能沿用当前草稿的上下文 | 预案模式由 ViewModel 管理，恢复关联主方案、已完成前缀和原预案标题；实际打开后验证只读前缀 |
| 空白比赛范围被存成私有赛事键，通用资料未进入省略比赛范围的 RAG 检索 | 入库与查询统一处理空值，兼容旧空字符串记录；集成测试验证教练上下文、赛事过滤及跨用户隔离 |
| 键盘弹起时内容区域缺少明确的 IME 适配 | Scaffold 增加 IME inset，Activity 使用 adjustResize；核对小屏大字号的 ADB 全屏截图 |
| 连接失败直接显示底层英文异常 | 连接/超时错误转为可操作的中文提示并保留 cause；真实断网重启验证草稿仍在、恢复连接后可继续 |
| 上传 MP4 的容器信息被当成文档正文，显示部分可用 | 按文件实际内容检测媒体，等待后续视觉/音频理解，不生成证据块；生成的纯色视频及伪装成 text/plain 的视频均用于回归；客户端明确说明目前不能判断动作或能力 |
| Windows 服务运行时锁住 target JAR，重新打包失败 | 启动内容哈希命名的运行副本；已在服务保持运行时成功重新打包 |

| 检查 | 结果/覆盖 |
| --- | --- |
| Java `mvnw package` | 54 项测试，0 失败/错误/跳过；其中真实 PostgreSQL 集成 16 项 |
| Android `assembleDebug testDebugUnitTest lintDebug` | 构建通过；9 项单元测试通过；lint 0 errors、15 warnings |
| APK `apksigner verify` | 通过，调试签名 v2 |
| `smoke.mjs` | 5 项：登录与目录；单跳/连跳/执行时间保存；长按拖动、下移及撤销保持动作与时间关联；预案冻结前缀；直接重开预案 |
| `knowledge-memory.mjs` | 4 项：记忆创建/纠正/来源；遗忘；自由中文资料入库/检索/来源；撤回后检索不再返回 |
| `upload.mjs` | 2 项：Android 系统文件选择器上传 UTF-8 文本并核对实际内容；上传合成 MP4 后显示待分析、证据块为空 |
| `resilience.mjs` | 5 项：断网重启保留草稿并重连；未配置模型时保留输入；横屏；小屏/大字/深色/真实软键盘；本轮日志无本 App 崩溃或 ANR |

设备流程合计 16 项通过，详细结果在 `tmp/mobile-testing/` 的四份 `*-report.json` 中；每项保存实际 passed / failed 状态。后续修改后应重跑受影响流程，不能只依赖历史通过记录。完整屏幕截图包括 `recovery-reopened.png`、`uploaded-document.png`、`uploaded-video.png`、`offline-draft.png`、`landscape.png`、`small-keyboard.png`。

本轮不包含真实云端教练盲评、训练视频动作识别、实体手机、多厂商 ROM、低 Android 版本或发布签名验收。服务未配置 LLM/Embedding，设备流程核对的是明确的未配置状态；视频验证的是上传和诚实的待分析状态，不是能力判断正确率。原有 15 条 lint 警告仍保留，不用 baseline 隐藏。

## 维护分支 Linux 自动验收（2026-12-11）

维护分支 CI 新增独立设备验收作业，使用同一提交中 Android 作业已构建且校验过 SHA256 的 Debug APK。仅在维护分支 push / 手动运行时执行，不在 PR、真实设备或生产环境执行。标准 Ubuntu runner 上检查 KVM，启动独立 API 36 Pixel 7 AVD，创建一次性 PostgreSQL/pgvector 数据库与开发配置服务，确认健康且未配置云端模型后安装 APK、通过 adb reverse 连接服务，运行已有 `test:plan` 五项原生 UI / API 流程。脚本明确拒绝非 Actions Linux 环境，执行结束清除本次容器与数据库卷；结合唯一项目名避免误删其他实例。失败不降级为声称通过，保留合成 UI 截图与报告三天。此作业不替代真机、正式账号或模型效果验收。首次实际 Linux 运行结果以 Actions 作业为准，不引用历史 Windows 结果作为通过证据。

二次实测确认 API 36 启动、APK 安装、应用启动和后端健康；首次用例在连接弹窗读取失败。新 UI 已将编排改为紧凑列表、重命名弹窗及跳跃编辑底部面板，旧测试脚本使用的是旧标签。本轮更新 `test:plan`，改用 ADB UI Automator 活动窗口无障碍节点（而非固定坐标）进行弹窗、编辑、拖动与保存；仍通过实际 Java/PostgreSQL API 验证动作、时间、身份及预案来源，并核对重开三方 BV 标签。其他测试仍使用 Mobile MCP。解析器单测不等于设备验收；以最新 CI 实际结果为准。

第三次设备实测（Actions 48728672135）：登录与目录、双行编辑与 PostgreSQL 保存两项通过；重排并保存也成功，但撤销后二次保存失败（界面明确显示版本冲突）。检查发现撤销快照恢复了旧的 planRevision。修复为保存成功后同步同一编辑历史的身份/版本、撤销时核对版本和身份，重新打开方案或新建时不恢复上一个快照；保持服务端乐观锁机制。新增 3 项回归测试，原端到端断言保持不变，等待复测确认。

第四次设备实测（48731833649）登录、双行保存、拖动/撤销/再次保存 3 项通过；第 4 项实际求解 BV 9.79 / 8.36 / 9.79，收益 +1.43，却因主编排未保存提示无法保存预案。服务端会规范化保存后的方案结构，因此客户端改用保存响应中的规范化动作、规则与分界作为确认基线，只同步请求期间未继续修改的字段，同时保留版本检查。P15 第一阶段：主编排变更时未编辑的自动预案重新求解，手动调整或实际连续失误预案保留冻结前缀/后续动作，并按行 ID 显示删除、修改、顺序、分界、规则、能力变更待核项；未保存的来源变化禁止静默关联。尚未实现完整三方自动合并或跨进程保存待核状态。新增 5 项回归，设备复测待确认。

## 2026-12-13 的补救草稿验收

`test:plan` 在原有六项（包括预案合并并另存）之后，使用同一套合成方案执行第七项。只在专用 Android 模拟器上运行。该项会临时撤掉服务的 adb reverse 映射，通过“档案 → 离线编辑”结束联网会话，将新预案中第二跳 2A 的时间从 160 改到 162 秒。看到“本机预案草稿 · 待同步”后强停并重启应用，核对进程号变化、第一跳锁定、历史 BV、实际输入框和服务端原值。

退出账号后再次冷启动，访客不能看到原方案和草稿。恢复转发并登录原账号，手动确认保存。核对新预案只增加一个版本，动作 ID、已完成前缀、基准、合并参照和来源保持一致，旧预案仍为 150 秒。再次强停重开，已确认的草稿应消失。第七项保留 `recovery-offline-reopened`、`recovery-offline-picker`、`recovery-offline-time` 和 `recovery-synced` 的截图和界面节点。

进程退出后只保留本机工作区指针，不持久化访问凭据。共享设备交接前应在“档案”中退出账号。离线修改只保存在当前设备，联网后由用户确认提交。目标预案已更新时可另存为新预案。来源已更新时需先打开最新主编排，再从本机草稿进入合并预览。无法安全合并时保留草稿，用户可在本机草稿列表逐份确认删除。

## 自由滑规则版本的设备验收

在离线同步后的干净冷启动之后，最后一项通过开发服务写入三份合成方案，从 Android「准备 → 查看已保存方案」逐个打开。核对两季的 `+REP` 行分以及前一版历史提示，逐份检查打开前后的服务端存档一致。CI 要求九项全部通过，并保留 `season-2627`、`season-2526`、`season-historical` 截图和界面节点。详情见 [计分说明](scoring-implementation.md)。

API 36 启动后，CI 在调整显示参数后先等待桌面窗口就绪，再启动应用。全新安装必须实际出现「登录并开始」。遇到无响应弹窗不会自动关闭，也不会把空的无障碍树视作登录完毕。赛季用例有意使用与计划线 0 冲突的 20、50、80 秒，检查三份方案的“按时间加成 0 跳”和各自的第二行 BV。

## 花滑编排台的视觉与交互回归

在专用测试账号和隔离服务中检查以下场景。双刃线只表示动作的阅读顺序，图上的间距不代表秒数或实际滑行距离。时间轴展示选手填入的计划开始时间，未填显示“待定”。圆形标单跳，菱形标组合，已完成的动作改用勾号和锁形图标。

| 入口 | 复现动作 | 应当观察到的结果 |
| --- | --- | --- |
| 冷启动 → 登录并开始 | 用全新 Debug 安装启动，在登录页展开「连接设置」，核对开发服务地址，收起后点「登录」 | 欢迎页允许离线进入。练习账号默认隐藏地址和凭据，登录后出现赛季和可用单跳。重开有内容的离线工作区直接回到工作区 |
| 准备 → 空白编写 → 第一跳 | 点节目名修改，选 3S+2T，点动作再展开「起跳时间」 | 只添加所选的连跳。时间留空时显示待定，填入秒数后在时间轴核对。也可用「添跳」手工输入 |
| 准备 → 空白编写 | 选 2026/27 成年女单自由滑，输入 3S+2T 和 2A，开始时间分别为 20、150 秒 | 显示 0:20、2:30，两行分别标前半、后半，第二行带 ×1.1。跳跃 BV 合计 9.23 |
| 编排 → 拖动 → 撤销 | 先用无障碍操作下移第一跳，撤销后再用手柄拖动同一跳，立即再次撤销 | 两次撤销均恢复顺序、动作 ID 和时间。上一条提示不能挡住底栏。计分板不参与排序，分界线仍可移动 |
| 编排 → 失误预案 | 生成预案，检查已完成段，滚动后编辑后续动作 | 已完成动作只读且无拖动手柄，后续动作可改。各行使用可见文本区分失误点、补救、待调整和实际加成 |
| 档案 → 离线编辑 | 在离线恢复设备用例中，修改第二跳为 162 秒并重启 | 时间轴显示 2:42，原始输入框仍为 162。历史基线与本机待同步提示可见，缺少可核对的分值时不显示收益 |
| 本机预案草稿 → 继续编辑 | 重开后点击待同步提示，再继续编辑 | 对照同一动作 ID，显示第 2 跳 2A 从已保存的 2:40 改到本机的 2:42。仅重排不会产生时间变化。继续编辑后，第一跳仍锁定，第二跳依旧是 2:42 |
| 准备 → 查看已保存方案 | 从有多份方案的列表打开预案 | 能按标题、类型和跳跃顺序区分方案，重开后保留已完成段 |
| 窄屏与夜间 | 屏幕 480 × 960 px、密度 240 dpi、系统字体 1.3 倍、动画时长比例 0，另在正常密度下启用夜间模式 | 320 dp 宽时上下滚动可达首尾动作和情景记录。固定的添跳与保存操作不盖住输入框。关闭动画时仍能看到当前选中项、分值及本机状态 |

`RinkPresentationTest` 检查小数时间、动作记号、计分板与分界线的索引映射以及主题配色。原有 `test:plan` 还会读取 Android 无障碍树，核对撤销后的动作、分段、系数、9.23 分和重启后的 2:42。色值测试只检查指定的前景和背景组合。实际布局、屏幕阅读器、键盘覆盖及触控仍需设备复验。

对照截图使用同一份六跳样本。按 22、49、88、129、167、204 秒安排 3Lz+3T、3F、2A、3Lo、3S+2T、3Lz，计划线位于第三跳后。原计划 36.74 BV。把第一跳改为已完成的 3Lz，后续照旧为 31.24。将 3T 接在 2A 后得到 35.44，补回 4.20 BV。以上是合成编排的跳跃基础分，不含 GOE、节目内容分或扣分。

### 逐跳调时间

当前 `test:plan` 按顺序验收登录、双行保存、调序与撤销、逐跳调时与撤销、创建预案、重开预案、预案合并另存、离线重启与同步、赛季历史回放。CI 要求九项名称互异且全部通过。

主编排和失误预案末尾可点「起跳分布」进入调时。图上横坐标按实际填写的时间定位，最大刻度只表示视窗范围。曲线起伏是装饰。时间缺失时提示待填数量，逆序或同秒时明确提示，不擅自重排。两跳时读出间隔，多跳时读出相邻跳跃的最短间隔。调时预览也会跟随当前时点更新。用 20 秒和 150 秒的两跳检查间隔为 130 秒，第二跳挪到 100 秒时为 80 秒，撤销后回到 130 秒。

在主编排或失误预案点「调时间」。每行粗线表示可移动区间，琥珀线来自当前规则快照。滑块空心时属于待填，按住预览并横拖，松手只写入本跳开始时间。向上移出 48 dp 取消，竖向起手优先滚动。点跳跃，展开「起跳时间」编辑精确秒数。键盘左右每次移动一秒，无障碍操作另支持设置进度。点「完成」回到原有手柄调序。

- 用 20 秒的 3S+2T 和 150 秒的 2A 做设备回归。按 2026/27 成年女单自由滑规则，第二跳先移到约 100 秒，9.23 应变成 8.90，撤销后回到 150 秒及 9.23。移动期间不保存、不重新计分。时间分段只提示计划，实际加成仍须等待服务端核算。
- 冻结前缀不生成可拖控件。可编辑跳跃的范围受所有已知前后时点约束，允许同秒。相邻时间矛盾时用精确输入修正。最右刻度是视窗范围，取规则分界的两倍或最晚已填时间中较大者，缺规则时用四分钟视窗并标分界待核。更晚的时点可用秒数输入，视窗会随之扩大。
- 在预案离线手改后结束进程再进入，核对手改时间、已完成前缀和原始基准。若直接撤销，检查没有多出待同步草稿且其他草稿未变。

设备作业额外保存 `welcome`、`login`、`prepare`、`blank` 和 `history` 的截图和界面节点。登录图在连接设置收起、凭据空白时采集。检查滑块按住时高亮当前行、预览秒数，松手前不更新总分。实色模式不绘制透明材质，仍保留指槽、边框和半程标记。

欢迎页和节目封面使用贝加尔湖冬季实拍 [Baikal ice on sunset - edited.jpg](https://commons.wikimedia.org/wiki/File:Baikal_ice_on_sunset_-_edited.jpg)，© Sergey Pesterev / Wikimedia Commons，Cart（W.carter）编辑。两份随 APK 离线分发的 WebP 经缩放、转码，按界面裁切；封面毛玻璃另加预模糊。两张派生图按 [CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/) 分发，署名也随 APK 打包。低内存设备及 Android 14 以上选择增强对比度时改用实色。

### 逐跳顺序偶发失败的定位

CI 49079104360 的一次尝试提交了新版本但动作顺序未交换；原断言重跑通过。该失败产物在保存后只有原 UI 顺序，不能判定是拖动未生效还是保存时顺序丢失。调序回归分别记录单次拖动前、调序后保存前、撤销后保存前三个 UI 观察点。若一次拖动后观察不到两行交换，测试先停在 UI 阶段；若界面交换但落库顺序错误，测试报保存阶段差异。不会重复滑动把偶发失败冲掉，动作 ID、时间及 revision 断言保留。
