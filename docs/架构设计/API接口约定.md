# 智识有方 API 接口契约（V3.0 核心约定）

> 旧版接口契约，用于对照现有 Java 与 Web 调用。重构目标见[需求与架构设计](../智识有方-需求更新.md)。Flutter 学生端 App 暂停开发。

- 状态：V3.0 集成实现的核心约定，扩展字段、实际路由与响应结构见 openapi.yaml。产品待确认项继续由团队协调。
- 适用范围：F1 注册/登录/入班、F2 材料/版本/关键词、F3 复述/自评/薄弱点，以及管理端必要的班级与掌握情况查询
- API 前缀：/api/v1
- 技术基线：Spring Boot 3.5、Spring Security、JDBC、Flyway、MySQL 8
- 对应数据基线为 V3 时期的 Flyway 迁移，可在对应历史提交查阅。
- 机器可读契约见 [OpenAPI](openapi.yaml)。

> 本文件保留团队 F1–F3 核心业务规则。F3 v0.2 的完整 HTTP 请求和 Dify 部署约定见 [V3 扩展接口](V3扩展接口.md#f3-v02-两段复述与自评)。

## 1. 本期范围与核心规则

### 1.1 本期交件主流程

注册/登录 → 入班 → 创建或读取材料 → 选择材料版本 → 设置/读取关键词 → 提示或挑战复述 → 按知识点逐项自评 → 查看薄弱点。

本期不把自习计时、学习圈子、复杂 AI 代理、PDF/Word 文件解析作为主流程阻塞项。它们可以后续扩展，不得为了赶进度伪造接口或返回模拟成功数据。

### 1.2 术语

| 名称 | 定义 | 对应数据 |
|---|---|---|
| 用户 | 登录系统的学生、教师或管理员 | app_user |
| 班级成员 | 用户在某个班级中的有效身份 | class_membership |
| 材料 | 一份学习资料的逻辑对象 | material |
| 材料版本 | 材料在某一时刻的不可变内容快照 | material_version |
| 知识点 | 某个材料版本需要学习/自评的知识点 | knowledge_point |
| 我的关键词 | 学生为某材料版本设置的个人提示词，不等于知识点 | student_keyword |
| 复述 | 学生针对一个确定材料版本进行的一次表达记录 | recitation |
| 自评 | 学生对一次复述中的某个知识点给出的评价 | self_assessment |
| 薄弱点 | 根据已完成复述的最新自评结果派生的待巩固知识点 | 由 self_assessment 查询计算 |

### 1.3 必须遵守的业务规则

1. 关键词命中只表示文本中出现了关键词，**不代表学生掌握知识**。掌握情况只接受学生按知识点提交的自评；不得用关键词命中率替代自评。
2. 注册请求不得接收或设置 role。公开注册用户固定创建为 STUDENT；TEACHER、ADMIN 由授权管理流程授予。
3. 所有者身份从认证上下文取得。客户端不得通过传入 userId 冒充其他用户操作数据。
4. 每个材料版本是历史快照。创建新版本不得覆盖旧版本正文、知识点、复述或自评。
5. 已有复述关联的材料版本及其知识点集合不得原地删除或改写。需要调整内容或知识点时创建新材料版本。
6. student_keyword 是“用户 + 材料版本”维度的个人数据，不向同班学生或教师公开。
7. HINT 提示模式可逐步展示本人设置的关键词。F3 v0.2 的 CHALLENGE 挑战先独立复述，封存后才可在补充阶段查看本次冻结的本人关键词。旧挑战仍为单段且不展示关键词。
8. 薄弱点只根据已完成复述的自评计算。默认规则：每个用户、每个知识点取最近一次 COMPLETED 复述的自评；结果为 MISSED 或 UNSURE 时列入当前薄弱点，结果为 MASTERED 时从当前薄弱点列表移除，但保留历史自评。
9. 教师端只返回班级范围内的聚合自评状态，不返回学生复述正文、草稿、个人关键词或私人笔记。
10. AUTO 解析失败不得丢弃原材料；必须允许用户转为 MANUAL 手动维护知识点。
11. 材料必须归属一个班级。当前 V1 数据库 material.class_id 为 NOT NULL；即使 visibility 为 OWNER_AND_TEACHERS，也必须传入用户所属班级的 classId。
12. 复述完成前，该材料版本必须至少有一个知识点，并且该版本的每个知识点都提交一项自评。当前 V1 表没有 is_required 字段，因此本期按“该版本全部知识点均需自评”执行。

## 2. 通用协议

### 2.1 请求规范

- 请求与响应使用 UTF-8 JSON；文件上传不属于本期契约。
- JSON 字段统一使用 lowerCamelCase；数据库字段使用 snake_case。
- ID 使用 UUID 字符串，与数据库 CHAR(36) 对应。
- 时间使用 ISO 8601 UTC 格式，例如 2026-11-26T07:30:00Z；客户端按本地时区显示。
- 业务接口除注册、登录、刷新令牌、健康检查外，均要求认证。
- 认证头：Authorization: Bearer <accessToken>。
- 可选请求头：X-Request-Id。若客户端未提供，服务端生成；响应必须回传。
- Content-Type: application/json；Accept: application/json。
- 分页参数：page 从 1 开始，默认 1；size 默认 20，最大 100。分页响应包含 items、page、size、total。

### 2.2 成功响应

所有业务接口统一返回：

    {
      "code": "OK",
      "message": "success",
      "data": {},
      "requestId": "服务端生成或透传的请求标识"
    }

列表接口的 data：

    {
      "items": [],
      "page": 1,
      "size": 20,
      "total": 0
    }

健康检查 GET /health 保留当前简单响应，不强制使用业务响应包装：

    { "status": "ok" }

### 2.3 错误响应

    {
      "code": "VALIDATION_ERROR",
      "message": "请求参数不合法",
      "data": null,
      "details": [
        { "field": "displayName", "reason": "长度必须为 1 至 80 个字符" }
      ],
      "requestId": "请求标识"
    }

| HTTP 状态 | 错误码示例 | 含义 |
|---|---|---|
| 400 | VALIDATION_ERROR | 参数缺失、格式或长度不合法 |
| 401 | UNAUTHENTICATED / INVALID_CREDENTIALS / TOKEN_EXPIRED | 未登录、凭据错误或令牌过期 |
| 403 | FORBIDDEN / CLASS_ACCESS_DENIED | 无权访问资源 |
| 404 | RESOURCE_NOT_FOUND | 资源不存在，或按权限策略隐藏资源存在性 |
| 409 | ACCOUNT_EXISTS / ALREADY_JOINED / REVISION_CONFLICT / VERSION_IN_USE / ASSESSMENT_INCOMPLETE | 唯一性、状态或并发冲突 |
| 422 | BUSINESS_RULE_VIOLATION / NO_KNOWLEDGE_POINTS | 请求格式正确但不满足业务规则 |
| 429 | TOO_MANY_REQUESTS | 登录、入班码等操作触发限流 |
| 500 | INTERNAL_ERROR | 未预期服务端错误 |

错误信息不得包含密码、令牌、班级入班码、SQL、堆栈或内部文件路径。

## 3. 认证与用户（F1）

### 3.1 注册

**POST /auth/register**

请求：

    {
      "account": "student@example.com",
      "displayName": "小明",
      "password": "用户输入的密码"
    }

规则：
- account 是登录标识，最大 254 字符；归一化规则为去除首尾空白并按不区分大小写方式生成 account_norm。account 究竟限定邮箱、手机号还是用户名，由产品负责人确认后在表单与校验中统一。
- displayName 长度 1 至 80。
- password 至少 8 个字符、UTF-8 编码最多 72 字节，只能包含数字、大小写字母和 `! ? - + * / . ^`；新密码不得等于默认密码 `12345678`。服务端会以具体原因返回 400 VALIDATION_ERROR，不能只提示“请求参数不合法”。
- password 不得明文存储；服务端使用 Spring Security PasswordEncoder 哈希。
- 不接受 role、status、userId、passwordHash 等服务端管理字段。
- 注册成功后创建 STUDENT 用户。响应仍返回统一 TokenPair 以兼容既有 API 客户端；学生 Web 不自动登录，注册后撤销本次会话并回到登录页，提示“注册成功，请登录”。

成功 data：user、accessToken、refreshToken、tokenType、expiresIn。

### 3.2 登录

**POST /auth/login**

请求：

    {
      "account": "student@example.com",
      "password": "用户输入的密码"
    }

成功返回 TokenPair 和当前用户基本资料。账号或密码错误统一返回 401 INVALID_CREDENTIALS，不区分账号是否存在；账号已停用且密码正确时返回 401 ACCOUNT_DISABLED，提示“账号已停用，无法登录”，密码错误时仍返回 INVALID_CREDENTIALS，避免泄露账号状态。需要限流，不得记录密码。

### 3.3 刷新令牌

**POST /auth/refresh**

请求：

    { "refreshToken": "刷新令牌" }

成功返回新的 TokenPair。刷新令牌应轮换，旧令牌失效；服务端保存令牌摘要而非明文。建议 access token 有效期 15 分钟、refresh token 有效期 7 天，具体期限由架构负责人确认并配置化。

### 3.4 退出登录

**POST /auth/logout**

需要 Bearer 认证。服务端撤销当前会话的 refresh token；客户端同时清除本地 token。重复退出应安全处理。

### 3.5 当前用户

**GET /users/me**

返回：

    {
      "id": "UUID",
      "account": "student@example.com",
      "displayName": "小明",
      "role": "STUDENT",
      "status": "ACTIVE"
    }

不返回 password_hash、refresh token 摘要或其他认证敏感字段。

## 4. 班级（F1）

### 4.1 使用班级码入班

**POST /classes/join**

请求：

    { "joinCode": "用户输入的班级码" }

规则：
- 仅允许 ACTIVE 学生加入允许加入的班级。
- 服务端对班级码进行校验；数据库仅保存 class_code_hash，不保存明文班级码。
- 入班码不得写入日志、错误响应或分析事件。
- 同一用户重复加入同一班级时按幂等方式返回已有有效成员关系，不重复创建记录。
- 已被停用的成员关系不得由普通入班请求自行恢复。

成功 data：

    {
      "membershipId": "UUID",
      "class": { "id": "UUID", "name": "软件工程一班" },
      "memberRole": "STUDENT",
      "state": "ACTIVE",
      "joinedAt": "2026-11-26T07:30:00Z"
    }

### 4.2 我的班级

**GET /classes/mine**

返回当前用户有效班级成员关系列表。V1 数据结构允许用户属于多个班级；客户端创建材料时必须明确选择 classId。班级成员关系由服务端校验。

## 5. 材料、版本、知识点与关键词（F2）

### 5.1 材料类型与可见性

- sourceType：STUDENT_PERSONAL（学生个人材料）、TEACHER_CLASS（教师班级材料）。
- visibility：OWNER_AND_TEACHERS（仅上传者及所属班级教师可读）、CLASS（所属班级有效成员可读）。
- 学生只能创建 STUDENT_PERSONAL；教师创建 TEACHER_CLASS。角色不匹配返回 403。
- STUDENT_PERSONAL + OWNER_AND_TEACHERS 是默认私密材料。
- 学生个人材料设置为 CLASS 后，同班有效学生可读；不得跨班读取。
- TEACHER_CLASS 材料由所属班级教师管理，班级成员按 CLASS 可见性读取。

### 5.2 创建材料（同时创建首个版本）

**POST /materials**

请求：

    {
      "classId": "UUID",
      "sourceType": "STUDENT_PERSONAL",
      "visibility": "OWNER_AND_TEACHERS",
      "title": "Cache 基本原理",
      "content": "材料正文……",
      "parseMode": "MANUAL"
    }

规则：
- classId 必须是当前用户有效加入或任教的班级。
- 服务端在一个数据库事务中创建 material 和 version_no=1 的 material_version，并设置 current_version_id。
- title 最大 160 字符；content 非空。
- parseMode：MANUAL 或 AUTO。
- V1 暂不定义二进制附件上传接口。不得让客户端自行传入任意 sourceFileKey；文件存储接入后另行增加受控上传流程。

### 5.3 材料列表与详情

**GET /materials?classId={UUID}&sourceType={类型}&page=1&size=20**

只返回当前用户有权读取的材料。列表条目至少包含 id、classId、sourceType、visibility、title、currentVersionId、createdAt、ownerDisplayName。

**GET /materials/{materialId}**

返回材料元数据和当前版本摘要。不得因为客户端知道 UUID 就绕过权限校验。

**PATCH /materials/{materialId}**

本期只允许修改 visibility 等材料级元数据。正文或标题修改必须新建版本，不得覆盖旧版本。

### 5.4 材料版本

**GET /materials/{materialId}/versions**

按 versionNo 倒序返回版本列表。

**POST /materials/{materialId}/versions**

请求：

    {
      "title": "Cache 基本原理（修订版）",
      "content": "修订后的完整正文……",
      "parseMode": "MANUAL"
    }

服务端在事务中分配递增 versionNo，创建不可变版本并更新 material.current_version_id。并发创建时必须保证 versionNo 唯一；冲突应重试或返回 409。

**GET /material-versions/{versionId}**

返回该版本的 title、content、checksum、parseMode、parseStatus、versionNo、createdAt 和知识点摘要。历史复述必须始终关联原 versionId。

### 5.5 知识点

**GET /material-versions/{versionId}/knowledge-points**

返回该版本知识点，按 positionNo 升序。每项包含 id、pointText、positionNo、origin（AUTO/MANUAL）。

**PUT /material-versions/{versionId}/knowledge-points**

整体保存/确认该版本知识点列表：

    {
      "items": [
        { "id": "已有知识点 UUID，可省略", "pointText": "Cache 的作用", "positionNo": 1 },
        { "pointText": "局部性原理", "positionNo": 2 }
      ]
    }

规则：
- 服务端校验所有 id 均属于该 versionId；不接受客户端指定 origin。
- 已有解析建议保留其 AUTO 来源；新建条目标记 MANUAL。
- positionNo 从 1 开始且在同一版本内唯一。
- 当前版本已被任何复述引用后，知识点集合冻结；要修改请新建材料版本，返回 409 VERSION_IN_USE。
- 保存成功后 parseStatus 置为 READY。空列表可保存为 AWAITING_POINTS，但该版本不能开始有效复述或完成复述。

### 5.6 自动解析状态

parseMode：AUTO / MANUAL。

parseStatus：
- AWAITING_POINTS：等待手动添加知识点。
- PROCESSING：自动解析中。
- AWAITING_CONFIRMATION：已生成建议，等待用户确认/编辑。
- READY：知识点已确认，可复述。
- PROCESSING_FAILED：解析失败，材料正文仍保留，可切换 MANUAL。

AUTO 解析必须由服务端执行；客户端不得直接持有模型密钥。当前通过 KnowledgePointParser 接入零外部依赖的本地启发式提取器，依次优先标题/列表、定义等重点句、段落主题句。每条 4–120 字，去重后目标 3–15 条（硬上限 20），不足 3 条时返回实际数量，避免编造或重复补足。成功进入 AWAITING_CONFIRMATION，人工确认前禁止复述；失败提供 MANUAL 兜底。确认时保留既有条目 id 与 AUTO 来源，仍含 AUTO 条目的版本保留 parseMode=AUTO；全手动或空列表转为 MANUAL。

### 5.7 我的关键词（学生私有）

**GET /material-versions/{versionId}/my-keywords**

返回当前用户在该版本设置的关键词列表。该接口只返回本人数据，不返回他人关键词。

**PUT /material-versions/{versionId}/my-keywords**

请求：

    { "terms": ["FIFO", "局部性原理", "缓存命中"] }

规则：
- 这是当前用户对该版本关键词集合的整体替换操作。
- 每项去除首尾空白，长度 1 至 120；去重后保存。
- 空数组表示清空本人关键词。
- 关键词不等于知识点，不作为掌握程度或薄弱点的判断依据。
- HINT 页面按渐进提示规则使用此词表。F3 v0.2 挑战页面只在首轮封存后通过该次复述的 `challenge-keywords` 读取快照。

## 6. 复述、自评与薄弱点（F3）

### 6.1 创建复述草稿

**POST /recitations**

请求：

    {
      "versionId": "UUID",
      "mode": "HINT",
      "flow": "F3_V02",
      "body": ""
    }

`mode` 为 `HINT`（提示模式）或 `CHALLENGE`（挑战模式）。新客户端用 `flow=F3_V02` 启用新版流程。省略 `flow` 时沿用旧单段流程。

规则：
- versionId 必须处于 READY，且至少有一个知识点。
- 复述归属用户从 token 获取。
- 创建时固定 `versionId`、`mode` 和 `flow`。复用客户端 UUID 重试时三者须一致。
- 初始 `state` 和 `stage` 均为 `DRAFT`，`revision` 从 1 开始。

### 6.2 查看和保存复述

**GET /recitations**

返回本人在所选班级的复述摘要。传入 `classId` 时校验该班级权限。未指定时使用当前班级。新版挑战在补充阶段的列表状态仍为 `DRAFT`，可通过详情读取实际阶段。
适用通用历史查询，按更新时间倒序返回最近 250 条。

**GET /recitations/drafts**

返回本人在所选班级尚未完成且未删除的复述摘要，包含首轮、补充和待自评。班级参数和权限规则同通用历史。数据为 `{items, nextCursor}`，每页最多 100 条，按更新时间和 ID 倒序。第一页省略 `cursor`。继续读取时把上页的 `nextCursor` 作为 `cursor` 传回，为 `null` 时结束。无效游标返回 400。打开草稿仍用原详情接口。


**GET /recitations/{recitationId}**

本人可读取复述正文及自评。列表摘要和详情通过 `flow` 识别新版记录。详情用 `stage` 表示 `DRAFT`、`SUPPLEMENT`、`ASSESS` 或 `COMPLETE`，用 `state` 表示 `DRAFT` 或 `COMPLETED`。新版挑战用 `body`、`supplementBody` 分别返回独立段与补充段。

**PATCH /recitations/{recitationId}**

请求：

    {
      "flow": "F3_V02",
      "revision": 1,
      "body": "我对该知识点的解释……"
    }

规则：
- `DRAFT` 阶段用 `body` 保存正文。新版挑战用 `seal-first` 封存独立段并进入 `SUPPLEMENT`，之后仅能保存 `supplementBody`，允许补充为空。
- 新版 `PATCH` 和 `/evaluate` 必须同时提交 `flow=F3_V02` 与当前 `revision`。保存未提交的输入后，使用最新 `revision` 进入 `ASSESS`。进入该阶段时冻结正文，挑战须已封存且两段至少一段有有效文字。
- 保存成功时 `revision` 加 1。版本冲突返回 `409 REVISION_CONFLICT`，客户端保留本地输入，经学生确认后可重新加载服务端内容。
- 新版删除请求带查询参数 `flow=F3_V02`。

### 6.3 按知识点自评

**GET /recitations/{recitationId}/assessments**

新版读写均返回 `{items, revision}`，旧版返回 `{items}`。

**PUT /recitations/{recitationId}/assessments**

请求：

    {
      "revision": 4,
      "items": [
        { "knowledgePointId": "UUID", "result": "MASTERED" },
        { "knowledgePointId": "UUID", "result": "UNSURE" },
        { "knowledgePointId": "UUID", "result": "MISSED" }
      ]
    }

result 只允许：
- MASTERED：我认为已掌握。
- UNSURE：我不确定/仍有疑问。
- MISSED：我未能解释或明显遗漏。

规则：
- 每个 knowledgePointId 必须属于该复述的 versionId。
- 每个知识点只允许一条自评。每次保存整体替换自评集合，允许部分保存。
- 新版仅在 `ASSESS` 阶段可保存，请求需包含当前 `revision`。成功后返回更新后的 `revision`。旧版保存无需传 `revision`。
- 预评和文字对话给出可由学生确认的建议。关键词命中无自评含义。
- 当前 V1 数据模型没有自评文字备注字段；如产品需要备注，应先增加 Flyway 迁移并更新契约，不能让客户端发送后静默丢弃。

### 6.4 完成复述

**POST /recitations/{recitationId}/complete**

新版先保存所有自评，再用保存回执中的 `revision` 提交 `{"revision": 5}`。旧版可省略请求体，并保留旧客户端的 `ratings` 兼容写法。

服务端在单一事务内完成校验。

1. 当前用户是复述所有者，复述状态为 `DRAFT`。新版要求 `ASSESS` 阶段、当前 `revision` 且拒绝 `ratings`。
2. 单段正文须有有效文字，新版挑战须至少有一段有有效文字。
3. 该版本至少有一个知识点。
4. 该版本全部知识点均有且仅有一条有效自评。
5. 所有自评知识点均属于该版本。

校验成功后 state=COMPLETED 并写入 completedAt。重复调用应幂等返回已完成记录。完成后正文、自评及版本关联不可修改。

### 6.5 薄弱点

**GET /weak-points?classId={UUID}&page=1&size=20**

只返回当前用户自己的薄弱点。默认以最近一次已完成复述的自评为准：
- 最新结果 MISSED 或 UNSURE：列入当前薄弱点。
- 最新结果 MASTERED：从当前薄弱点列表移除。
- 旧记录始终保留，可在知识点历史中查看。

返回项至少包含 knowledgePointId、pointText、materialId、materialTitle、versionId、latestResult、lastAssessedAt、lastRecitationId。

薄弱点结果不能由关键词命中率、文本相似度或 AI 单独决定。

## 7. 管理端接口（admin-web）

管理端只消费服务端 API，不直连数据库。

| 方法与路径 | 权限 | 用途 |
|---|---|---|
| GET /admin/classes | TEACHER、ADMIN | 当前教师任教班级或管理员可管理班级 |
| GET /admin/classes/{classId}/members | 该班教师、ADMIN | 班级成员列表 |
| GET /admin/classes/{classId}/materials | 该班教师、ADMIN | 班级材料管理列表 |
| GET /admin/classes/{classId}/knowledge-point-progress?versionId=UUID | 该班教师、ADMIN | 指定版本知识点自评聚合 |

掌握情况聚合只返回知识点文本及 MASTERED/MISSED/UNSURE 人数、已评人数等统计，不返回学生复述正文、草稿、关键词、私人笔记。管理员也不因 ADMIN 角色自动获得读取学生私人学习正文的权限。

教师必须具有目标班级 ACTIVE 的 TEACHER 成员关系；ADMIN 可管理班级元数据。任何 classId 都必须在服务端重新校验，不能只依赖前端隐藏菜单。

## 8. F3 AI 建议

新版本人在 `ASSESS` 阶段可以提交当前 `revision`，调用 `/recitations/{recitationId}/preassessment` 生成逐点建议，或调用同一记录的 `/assessment-chat` 询问理由、明确指定改档或请求重新判读。AI 响应供学生查看、采纳或撤销。只有学生提交的自评可写入记录，完成后才计入薄弱点。

历史记录继续使用 `POST /recitations/{recitationId}/agent` 或 `POST /ai/recitations/{id}` 请求旧版建议。新版记录调用这两个旧入口时返回冲突。模型密钥仅由服务端读取，配置和失败响应见 [V3 扩展接口](V3扩展接口.md#dify-工作流与部署)。

## 9. 权限矩阵

| 操作 | 学生本人 | 同班其他学生 | 所属班教师 | 管理员 |
|---|---|---|---|---|
| 读取本人私有材料 | 是 | 否 | 是 | 默认否 |
| 读取班级可见材料 | 是 | 是 | 是 | 按管理职责 |
| 修改本人材料/版本 | 是 | 否 | 否 | 不直接改正文 |
| 读取本人关键词 | 是 | 否 | 否 | 否 |
| 读取本人复述正文/草稿 | 是 | 否 | 否 | 默认否 |
| 读取本人自评 | 是 | 否 | 否 | 默认否 |
| 查看班级自评聚合 | 否 | 否 | 是 | 是 |
| 管理班级成员 | 否 | 否 | 按授权 | 是 |

权限必须在服务端实现。对不允许访问的资源，可按安全策略统一返回 404 或 403，但不得泄露资源正文或存在性。

## 10. 数据一致性与事务要求

1. 创建材料和首个版本必须同事务提交。
2. 创建新版本、分配 versionNo、更新 currentVersionId 必须同事务提交。
3. material.current_version_id 必须指向同一 material 的版本；V1 外键不能单独保证这一点，服务端必须校验。
4. knowledge_point.version_id 必须与复述 version_id 一致；self_assessment 写入前必须校验。
5. 复述完成和全部自评校验必须同事务提交，避免“已完成但缺少自评”。
6. 关键词整体替换必须事务化；数据库唯一约束作为最后防线。
7. 并发保存草稿必须使用 revision 乐观锁。
8. 已发布的 Flyway 迁移只新增不修改。V1 已共享后，任何字段或索引变更通过 V2、V3 等新迁移完成。
9. 数据库时间使用 UTC 存储/转换策略，API 统一 UTC ISO 8601；当前连接串中的 Asia/Shanghai 时区配置需要与团队统一后再部署。

## 11. 待产品/架构确认项

以下项目是本契约的显式决策点，必须在正式编码前由对应负责人确认：

| 决策 | 当前建议 | 确认人 |
|---|---|---|
| account 类型 | 统一登录标识，邮箱/手机号/用户名由产品确定 | 刘名芝 |
| 一个学生能否加入多个班级 | V1 数据结构允许多个；材料请求显式传 classId | 卢跃钧、刘名芝 |
| Token 方案与期限 | Bearer access token + 可轮换 refresh token；建议 15 分钟/7 天 | 卢跃钧、李泽文 |
| 知识点完成门槛 | 当前版本全部知识点均须自评 | 刘名芝、卢跃钧 |
| 薄弱点算法 | 最近一次已完成复述自评为 MISSED/UNSURE | 刘名芝 |
| AUTO 解析 | 本地启发式提取后人工确认，失败允许 MANUAL 完成流程 | 戚景塬、卢跃钧 |
| Agent 行为与数据留存 | 可选增强，不得替代自评；是否保存对话需另行确认 | 刘名芝、戚景塬 |
| 教师查看范围 | 只看班级聚合状态，不看学生复述正文/草稿/个人关键词 | 刘名芝、卢跃钧 |

## 12. 联调验收主流程

测试人员必须在正式仓库实际执行并记录：

1. 学生注册，确认服务端角色固定为 STUDENT。
2. 学生登录，获取 token，查询 /users/me。
3. 使用有效班级码入班；重复入班不生成重复成员关系。
4. 创建材料和首个版本，验证 classId、sourceType、visibility。
5. 创建第二个版本，确认旧版本正文、知识点及历史复述不变。
6. 设置本人关键词；切换账号确认其他学生无法读取。
7. HINT 模式逐步显示提示。新版挑战在封存前无关键词和 AI 提示，封存后可请求关键词快照。
8. 创建复述草稿、保存正文、刷新后恢复。
9. 按该版本每个知识点提交 MASTERED/MISSED/UNSURE 自评。
10. 未完成全部自评时完成接口必须拒绝；完成后状态变为 COMPLETED。
11. 查询薄弱点，验证只由最新已完成复述自评产生；关键词命中不能直接消除薄弱点。
12. 用同班其他学生、外班学生、教师、管理员分别测试资源权限。
13. 教师只看到班级聚合状态，不得读取学生正文、草稿或关键词。
14. AUTO 解析失败后，材料正文仍可读取并能切换 MANUAL。

每条测试记录必须包含 Commit SHA、环境、执行命令/步骤、实际结果和证据位置。未执行的用例标记“未测试”，不得写“通过”。

## 班级成员管理补充（2026-12-10）

- `GET /admin/classes/{classId}/member-candidates?q=`：仅启用班级，按昵称或账号搜索未入班候选，最多100项。超管返回教师和学生；教师仅能查询本人所管班级的学生候选。返回必要的 `id/account/displayName/role/isMember`，不返回私人学习数据。
- `POST /admin/classes/{classId}/members/batch`：`{action: ADD|REMOVE, userIds, reason?}`。超管可调整教师和学生；教师只可调整本人所管启用班级的学生。禁用班级禁止新增或移出成员，超管仅可查看和恢复；移出不删除账号、其他班级关系或历史学习记录。移出候选取本班 `members`，不使用有100项上限的加入候选列表。
- Excel账号导入、批量加人及账号分班在服务端锁定班级并检查新增目标为 `ACTIVE`；导入失败行不能残留半成品账号。
- 超管可以查看未删除的禁用班级详情并恢复；禁用班级对教师、学生完全隐藏且不可访问，班级成员和业务数据冻结，新学习活动要求班级启用，不因只读详情权限放宽而获得写权限。
- 入班码更新：超管传 `joinCode` 自定义，留空时由客户端传 `resetJoinCode:true` 随机生成；普通教师保留所管启用班级的随机重置权限，但不能自定义。旧码即时失效，现有成员关系保留。

## 个人及班级 AI 设置与复述来源

登录学生经 `GET /ai/settings` 查看可用状态、已保存的协议、服务地址、模型和预设。个人设置只作用于当前认证学生。`configured` 表示已有可解密的模型 Key，`storageReady` 表示主密钥可用，`workflowReady` 表示已配置 Dify 应用凭据。响应省略密钥。

`PUT /ai/settings` 带 `protocol`、`endpoint`、`model` 和可选 `apiKey`。协议为 `OPENAI_CHAT_COMPLETIONS` 或 `ANTHROPIC_MESSAGES`。空 Key 仅可保留相同目的地的已保存 Key，或在两个 DeepSeek 官方预设间切换。首次保存或切换其他服务需要新 Key。`DELETE /ai/settings` 清空配置，`POST /ai/settings/test` 用已保存配置测试连接，返回 `{available: boolean}`。保存和删除返回同 GET 的安全状态。可信 HTTPS 可直接 PUT，课程同源 HTTP 使用下述传输封装。

`GET /ai` 不带记录 ID 时，仍返回个人连接和 Dify 共同决定的可用状态。部署见 [学生个人 AI、班级共享与 Dify](../server/学生个人AI与Dify.md)。

管理 Web 的 `/admin/classes/{classId}/ai/settings` 用 GET、PUT、PATCH 和 DELETE 管理本班设置。PATCH 只接收 `{"enabled":false}`，保存时明确提供 enabled。提供人和班级访问权由服务器判断。管理响应可见已保存、已开启、可用及可保留 Key 的状态，没有学生正文或任何密钥。

两个设置路径的 `/transport` 子路由先 POST 获取一次性公钥，再 PUT `{"envelope":"..."}` 提交 JWE Compact。保护头为 RSA-OAEP-256、A256GCM 和 kid。HTTP 不接受普通 PUT 的凭据。存储缺配置时 503，无法验证封装时 400，挑战过期、用过或目标改变时 409 并显式重试。正常 HTTPS 普通 PUT 仍可使用。详细结构见 [OpenAPI](openapi.yaml)。

有实际复述记录时，`GET /ai?recitationId=` 返回 PERSONAL、CLASS 或 NONE。班级来源同时显示官方提供商，启用时返回短期 classConsent。学生确认后，将回执随旧建议、新版预评或改评 POST 提交。记录、来源或共享变化时返回 refreshAiSource，再读取并确认。来源由实际材料班级和有效成员身份决定。存在个人设置即优先，调用失败也不会改用班级。无可用结果时可手评。
