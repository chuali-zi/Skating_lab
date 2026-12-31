# Skating Coach 2026 年 12 月维护交接

**交付定位：白色／冰蓝原生 Android 开发验收版，供本机调试、后续开发和模拟器复核。** 业务代码基线为 `ca43fee308e414bb4089f0348c9e89d3aacc4e6f`（12 月 30 日全量实测）；本交接文档提交仅补齐文档，最终当次 CI、二进制及签名以独立交付记录为准。主分支未合并，极光版本已弃用。继续开发从 `codex/skating-coach-dec-maintenance` 分支开始。

## 一、实际完成的工作

| 工作域 | 验收后的行为 |
|---|---|
| 能力 | 高周单跳自动补选低周，主动取消保持；单跳和完整连跳独立；连跳搜索紧邻输入；整组移除可撤销 |
| 硬条件和偏好 | 任意固定跳位、必选完整动作、禁用完整动作／全局跳种；冲突阻止计算并保留设置；不稳、后半程不宜及正向完整动作优先排序，硬条件先行；五类折叠、摘要及重置 |
| 编排 | 维护真实行身份、顺序、可选秒数与分界；无秒数分段试算；同规则口径比较 BV，明确另存新 MAIN 保留原草稿、预案和云端原件 |
| 失误 | 默认最高 BV 连跳漏接、等分取先；无连跳不自动假设失误；记录明确实际跳空／摔倒；冻结前缀、保留手改、可继续失误；体力下降用保守约束，非成功率模型 |
| 本机与云端 | 草稿按账户、服务与主编排隔离；版本冲突确认不覆盖；离线编辑及进程重建后取回，重连不自动写；独立 MAIN 文件备份、校验与恢复 |
| 资料 | 自由文字、原文定位、部分可检索与待识别状态；检索区分当前比赛和通用资料，明确其他比赛；查询／比赛／刷新改变使旧命中失效；检索内容不自动替换计分规则 |

以 [维护记录](maintenance-december.md) 为变更与复测史，以 [PRD v0.8](PRD.md) 为目标，以 [架构](architecture.md) 与 [后端审计](auto-choreography-backend-audit-2026-12-14.md) 为代码边界。不要将目标文档中的能力一概视为本次验收通过。

## 二、逐项 PRD 对照（截至 12 月 30 日实际结果）

“实测”指已有对应具体合成夹具的界面或接口证据；“部分”指路径实现且部分实测，但 PRD 更广范围仍留待验证。所有设备证据来自隔离 API 36 x86_64 模拟器，非实体手机。BV 指理论基础分，不含 GOE、PCS、摔倒扣分或真实兑现率。

