# Java 计分模块首版实现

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
