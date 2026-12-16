# Java 跳跃计分与验证

## 按选手定性偏好排序（试用接口）

`POST /api/v1/scoring/solve-layout` 可选填 `preferences`：

```json
{"preferences":{"lessStableActions":["3F+3T"],"avoidInSecondHalf":["3Lz","3S+2T"]}}
```

按完整动作匹配；给单跳设偏好不会连带标记含它的连跳。必用、禁用和固定跳位不受偏好改变。
合法候选先比较较不稳定动作次数，再比较后半程不宜做的动作次数，最后比较基础分。
后半程沿用 `secondHalfStartIndex` 的分段，可以明确指定，不需要输入秒数。
候选的 `preferenceFit` 给出两项计数，`preferenceDetails` 列出各项对应的从 1 起算的跳位和原始动作。动作可同时命中两类偏好；解释只反映显式标注，不是成功率，未标记不等于已证实稳定。
没有生效的偏好时仍按原 BV 排序。偏好在保留前三套之前生效；
如果 `searchComplete` 为 false，结果仅是已搜索候选中的推荐，不保证全局最优。当前三已满且某个前缀加上后续锁定位不可避免的偏好计数已严格更差时，不再试算它的后续；计数打平仍保留，继续按 BV 与稳定的并列顺序区分。

## 2026-12-15 计分、编排和失误预案复核

当前服务端通过 [RuleProfileRegistry](../server/src/main/java/com/skatingcoach/scoring/RuleProfileRegistry.java) 选择两个赛季、16 个男女单组别的规则。下方 11 月的章节记录初版契约。当前内置规则及验证范围以本节和 12 月的版本记录为准。

### 计分依据