| 编号 | 状态 | 验收证据与剩余边界 |
|---|---|---|
| P01 | 实测 | 高周自动补全低周；已选清单、分组和独立选中；12/29 CI 52429921742 |
| P02 | 实测 | 主动取消 2A，继续选择高周组仍不恢复；同上 |
| P02a | 实测 | 四周选择后从两周组清除到仅一周 6 项，撤销恢复 17 项与独立连跳；同上 |
| P03 | 实测 | 原生输入 3S 后显示组合，实际选择并保存清单；同上 |
| P04 | 实测 | 3S+3T 带出可取消的 3S+2T；同上；其余降低难度组合的产品规则仍需细化 |
| P05 | 实测／部分 | 51228617445、51494908711、51541002333、51706945327：2A/2Lo 固定保护、必选／禁用冲突、定性优先 5.17 排在 6.93 前、清空后复算 6.93；自由文字自动提取为可编辑条件未在最终无模型链路验收 |
| P06 | 部分 | 实际打开 2026/27、2025/26 赛季与历史单跳计分；52719306467 验证资料适用范围；任意赛事名字搜索、所有赛制匹配尚未逐项验收 |
| P07 | 部分 | 52659899671 真实 UI 自由文本，真实 API 普通文本／PNG 处理及状态展示；不要求模板。自动可编辑规则理解、歧义澄清、任意非模板规则执行未验 |
| P08 | 实测 | 最终常规第一项无模型、无公网查询确定性求解与独立 BV 复算；显示排序和总 BV |
| P09 | 实测 | 原生两条有时间动作编辑与持久化、实际重写、规则与 BV 更新 |
| P10 | 实测 | 稳定版原生排序及撤销、保留行身份与时间；与极光试验失败无关；设备差异待测 |
| P11 | 实测 | 2A 时钟跨半程、撤销不重排；固定时间阈值与历史计值；未填秒数只做分段试算 |
| P12 | 实测 | 52486310119 5.60／6.05 选后一组、6.60／6.60 选前组，默认严格保持后续；纯单跳手动输入 1A，不自动假设 |
| P13 | 实测 | 51881681119 明确跳空 2Lz 与摔倒后实际 2Lo 分别入历史，不猜实际；不模拟 GOE／扣分 |
| P14 | 实测 | 原生预案创建、冻结实绩、手改后重开与历史 BV 标签；冻结部分不可被后续求解改写 |
| P15 | 实测／部分 | 预案三方合并预览、冲突拒绝、手改保留、明确保存新预案；不是所有自由文本与任意跨版本规则变更都已验证 |
| P16 | 实测 | 体力约束下 7.93→7.93，保留原安排；普通补接 9.36，52041965520；不代表搜索全局最优 |
| P17 | 实测／部分 | 51286932732 A 本机 2F、另存 B 2Lo、A 云件与预案不变且重开 A 仍 2F；独立 MAIN 文件恢复另测；完整 App 数据／全部记忆与预案迁移未验 |
| P18 | 实测 | 再次漏接及独立实际动作历史，原预案与下一首跳不被覆盖；常规第17、20项 |
| P19 | 实测／部分 | 禁用 2A 与固定冲突，计算不可点、解除后合法 5.17；非模板自然语言复杂矛盾未验 |
| P20 | 模拟器实测 | 登录、准备、编排、预案、保存与重开均走原生；真实手机、厂商兼容与发布验收待做 |
| P21 | 实测／部分 | 后半程不宜与稳定性影响候选，固定项不解锁；完整自然语言及真实选手疲劳效应未验 |
| P22 | 实测／部分 | 定性条件不要求成功率，无模型可算、可解释排序；真实选手收益模型待验证 |
| P23 | 实测 | 取消独立 3T 保留 3S+3T；全局跳种禁用与完整动作独立；CI 52429921742 及 51494908711 |
| P24 | 部分 | 原文保留、部分证据与明确待核状态、检索定位可追溯；特殊计分／例外自动拆解与执行未验 |
| P25 | 部分 | 文本 partial／LAYOUT_REVIEW_REQUIRED、PNG awaiting_visual／VISUAL_PROVIDER_REQUIRED；检索不假称完整理解；OCR、多模态识别、矛盾条款消解未验 |
| P26 | 实测／部分 | 20 秒 3S+2T 漏接、150 秒 2A：普通 9.36，体力限制 7.93，原实际和时间锁定；历史明确保留限制与说明；真实疲劳生理及兑现收益未验证 |

最终 26 ＋ 5 是独立命名的回归门槛，不是 27 个 PRD 场景全部完成。具体机器断言见 `scripts/ci-android-acceptance.sh` 与 `tools/mobile-testing/smoke.mjs`、`backup-migration.mjs`。

## 三、怎么上手

1. 先阅读下方安全安装；准备 JDK 17、Android Platform 36、SDK Platform Tools 和 Docker Desktop，使用测试数据。APK 仅是客户端，需要本机 Java 服务。
2. 在新的独立目录拉取维护分支，保留原 Windows 工作目录和未提交修改：
   ```powershell
   git clone --branch codex/skating-coach-dec-maintenance https://github.com/chuali-zi/Skating_lab.git skating-dec-review
   cd skating-dec-review
   git rev-parse HEAD
   .\scripts\init-local.ps1
   .\scripts\start-server.ps1
   ```
   本机数据库默认 15432、服务 127.0.0.1:8080；以 `GET http://127.0.0.1:8080/api/v1/health` 核对服务就绪。调试时不要配置模型密钥；确认返回 modelConfigured=false。
