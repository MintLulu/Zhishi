# F3 迭代三：课程备考对话、AI 掌握评估与复述优化（规格）

> 负责人：F3（复述与评估）。依据 `docs/迭代三.md` §3、§4.2。本文只描述 F3 新增与改动部分，不改知识库（F2）等其他模块的数据结构。

## 1. 需求

| 编号 | 需求 | 验收要点 |
|---|---|---|
| R1 课程范围 | 学生在「知识复述 → 课程备考」选择知识库课程，系统列出本人可访问的材料与知识点数 | 不可访问/已删除材料不计入；没有知识点时不能开始 |
| R2 快照 | 开始时记录课程、材料、版本、知识点 ID 与文字快照 | 之后材料改版不影响进行中的会话；同一知识点（同 ID）只出现一次；不同材料中**逐字相同**的知识点合并成一题，但保留全部来源；不按“相似标题”合并 |
| R3 对话流程 | AI 每次只问一个知识点；学生可作答、追问澄清、要提示、跳过、结束 | 问题/回答/顺序/时间/状态/所属知识点落库；知识点/材料来源通过 `pointSeq` 关联，会话级 AI 来源记录在 `exam_session.ai_source`；刷新后可续；同一 `requestId` 重发不产生重复消息 |
| R4 状态 | 进行中 `IN_PROGRESS` / 已结束 `ENDED` / 待核对 `EVALUATING`（AI 建议已出，或 AI 不可用时转手动待核对）/ 已完成 `COMPLETED` / 失败可重试 `FAILED` | AI 未配置或本轮无任何可用评估结果时，课程备考仍进入 `EVALUATING` 并提示手动评定，不置 `FAILED`；AI 调用部分/全部失败且需要重试时置 `FAILED`；页面显示当前状态与本次 AI 来源 |
| R5 AI 掌握评估 | 对每个 `ANSWERED`/`SKIPPED` 知识点给出 `MASTERED/UNSURE/MISSED` + 简短理由 + 置信度（HIGH/MEDIUM/LOW）+ 关联的对话轮次 | 证据不足一律 `UNSURE`；跳过的确定性建议为 `MISSED`（系统规则，不冒充 AI 输出）；`ASKED` 未作答就提前结束不参与评估；不给整体总分 |
| R6 学生修正与确认 | 学生可逐点改判，看到“AI 建议 → 最终结果”；确认一次只生成一份最终评估、一次复习排期 | 只有确认后的最终结果进入薄弱点、复习计划、报告；重复确认幂等 |
| R7 无 AI 可用 | 未配置或调用失败时，用内置模板出题/提示，评估由学生手动完成 | 不中断流程 |
| R8 复述优化（单材料） | 复述记录展示每个知识点“AI 建议 → 最终自评”的前后对比、理由；记录带明确模式字段 | 旧 HINT/CHALLENGE 记录照常可读 |
| R9 删除 | 学生可删除备考会话（软删除） | 已确认的复习排期保留，记录不再出现在列表 |
| R10 自动触发与默认建议 | 复述完成或课程备考结束后自动启动 AI 评估，不再要求手动点评估按钮；AI 建议默认作为各知识点的当前结果，学生可逐点修改后再确认 | 单材料页面加载/进入 `ASSESS` 且尚无有效逐点评级结果（无 `preassessment`，或已保存结果中 0 条有效逐点评级、仅有评语/反馈）时自动请求一次 `preassessment`；课程备考页面加载/进入 `ENDED`、存在可评估点（`ANSWERED`/`SKIPPED`）、尚无逐点评估结果且状态不是 `FAILED` 时自动请求一次 `evaluate`；同一页面加载或同一次状态进入最多自动调用一次，已有有效结果或 `FAILED` 不自动重跑，保留手动重试按钮；课程备考默认来源由服务端按 `ai-source` 解析：有可用授权来源（个人默认或已同意的班级来源）才调用外部 AI，无可用来源/缺少班级同意时服务端不得外发任何 AI 请求，但仍将有待评估点的会话置为 `EVALUATING` 并给出手动评定提示；单材料无可用授权来源时不自动外发；默认建议只填充尚无学生选择且本轮未被学生编辑的知识点，绝不覆盖学生已手选；页面加载读取到已保存的有效逐点评级时同样按此规则回填默认选择且不重新调用 AI；无 AI/失败时仍可手选 |
| R11 单材料遗漏补齐 | 单材料复述（`HINT`/`CHALLENGE`）的 AI 预评成功产出至少一条通过服务端校验的逐点评级建议后，版本内没有有效 AI 评级的知识点自动补为 `MISSED`（遗漏） | 仅当本次预评至少有 1 条有效逐点评级建议时补齐；0 条有效逐点评级时一律不补齐（评语/反馈是否存在不影响）；补齐项使用 `source=NOT_FOUND`、`quote=""`，理由写成“复述中未涉及该知识点，默认记为遗漏”之类；补齐项与 AI 建议一并持久化到 `preassessment`，刷新后仍返回并可作默认选择；理由中不声称是 AI 判读结果（按用户决定不增加独立来源字段/界面区分）；等第可修改；AI 完全不可用或无有效逐点评级时维持 R7 的手动路径，不伪造 AI 结果 |
| R12 课程备考规则 | 课程备考保留作答、追问、提示、跳过和提前结束，不设“必须掌握才能继续”的硬门槛 | 只评估 `ANSWERED`/`SKIPPED` 的知识点；`PENDING`/`ASKED` 的未问知识点不评估、不写入建议或最终结果；若结束时可评估点为 0，不自动调用评估接口，会话保持 `ENDED` 并提示“本次没有可评估知识点”，可删除记录 |