- [ISU 2026/27 技术手册](<https://isu-d8g8b4b7ece7aphs.a03.azurefd.net/isudamcontainer/CMS/Corporate-Site/Sports-Rules/Figure-Skating-Rules/Handbooks-Single-%26-Pair-Skating/TP-HandbookSingles-26-27-15-July-2026-1784641784-3364.pdf#page=27>) 和 [2025/26 技术手册](<https://isu-d8g8b4b7ece7aphs.a03.azurefd.net/isudamcontainer/CMS/Corporate-Site/Sports-Rules/Figure-Skating-Rules/Handbooks-Single-%26-Pair-Skating/TP-Handbook-Singles-25-26-FINAL-21-July-2025-1753258145-8689.pdf#page=21>) 是组别要求和动作计数的对照来源。短节目分别检查单独 Axel、另一项规定单跳和两跳连跳。青年组另一项规定单跳在 2025/26 为 Lo，在 2026/27 为 Lz。不同组别允许的周数和组合见 [IsuRuleAuditTest](../server/src/test/java/com/skatingcoach/scoring/IsuRuleAuditTest.java)。
- 两季自由滑都区分 Euler 后的同足三转和直接迈步接 Axel。手册示例 `3F+Eu+2A` 属于连跳，`3F+Eu+3S+2A+SEQ` 在 2026/27 属于连续跳。2026/27 另起一组触发 Euler 互斥或超过连续跳名额时，按执行顺序处理超额组。没有尝试 Axel 且用满名额时，最后一个跳跃元素计零。
- 技术标记用于读取分值，判定重复时按跳种和计划周数合并。编排候选只含可主动选择的动作。未被分值表覆盖的标记仍保留为未知。核对 [2707](<https://isu-d8g8b4b7ece7aphs.a03.azurefd.net/isudamcontainer/CMS/Corporate-Site/Governance/Transparency/ISU-Communications/2707-ISU-SOV-SinglesPairs-2025-26-25-05-01-1747377995-9986.pdf#page=2>) 和 [2786](<https://isu-d8g8b4b7ece7aphs.a03.azurefd.net/isudamcontainer/CMS/Corporate-Site/Governance/Transparency/ISU-Communications/2786-SinglesPairs-SOV-Update-260602-1780481099-6311.pdf#page=2>) 的单人滑 BASE 列后，确认系统收录的一至四周 160 个条目一致。2025/26 另有 `1Eu` 及 `1Eu<<` 两项。按代码排序并统一为两位小数后，[SeasonRepeatTest](../server/src/test/java/com/skatingcoach/scoring/SeasonRepeatTest.java) 核验 2707 的 162 项摘要。裁判记录的空跳 Axel `A` 单独按尝试处理，分值为零。
- 在 80 秒、105 秒、120 秒各自适用的规则下，测试阈值前后各 0.001 秒和恰好达到阈值的情况。完全没有输入时间时可以拖动分界线试算。有实际起跳时间时由时间、窗口和名额决定加成。
- 两季当前自由滑包分别使用 `-rep80-v2` 和 `-rep70-v2`，短节目使用 `-sp-v2`。已识别的早期完整快照（含第一版 `-rep80-v1`、`-rep70-v1`）使用服务器保存的对应算法，打开时不改写历史方案。

### 独立对照

| 对照 | 验证方式 | 能说明的范围 |
| --- | --- | --- |
| 比赛官方分表 | [CanadaProtocolTest](../server/src/test/java/com/skatingcoach/scoring/CanadaProtocolTest.java) 每次构建重放加拿大站女单自由滑的 12 套、72 行。另用[核验脚本](../scripts/verify-official-protocol.ps1)直接提取 20 份 PDF 中的动作，调用打包后的服务 | 16 个规则组、144 套、672 行的 BV、逐套跳跃合计、加成和重复标记均吻合。用合成时间重现表中 `x` 标记，未从视频测量真实起跳时刻 |
| 小规模完整搜索 | [LayoutAuditTest](../server/src/test/java/com/skatingcoach/planning/LayoutAuditTest.java) 在 4 个可选动作、3 个位置的集合中组合动作范围、固定位置和分界线，独立用整数百分位求出前 3 名分值 | 覆盖 124 种输入，逐一比较候选分值、无解判断和搜索是否结束。大规模结构化搜索有 20,000 节点上限 |
| 推荐与补救 | 16 组规则各用默认、常用和全部单跳生成候选，检查动作库返回的连跳，再逐一重新计分 | 48 组输入全部有解，120 个候选的动作数量、规则检查和分值均通过。另测 2025/26 前半 1 组、后半 2 组的固定位置约束 |
| 不完整或矛盾的请求 | 覆盖必用、禁用、位置冲突、缺失分值、过期目标、未来固定位置及已完成前缀 | 找不到符合要求的候选时保留原稿。默认失误动作无法确定时提示手选，已指定失误但时间不齐时保留动作、分差待核算。异步任务也用独立数据库复核 |

结果只覆盖已表达的跳跃 BV 和编排条件。裁判的 GOE、节目内容分 PCS、非跳跃元素、个人疲劳和落冰概率不在本次校验范围内。推荐的稳健、均衡、进取标签描述连跳所在的位置。常规推荐会筛选候选池，结构化搜索返回 `searchComplete=false` 时也没有全局最优保证。

### 20 份原始分表的 HTTP 验证

| 赛事 | 组别 | 分表 | 节目 | 跳跃行 | 其中标记 x |
| --- | --- | ---: | ---: | ---: | ---: |
| [2025 总决赛](<https://www.isuresults.com/results/season2526/gpf2025/>) | 成年、青年男女单短节目和自由滑 | 8 | 48 | 240 | 92 |
| [2026 总决赛](<https://results.isu.org/results/season2627/gpf2026/>) | 成年、青年男女单短节目和自由滑 | 8 | 48 | 216 | 96 |
| [2026 加拿大站](<https://www.isuresults.com/results/season2627/gpcan2026/>) | 成年男女单短节目和自由滑 | 4 | 48 | 216 | 93 |
| 合计 | | 20 | 144 | 672 | 281 |

总决赛页面按组别下载 Judges Scores。加拿大站的四份分表还用于核验资料库的 BASE 引用。

| 原始分表 | 节目 | 跳跃行 | 其中标记 x | 可单独查表的单跳 |
| --- | ---: | ---: | ---: | ---: |
| [女单自由滑](<https://www.isuresults.com/results/season2627/gpcan2026/FSKWSINGLES-----------FNL-000100--_JudgesDetailsperSkater.pdf>) | 12 | 72 | 35 | 48 |
| [女单短节目](<https://www.isuresults.com/results/season2627/gpcan2026/FSKWSINGLES-----------QUAL000100--_JudgesDetailsperSkater.pdf>) | 12 | 36 | 12 | 23 |
| [男单自由滑](<https://www.isuresults.com/results/season2627/gpcan2026/FSKMSINGLES-----------FNL-000100--_JudgesDetailsperSkater.pdf>) | 12 | 72 | 34 | 46 |
| [男单短节目](<https://www.isuresults.com/results/season2627/gpcan2026/FSKMSINGLES-----------QUAL000100--_JudgesDetailsperSkater.pdf>) | 12 | 36 | 12 | 22 |
| 合计 | 48 | 216 | 93 | 139 |

核验脚本先校验原件的 SHA-256。逐套按对应组别提交动作，去掉裁判给出的 `*` 和 `+REP`，由引擎重新判定。短节目 `+COMBO` 表示已知连跳漏接，只提交一个已完成跳跃并保留动作类型。技术判定如 `!`、`<`、`q` 直接取自原表。加拿大站另用资料库的 2026/27 成年女单自由滑资料包查询同赛季单人滑通用分值表 2786，核对 139 行可单独查表的单跳及来源页码。这 139 行包含在 该站 216 行内。

用 JDK 17 在 `server` 目录执行 `./mvnw -B verify`，Windows 使用 `mvnw.cmd`。数据库测试使用独立 Docker 容器。可通过 `SKATING_BGE_DIR` 指定本地向量模型。PDF 核验另需 Poppler 的 `pdftotext` 和本机启动的隔离开发服务。将上表原件保存至本地后，按下例逐份执行。

```powershell
./scripts/verify-official-protocol.ps1 -BaseUrl http://127.0.0.1:8080 -ProtocolFile ./women-fs.pdf
```

## 2026-11-14 初版记录

2026-11-14。实现位置：[ScoringModels](../server/src/main/java/com/skatingcoach/scoring/ScoringModels.java)、[ScoringService](../server/src/main/java/com/skatingcoach/scoring/ScoringService.java)。产品语义依照 [PRD](PRD.md) 和[架构设计](architecture.md)。

该模块使用 Java 17 与 BigDecimal，提供可重复运行的算术、明确条件检查和预案前缀保护。模块本身不调用 LLM、不估算个人成功率、不生成固定加权排名，也没有内置某个赛季的通用分值或比赛规则。用户资料由上层理解后传入内部契约，用户不需要填写这些结构。

## 已实现的入口

| 方法 | 输入 | 输出 |
| --- | --- | --- |
| `evaluate` | 有序元素、明确规则快照、可选动作范围 | 逐跳/逐行试算、可确定时的总 BV、条件检查 |
| `evaluateRecovery` | 权威实际完成前缀、完整预案、规则、后续可选范围 | 前缀是否保持、冻结数量与评分结果 |
| `compare` | 同一规则下的两个方案与个人可选范围 | 动作、顺序、类型、时间变化，以及可确定时的 BV 差值 |
| `defaultFailureScenario` | 主方案与规则 | 可确定最高 BV 连跳时，产生第一跳完成但后续未接上的假设情景；并列取出场靠前者 |

HTTP 适配由后端框架提供在 `/api/v1/scoring` 下。该包是普通 Java，可单独测试；身份验证、权威规则来源与方案保存不在该包内部实现。

## 计分与时间语义

元素字段为 `id`、`type`、`jumps`、`plannedStartSeconds`。`type` 为 `SINGLE / COMBINATION / SEQUENCE`；`jumps` 是有序动作编码数组。已知动作大小写和 `Eu` 别名可归一化，Euler 采用 `1Eu`；具体分值只从调用者提供的规则快照读取，零分是合法值，不回退到旧赛季默认值。

每行按跳跃分值相加，再应用元素类型系数、适用的后半程系数，最后按规则指定的位数与方式舍入；方案总计累加这些行值。连续跳的系数必须明确提供，不假设所有赛季均为某个固定值。

后半程条件分开表达：

- 时间阈值和是否包含边界，依据计划执行秒数判定。
- 适用元素类型及可选的完整动作组合范围。
- 最后若干元素的资格窗口；该窗口先按方案位置确定，再检查时间。
- 奖励名额上限及按出场先后或倒序分配的顺序。

未知时间不能通过行号推断为后半程。有奖励名额限制时，前一元素资格未知也可能使后续元素是否得到名额不确定；模块传播这种不确定性，不抢先给后一元素认定加成。

## 规则与结果的范围

`RuleSet` 包含 `id/version/sourceReference`、动作分值、后半程规则、连续跳系数、数量和重复条件、舍入方式、覆盖状态与未解决条款。

数量条件以 `CountLimit` 表达：对象缺失表示未知；`unrestricted=true` 明确表示不限制；`maximum` 表达已知上限。缺少规则不会自动解释为无限制。重复限制和必需动作只核对调用者明确提供的内容；没有实现完整 ISU 重复、无效元素、特殊标记或 GOE/PCS 裁判规则。

`Evaluation` 中：

| 字段 | 含义 |
| --- | --- |
| `baseTotal` | 已知原始动作 BV 的合计，缺少任一动作分值时为空 |
| `knownSubtotal` | 在已表达条件下能够进行的逐行试算之和；不能代替完整总 BV |
| `evaluatedTotal` | 全部相关计值、规则覆盖和已知违规后果均可确定时的总 BV；否则为空 |
| `scoreComplete` | 本次是否能够给出确定的总 BV |
| `checksComplete` | 所有提供的检查是否已获得明确结果；不等于方案通过检查 |
| `hasViolations` | 是否违反了已明确的条件 |
| `checks` | 每项检查的 `SATISFIED / VIOLATED / UNKNOWN`、动作行、解释与规则来源 |

存在未解决条款或覆盖未完成时，保留逐行试算，但不会给出确定总 BV。出现超出元素数量或重复上限等问题时，不擅自猜测“多余元素计零”或某个扣分公式；输出 `SCORING_CONSEQUENCE_UNKNOWN`，等待知识/规则模块提供完整解释。

独立单跳、完整连跳和连续跳候选分开检查。取消单跳 3T 不影响已选 `3S+3T`；明确全局排除 3T 才影响所有包含它的未来候选。有序组合不同即为不同候选，选中并不意味着必须使用。

## 失误前缀与比较

预案验证保持已发生前缀的动作行 ID、类型、有序动作和时间。数值相同的 `90.0` 与 `90.00` 视为相同时间。前缀遭到改写时 `prefixPreserved=false`，并且不给确定预案总 BV。

服务端必须从保存的失误情景中读取实际完成前缀，不能让模型通过同时改写请求中的前缀和预案来绕过保护。用户新建或修改实际失误情景是单独的产品操作。已经实际完成的降周动作不再按未来可选列表排除，但仍计入比赛规则与重复检查。

默认失误情景是明确标注的假设，不自动写成真实训练经历。若无法确定连跳的 BV 或规则覆盖，方法返回空结果，由界面说明尚不能自动选定；用户仍可手动指定情景。比较入口只返回变化和可确定的 BV 差值，不把理论分值变化解释为个人收益变化。

## 验证与后续范围

单元测试位于 [ScoringServiceTest](../server/src/test/java/com/skatingcoach/scoring/ScoringServiceTest.java)，使用清楚标注的合成规则 fixture。测试覆盖时间边界、窗口与奖励上限、未知资格传播、组合舍入、单跳与连跳独立选择、全局排除、规则缺失、Euler 零值、别名冲突、未解决条款、冻结实际前缀、默认失误和方案差异。

本轮以 JDK 17 执行 `mvnw -B --no-transfer-progress -Dtest=ScoringServiceTest test`，18 项测试全部通过，失败、错误和跳过均为 0。此结果验证模块的明确契约，不代表真实比赛规则、模型建议或 Android 全链路已完成验收。

生产比赛规则需要知识管理模块从适用赛季及组别的权威来源构建并验证。本模块当前不会把测试 fixture 或仓库旧 SQL 种子自动发布为正式比赛规则。更多规则的执行表达和违规计值策略可在明确来源及案例后逐项扩展。

## 2026-12-13 自由滑重复单跳的规则版本

对成年和青年男女单自由滑，按实际执行次序统计同一名称和计划周数的跳跃。三周或四周跳的前两次均为单跳，且未超重复名额时，第二次标记 `+REP`。连跳或连续跳中有一次合法执行时，第二次不受该单跳折算。两次 2A 不触发本项。短节目仍独立检查重复，原自定义规则沿用自己的系数。

| 带入的合成动作，均在前半程 | 2026/27 第二行 BV | 2025/26 第二行 BV |
| --- | ---: | ---: |
| 3T，3T< | 2.69 | 2.35 |
| 3T<，3T< | 2.69 | 2.35 |
| 3Lz，3Lz | 4.72 | 4.13 |
| 4T，4T | 7.60 | 6.65 |
| 2A，2A | 3.30 | 3.30 |
| 3T，3T+2T | 5.50 | 5.50 |

[2026/27 Rule 612，第 71 页](https://isu-d8g8b4b7ece7aphs.a03.azurefd.net/isudamcontainer/CMS/Corporate-Site/Governance/Isu-Regulations/2026-FS---Pair-Sports-Rules-FINAL-20260513-1778685370-9916.pdf#page=71)规定第二次单跳取 80%。[2026/27 单人滑技术手册](https://isu-d8g8b4b7ece7aphs.a03.azurefd.net/isudamcontainer/CMS/Corporate-Site/Sports-Rules/Figure-Skating-Rules/Handbooks-Single-%26-Pair-Skating/TP-HandbookSingles-26-27-15-July-2026-1784641784-3364.pdf)还说明超额成组时只计首跳并标 `+REP`，该分支随相同赛季系数计算。[2025/26 单人滑技术手册，第 21 页](https://isu-d8g8b4b7ece7aphs.a03.azurefd.net/isudamcontainer/CMS/Corporate-Site/Sports-Rules/Figure-Skating-Rules/Handbooks-Single-%26-Pair-Skating/TP-Handbook-Singles-25-26-FINAL-21-July-2025-update-25-July-1753703999-2708.pdf#page=21)使用 70%。

[Communication 2786](https://isu-d8g8b4b7ece7aphs.a03.azurefd.net/isudamcontainer/CMS/Corporate-Site/Governance/Transparency/ISU-Communications/2786-SinglesPairs-SOV-Update-260602-1780481099-6311.pdf#page=3) 和 [Communication 2707](https://isu-d8g8b4b7ece7aphs.a03.azurefd.net/isudamcontainer/CMS/Corporate-Site/Governance/Transparency/ISU-Communications/2707-ISU-SOV-SinglesPairs-2025-26-25-05-01-1747377995-9986.pdf#page=3)中，12 个三周、四周的单一欠周标记 `<` 分值一致。计分包单独提供这些分值，动作目录仍只列正常跳跃。例中 `3T<` 的 BV 为 3.36。用 20 秒和 60 秒两个明确时点、草稿分界 0，均无后半加成。3.36 × 0.80 = 2.688，3.36 × 0.70 = 2.352，行分按两位小数舍入。此处只验证输入的标记和跳跃 BV，不推断技术判定、GOE、PCS 或整套比赛成绩。

新 2026/27 自由滑包在原资料版本后加 `-rep80-v1`，新 2025/26 自由滑包版本为 `isu-2025-26-comm-2707-rep70-v1`。识别上一版完整快照时，由服务端按原规则 ID 和原版本选择固定参数，返回 `HISTORICAL_RULES`。客户端显示历史提示，重选当前赛季才切换试算口径。打开方案不会回写记录。原先没有保存规则快照的方案无法还原缺失的版本，缺失的历史基准不补造。

服务端回归见 `SeasonRepeatTest`、`RuleProfileAndIsuScoringTest` 和 `KnowledgeMemoryIntegrationTest`。设备回归在原七项之后，用合成数据创建两季及历史方案，从“准备”页打开并核对 `+REP`、2.69、2.35、4.13 与原始存档不变。

### 历史回放还要固定判定顺序

旧引擎会先看完整套允许的成组动作，再判断前面的单跳。旧档 `3S、3S、3S+2T`（20、50、80 秒）的第三次 3S 超额，但旧引擎仍把它当作曾在连跳中出现，因此第二跳为 4.30，整套跳跃 BV 为 9.90。只保留 70% 系数会把旧档错误改成 8.61。

新自由滑规则包记录 `repetitionByExecution=true`，只按已经执行的动作判定。在同一反例中，2026/27 新包第二跳 3.44、合计 9.04，2025/26 新包第二跳 3.01、合计 8.61。两季已知旧版快照仍按旧算法回放，三个结果均提示第三次跳跃违规。兼容旧分值不代表推荐该编排。官方版本的判定方式取自服务端，客户端修改倍率或该标志不会覆盖注册的规则。

带时间的编排里，蓝线只表示计划位置。行分、加成标记及线上的加成数量取自计分结果。断网或时间未定时不根据线的位置补出已获得的加成。全程没有输入时间时才显示位置试算。
