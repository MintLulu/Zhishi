# 智识有方 V3.0

智识有方以材料版本、复述、逐知识点自评和薄弱点巩固为学习主线。Flutter Android 学生端、Vue 学生 Web 和 Vue 管理 Web 共用 Spring Boot 服务及 `/api/v1` 契约，权限、事务与学习规则由服务端执行。

## 项目结构

| 目录 | 内容 |
| --- | --- |
| `server/` | Java 25、Spring Boot 3.5、Spring Security、JDBC、Flyway、MySQL 8 |
| `student-app/` | Flutter Android 学生端，认证、入班、材料版本、关键词、复述、自评与薄弱点 |
| `student-web/` | Vue 3、TypeScript、Vite 学生 Web，包含全部 Web 学习工作台 |
| `admin-web/` | Vue 管理端，班级成员、材料、掌握情况、任务、公告、内容审核及审计 |
| `packages/web-api/` | 两个 Web 共享的请求、认证、错误、类型入口及环境无关课件解析核心 |
| `scripts/` | 契约、业务回归、迁移及负载验证 |
| `deploy/` | 两个 Web、服务端的镜像构建及 Nginx 代理 |
| `docs/` | 接口、架构、团队规范和运行文档 |

学生 Web 支持材料学习、历史版本、提示与挑战复述、自评、薄弱点、复习日程与成长轨迹、私人知识库、学习报告、学习计划、专注计时、班级圈子、通知及图片。AI 建议由服务端按配置启用，不参与自动写入自评。材料选择 AUTO 后由本地启发式提取器生成知识点建议，人工确认后开放复述；解析失败时可手动补齐。

课件导入支持 TXT、MD、PDF、DOCX 和 PPTX，解析在浏览器内完成，保存时发送提取出的文字。文本文件最大 1 MiB，PDF/Office 最大 20 MiB；ZIP 条目与声明、实际解压量均有限制。PDF 最多读取 80 页，正文超过 16,000 字符会沿附近段落或句子边界截断并提示。扫描 PDF 需先做 OCR，旧版 DOC/PPT 需另存为新格式或 PDF。

PDF/Office 仅在手动知识点为空时自动选择 AUTO；TXT/MD 保留当前提取方式。PDF/ZIP 库与本地 Worker 按需加载。新增依赖仅安装在两个 Web 内，各自执行 npm ci；核心不依赖应用的 node_modules。解析回归可运行 node scripts/test-courseware-parser.mjs。

## 环境与本地启动

需要 JDK 25、Maven 3.9+、MySQL 8.0、Node.js 22.13+ 和 npm。Android 需 Flutter stable、Android SDK、接受 SDK 许可证及可用设备。Windows 上 Android 工程和 Flutter SDK 使用纯英文路径，详见 `student-app/README.md`。

1. 复制 `.env.example` 为本地 `.env`，填写数据库口令。运行 `docker compose up -d mysql` 启动开发 MySQL，默认只监听本机 `127.0.0.1:3306`。
2. 将 `DB_URL`、`DB_USER`、`DB_PASSWORD` 等变量加载到服务端进程环境。Maven 直接启动不会自动读取根目录 `.env`。执行 `mvn -f server/pom.xml verify`，再执行 `mvn -f server/pom.xml spring-boot:run`。
3. 分别执行 `npm --prefix student-web ci`、`npm --prefix admin-web ci` 安装依赖。运行 `npm --prefix student-web run dev` 和 `npm --prefix admin-web run dev`。学生入口为 `http://127.0.0.1:5173`，管理入口为 `http://127.0.0.1:5174/admin/`。
4. 在 `student-app/` 执行 `flutter pub get`、`flutter analyze`、`flutter test`。模拟器使用 `flutter run --dart-define=ZHISHI_API_BASE_URL=http://10.0.2.2:8080/api/v1`。真机配置可达的 API 地址。
5. 新数据库需有可加入班级及管理账号。仅在隔离演示环境显式配置 `DEMO_JOIN_CODE`、`DEMO_ADMIN_ACCOUNT` 和 `DEMO_ADMIN_PASSWORD` 创建演示数据。

Flyway 启动时校验原有历史并应用新迁移。V1/V2 保持团队原始内容，V3 起延续增量迁移。对现有库升级前先备份并验证恢复，旧 V3 数据导入须另行授权。