## 2. 接口（均需登录，身份取自上下文，只能访问本人会话）

| 方法与路径 | 说明 |
|---|---|
| `GET /api/v1/exam-sessions/scope?courseId=` | 预览课程范围：材料列表（标题、章节、版本、知识点数、是否可用）、去重后知识点数、是否被截断 |
| `GET /api/v1/exam-sessions?courseId=` | 历史会话列表（不含已删除） |
| `POST /api/v1/exam-sessions` `{courseId, requestId}` | 新建会话并生成第一题；同一 `requestId` 返回同一会话 |
| `GET /api/v1/exam-sessions/{id}` | 会话详情：状态、版本号、知识点（未问到的不返回原文）、评估结果 |
| `GET /api/v1/exam-sessions/{id}/messages?after=&limit=` | 分页读取对话 |
| `GET /api/v1/exam-sessions/{id}/ai-source` | 可用 AI 来源（个人 / 班级，沿用复述的授权票据机制） |
| `POST /api/v1/exam-sessions/{id}/turns` `{requestId, action, content, source…}` | `action`：`ANSWER` 作答、`CLARIFY` 追问、`HINT` 要提示、`SKIP` 跳过；返回新增消息与会话 |
| `POST /api/v1/exam-sessions/{id}/end` | 提前结束（未问到的知识点不参与评估） |
| `POST /api/v1/exam-sessions/{id}/evaluate` `{source…}` | 触发 AI 评估（每批 ≤8 个知识点）；失败置 `FAILED`，可重试或手动评定 |
| `PUT /api/v1/exam-sessions/{id}/assessment` `{revision, items:[{seq,result}]}` | 保存学生修正（草稿） |
| `POST /api/v1/exam-sessions/{id}/confirm` `{revision, items}` | 确认最终评估，写入自评与复习排期 |
| `DELETE /api/v1/exam-sessions/{id}` | 软删除 |

错误沿用现有 `{code,message}` 格式：404 不存在/无权、409 版本冲突或状态不符、422 业务规则（如无知识点、评估不完整）。

### 关键判定例子