3. 对全新测试设备／模拟器，用 `adb devices` 确认唯一目标；`adb -s <测试设备序列号> reverse tcp:8080 tcp:8080`，确认签名及备份保护后才安装准确调试 APK。App 连接服务填 `http://127.0.0.1:8080`，本机开发 profile 才可留空凭据登录；生产身份尚未接入。
4. 准备页选择比赛与动作；例如选 3S+3T 并取消独立 3T，确认组合仍在。使用「按明确偏好试排」设置固定跳位、必选、禁用或优先，计算候选，明确打开或另存。未填秒数仅位置试算；在编排页编辑后可拖动分界、撤销。含连跳时打开预案，核对最高 BV 情景；选择其他失误时填写实际完成的动作。
5. 保存主编排、预案，再打开历史；更换比赛或修改资料不自动把搜索结果应用为执行规则。无模型时使用确定性试排，不依赖历史三档模型入口。

## 四、安全安装与恢复（先读）

> **先导出、后安装；签名冲突就停止。** 已有旧版：在主编排页使用「本机草稿备份」导出当前未同步主稿 JSON，保存到 App 之外，检查文件存在、可读，另存原件。若旧版没有导出功能、草稿包含未同步预案或找不到有效备份，不要卸载、清除数据或覆盖。检查准确 APK 的 SHA-256 与实际签名证书（`apksigner verify --print-certs`）；签名不一致停止，保留旧 App 与数据。不同调试 CI 证书可能不同。合成模拟器跨版本文件恢复通过，不等同原地升级或全部 App 数据迁移。

- JSON 上限 64KB，带版本、账号/服务和规则快照指纹；只有空白独立 MAIN、同账号/服务、同规则快照才允许恢复。文件包括动作、时间、分界、已选动作、标题与情景文字；不含云端 ID/版本、凭据、预案或可执行规则载荷。恢复创建独立本地行身份，非云端替换；已有草稿拒绝覆盖。
- 出现「当前规则快照与备份不同，暂不恢复，避免改变计分依据。」：保留原文件及旧 App，不强制恢复，不修改指纹或将文件认定为损坏。复核当时的比赛及规则，有同规则的安全环境再恢复。
- 重连后检查本机编辑仍在，明确保存才推进云端版本。发生 409 或版本提示，阅读云端新版并决定保留本机还是明确载入；不要强行覆盖。
- 历史夹具是 12 月 26 日 e47774de 原始实际交付包，不可用重新编译的旧源码代替。原始 ZIP SHA-256：`d7853b7eb0a5af511f8c4d0701da872e5be62b4fbad47f947dac9cfe4084dfc7`；内 APK：`cd44144752d0285be62e9683c29bbbeb484046bf21b0328e23d58df0b1247737`；证书：`5f6ed0ca787d626e808cb5cf6c702d5d9117e181209d68df8a726ed95d2a8404`。原 artifact 17908186685，run 51937438970，到期 2027-01-02 18:56:44 北京；准确原 ZIP 另有私有长期归档。公开 CI 持久来源尚未配置。

## 五、构建、验收与复现

在新检出目录固定到最终交付的准确 commit，勿仅用活动分支名复现实验。依赖基线见 [Android 开发](android-development.md)、[服务端](../server/README.md)。

```powershell
# Windows，从仓库根目录
cd server
.\mvnw.cmd -B --no-transfer-progress verify
cd ..\android
.\gradlew.bat --no-daemon testDebugUnitTest assembleDebug
cd ..
Get-FileHash .\android\app\build\outputs\apk\debug\app-debug.apk -Algorithm SHA256
```

新签名或重建字节不同是正常可能性；不要声称重建产物等于已验收二进制。实际 CI 在 Ubuntu 24.04 使用 JDK 17、固定 Maven wrapper 版本与校验、FFmpeg、Node 22、Gradle wrapper、Android36/Build Tools36.0.0、KVM。四个 job 为 server、android、emulator、backup-migration。源码审查与完整 CI 以 `.github/workflows/maintenance.yml` 为准。服务端 225MB 左右 JAR 在短期 CI artifact 内，不能依赖永久下载；需要时从准确源码重新构建。