## 构建、测试和部署

- 服务端构建及单测用 `mvn -f server/pom.xml verify`。
- 两个 Web 分别用 `npm --prefix student-web run build` 和 `npm --prefix admin-web run build`，包含 TypeScript 检查。
- API 测试用 `node scripts/test-integration.mjs` 和 `node scripts/test-regression.mjs`。仅对隔离库运行，测试创建虚构账号和学习记录。
- 浏览器测试在 `student-web/` 运行 `npm run test:e2e`，需先提供测试账号、班级和服务端地址。测试配置同时启动两个开发 Web 服务。
- CI 构建服务端和两个 Web，并用临时 MySQL 服务运行真实 HTTP 与 Chrome 浏览器回归。
- 同源部署执行 `docker compose -f compose.release.yml up --build -d`，学生页面位于 `/`，管理页面位于 `/admin/`，API 位于 `/api/v1`。

完整环境变量、验证方法及生产部署说明见 [V3 集成运行](docs/V3集成运行.md)。机器可读接口见 [OpenAPI](docs/架构设计/openapi.yaml)，核心约定见 [API 接口约定](docs/架构设计/API接口约定.md)，开发职责与规范见 [团队开发规范](docs/开发规范.md)。


## Git 与 GitHub 协作

### 分支与合并方向

| 分支 | 用途 | 合并流程 |
| --- | --- | --- |
| `main` | 可发布、可演示的稳定版本 | 常规发布走 `dev → main`；紧急修复走 `hotfix/* → main` |
| `dev` | 日常开发的集成分支 | 接收功能、普通缺陷修复和热修复回流 |
| `feature/*` | 新功能 | 从最新 `dev` 创建，通过 PR 合回 `dev` |
| `bugfix/*` | 普通缺陷修复 | 从最新 `dev` 创建，通过 PR 合回 `dev` |
| `hotfix/*` | 已发布版本的紧急修复 | 从 `main` 创建，通过 PR 合回 `main`，再将等价修复回流 `dev` |

分支名使用小写英文和连字符，可带 Issue 编号，例如 `feature/42-material-upload`。短期分支从最新远端 dev 创建。开发期间同步 dev；冲突解决后重跑相关测试，不强推覆盖他人提交。

### PR、评审与发布

- 不直接推送 `main` 或 `dev`。两条分支应设置保护，要求通过 PR 合并，并禁止删除和强制推送。
- 合入 `dev`：开发者自查差异、运行受影响模块构建与测试并确认 CI 通过；涉及权限、API 契约或数据库迁移时邀请架构负责人/开发主管评审。
- 合入 `main`：发布和热修复 PR 至少一位非作者成员批准；产品与测试确认验收范围和回归结果。
- PR 关联 Issue/TAPD 用户故事，写明目的、验证命令与真实结果、配置/迁移影响、风险；界面改动附截图。
- 提交格式：`type(scope): action`，如 `feat(server): add material upload API`、`fix(student-app): handle expired token`。
- 短期功能和缺陷 PR 默认 Squash and merge；发布 PR 可保留合并提交。合并后删除短期分支，不删除 main/dev。
- 已共享的 Flyway 迁移只新增、不回改。版本发布在 main 打标签并记录功能、修复、已知问题及数据库升级说明。

### .gitignore 与敏感信息

不提交本机环境配置、构建产物、依赖缓存、日志、IDE 私有配置、数据库备份或签名密钥。保留脱敏的 `.env.example`、依赖锁文件、源码和测试。新增工具或模块时，同一 PR 补充对应忽略规则。

提交前检查 `git status --short`、`git diff --cached` 和 `git check-ignore -v -- <path>`。若密钥误入 Git 历史，立即撤销/轮换并通知维护者；删除文件或更新 .gitignore 不能消除历史泄露。


## 学生个人 AI 连接

学生在 Web 的「个人中心 → 账号设置 → AI 连接」或 Flutter 首页的「AI 连接设置」保存自己的 API Key。支持 OpenAI Chat Completions、Anthropic Messages 和两个 DeepSeek 官方预设。个人设置按账号加密保存，Dify Cloud 负责业务编排。未配置或调用失败时可继续手评。

提供商设置、Workflow 导入与发布、HTTPS 和主密钥要求见 [学生个人 AI 与 Dify 部署](docs/server/学生个人AI与Dify.md)。