- **单材料遗漏补齐**：版本有 10 个知识点 A–J，学生复述涉及 A–H，AI 对 A–H 给出 8 条有效评级，I、J 没有有效评级。服务端返回 10 条建议，其中 I、J 为 `MISSED`、`source=NOT_FOUND`、`quote=""`、理由为默认遗漏，并与 AI 建议一并保存；刷新详情仍返回这 10 条。前端默认选中这 10 条；若预评返回前学生已手动把 J 选为 `UNSURE`，则保留 `UNSURE` 不覆盖。学生最后确认时以当前选择（如 J=`UNSURE`）为准。若 AI 返回 0 条通过校验的逐点评级（即使有评语/反馈），不补齐任何点，仍由学生手动评级。
- **课程备考只评已问**：课程有 5 个知识点，学生作答 1、2，跳过 3，系统展示第 4 题（`ASKED`）后学生结束备考；4、5 未作答。进入 `ENDED` 后自动评估，只有 1、2、3 有建议（3 为跳过→确定性 `MISSED`），4 的 `ASKED` 与 5 的 `PENDING` 的 `aiResult`/`finalResult` 保持空；学生修改后确认只写入 1、2、3，4、5 不进入复习计划。
- **自动触发不重复**：页面加载或进入 `ASSESS`/`ENDED` 时自动调用一次；单材料已有至少 1 条已保存有效逐点评级、课程备考已有逐点评估结果，或处于 `FAILED` 时，不自动重跑，用户可手动点击重试。仅有评语/反馈而无逐点评级的已保存单材料结果不算有效结果，刷新时可自动再请求一次。自动调用失败只提示，不阻塞手动评级与确认。
- **无 AI 可用 / 无可评估点**：课程备考有已作答点但无可用授权来源时，自动调用 `evaluate` 仍将状态置为 `EVALUATING` 并提示手动评定，服务端不发起任何外部 AI 请求；结束时会话没有任何 `ANSWERED`/`SKIPPED` 点时，不自动调用 `evaluate`，保持 `ENDED`，提示无评估内容，可删除。

## 3. 数据流

```
知识库课程 library_courses → library_chapters → library_materials → material(可访问) → material_version(current) → knowledge_point
        │  开始会话：按章节/材料/知识点既有顺序取数 → 去重（同 ID / 逐字相同文本合并，保留来源）→ 截断前 80 点（truncated=true 时按该稳定顺序）
        ▼
exam_session（课程标题快照、状态、revision）
exam_session_point（序号、知识点文字/材料标题快照、来源 JSON、问答状态、AI 建议/理由/置信度/证据轮次、最终结果）
        │  每轮：取当前知识点 + 该点所在版本正文中定位的 ≤1500 字片段 + 本点最近 8 条对话 → EXAM_TURN
        ▼
exam_message（序号、角色 TUTOR/STUDENT/SYSTEM、类型、知识点序号、内容、是否 AI 生成、requestId 唯一）
        │  结束 → EXAM_EVAL（每批 ≤8 点，只带本点片段 ≤1200 字和本点对话）→ 服务端逐项校验
        ▼
学生核对/修正 → 确认：按材料版本各建一条 recitation(mode='EXAM', exam_session_id) + self_assessment + Reviews.apply
        → 现有薄弱点、复习计划、成长报告直接复用
```

- 材料全文只在服务端截取片段放进模型请求，不写日志、不回传前端。
- 迁移 `V13__exam_sessions.sql`：新建三张表；`recitation` 增加 `exam_session_id` 并放宽 `mode` 约束为 `HINT/CHALLENGE/EXAM`。普通复述列表、草稿列表排除 `EXAM` 记录。
- Dify 工作流新增两个操作 `EXAM_TURN`（输出 `{"message"}`）与 `EXAM_EVAL`（输出 `{"items":[{seq,result,reason,confidence,evidence}]}`），服务端再次校验；Dify 应用需按 `deploy/dify/byok-assessment-workflow.yml` 重新导入后才会启用 AI，未导入时自动走 R7。

## 4. 不做 / 后续

- 课程内按章节挑选部分范围（迭代三文档要求先做整课）。2026-12-18 组内反馈称该能力已完成，但截至 `dev` `627234a` 的 `ExamSessions.java` 只接收 `courseId`、`ExamPrep.vue` 仅展示整课材料清单，全部本地/远端分支也未检出部分范围入口或测试；证据补齐前仍按首期整课模式交付并保留为后续项，待反馈方提供分支/PR/测试后更新本节、接口契约与需求追踪表。
- 流式输出、语音作答。