**仅在全新一次性 Linux GitHub Actions runner 运行下面步骤**；脚本会创建／wipe 隔离 AVD、启动和删除专用测试数据库、在合成迁移中卸载测试 App。不要在日常手机、现有数据库、长期共享 runner 或用户数据上执行。按 workflow 的 Setup Java、Node、Android、KVM 环境准备同样版本；确认 runner 自带 `GITHUB_ACTIONS=true`、`RUNNER_OS=Linux`、`GITHUB_RUN_ID`、`GITHUB_RUN_ATTEMPT`、`GITHUB_SHA`、`GITHUB_STEP_SUMMARY`，检出 `GITHUB_SHA` 对应准确源码，不伪造 runner 标志。将刚在 server job 通过 verify 的 JAR 和其 SHA256SUMS.txt 放入 server/target，将最终准确 APK bundle 解压到 review-build；迁移需另将原始旧 ZIP 校验后解压至 prior-review-build。

```bash
sdkmanager --install 'cmdline-tools;latest' 'system-images;android-36;default;x86_64' 'build-tools;36.0.0'
npm ci --prefix tools/mobile-testing --ignore-scripts
(cd server/target && sha256sum -c SHA256SUMS.txt)
(cd review-build && sha256sum -c SHA256SUMS.txt)
bash scripts/ci-android-acceptance.sh review-build/skating-lab-debug.apk
# 迁移必须在另一个全新一次性 runner，准备同一 server 与候选 APK
echo 'd7853b7eb0a5af511f8c4d0701da872e5be62b4fbad47f947dac9cfe4084dfc7  historical-fixture.zip' | sha256sum -c -
mkdir -p prior-review-build
unzip historical-fixture.zip -d prior-review-build
(cd prior-review-build && sha256sum -c SHA256SUMS.txt)
bash scripts/ci-android-acceptance.sh review-build/skating-lab-debug.apk prior-review-build/skating-lab-debug.apk
```

两次执行各自留下 `tmp/ci-device/` 或 `tmp/ci-migration/` 的报告、环境、截图与 JSON。常规门槛精确 26 个唯一名称、全部 passed；独立迁移为旧包真实导出、干净安装后字节相同、同 profile 历史规则拒绝、候选恢复与独立持久化、非空保护和重启五项。两项独立产品门槛：

1. **已连接测试后端**：没有配置 LLM，不调用公网规则，确认结构化输入产生合法方案，独立复算 BV 一致。
2. **实际断网编辑**：系统飞行模式 1、Wi-Fi 0、移动数据 0、ADB reverse 移除；编辑末跳、强停进程重开，重连前后云端无自动写，明确保存版本 2→3 且行 ID 保持。不是手机离线自动编排。

12 月 30 日已实测完整 26＋5，详见 [52719306467](https://github.com/chuali-zi/Skating_lab/actions/runs/52719306467)。最终文档提交另有当次实际 CI；未完成前使用 12 月 30 日完整验证包而不是部分通过版本。

## 六、下一阶段优先级

1. **P0：真实设备与发布基础。** 真实手机测试主流程、弱网／重启、字体尺寸、不同分辨率、持续使用、签名与安装；建立长期一致的安全发行签名和正式身份、HTTPS、会话撤销、权限隔离及数据恢复流程。生产前完成合成及真实授权数据的隔离验收。当前开发会话只能本机用，不将 dev 或调试数据库暴露公网。
2. **P1：自由规则理解与审校。** P07/P24/P25 从保留资料状态、定位与文字检索推进到可编辑规则摘要、OCR 与多模态识别、矛盾条款解释；以真实授权规则文件、人工核对与特殊条款反例作为验收；不自动改规则快照。完整赛事名称选择与赛制覆盖（P06）同时补齐。
3. **P1：个性化推荐验证。** 用匿名、经授权的真实记录／教练盲评验证定性排序、疲劳约束、不同方案的实际兑现；只有数据足够才做概率模型，搜索预算及最优性边界需准确表达。
4. **P2：恢复与发行工程。** 单独验证原地签名一致更新、全 App/预案迁移、恢复失败后的无损操作；把原始历史 APK 作为经授权的持久 CI 输入、保持精确校验，不能在临时 artifact 过期后换成重编译包。建立性能基线、备份策略与运维监控，再决定生产部署。

本月维护不启用付费模型、不部署生产、不改变 main 或极光分支。项目消耗的独立周额度比例无法精确计量；实际投入以提交、CI 及设备证据核算。
