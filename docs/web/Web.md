# Web 本机运行

> 开发入口与课件导入可参考本页。以下后端初始化和演示填充流程对应旧库，重构后的联调以[开发指导手册](../开发指导手册.md)为准。

## 一键启动（推荐）

先安装 JDK 25、Maven 3.9.x、MySQL 8 和 Node.js 22.13+，并启动 MySQL。首次使用先按下文后端手册创建数据库与用户，在仓库根目录复制 `.env.example` 为 `.env`，填写与本机一致的 `DB_URL`、`DB_USER`、`DB_PASSWORD`。如需初始化演示班级和管理员，同时填写 `DEMO_JOIN_CODE`、`DEMO_ADMIN_ACCOUNT`、`DEMO_ADMIN_PASSWORD`。

Windows 直接双击根目录 `start-local.bat`；其他平台或终端中运行 `node scripts/dev.mjs`。启动器自动加载根目录 `.env`（已设置的外部环境变量优先），仅在依赖缺失或锁文件变化时顺序执行两端 `npm ci`，随后统一启动后端和两个 Web。MySQL 需要自行运行，启动器不安装系统环境或创建数据库。

`node scripts/dev.mjs --check` 只读检查配置、命令和依赖指纹，无需数据库，不安装依赖、不检查端口、不启动服务。`node scripts/dev.mjs --open` 在三个服务就绪后自动打开浏览器。后端 `PORT` 默认 8080，学生端 5173，管理端 5174；修改后端端口时启动器会同步开发代理（显式 `API_PROXY_TARGET` 优先）。正常启动遇端口冲突会退出，后端就绪等待上限为 180 秒。

首次安装需要联网下载依赖。保持启动窗口打开，按 `Ctrl+C` 统一停止本次启动的进程树；不要直接关闭窗口。`.env` 和依赖指纹均不提交 Git，启动日志会隐藏已配置的密码与密钥。`node scripts/test-dev-launcher.mjs` 可运行无需 MySQL 的启动器自测。


学生端 `student-web` 与管理端 `admin-web` 是 Vue 3 + TypeScript + Vite 项目，共用 `packages/web-api`。以下命令使用 **PowerShell**，每个代码块默认从仓库根目录执行；先按 [Server.md](../server/Server.md) 启动本机后端。

使用 Node.js **22.13.0 或更高版本**与随附 npm；锁文件中的 `pdfjs-dist@6.5.438` 声明 Node engines 为 `>=22.13.0 || >=24`，不要只按 Vite 的较低要求选 Node。

## 安装与启动

在第一个 PowerShell 终端启动学生端：

```powershell
cd student-web
npm ci
npm run dev
```

访问 <http://127.0.0.1:5173/>。在另一个从仓库根目录打开的 PowerShell 终端启动管理端：

```powershell
cd admin-web
npm ci
npm run dev
```

访问 <http://127.0.0.1:5174/admin/>。端口使用 strictPort，若被占用会报错而不会悄悄换端口；`Ctrl+C` 停止对应进程。

两端开发代理默认把 `/api` 转发到 `http://127.0.0.1:8080`。实际配置键是 **`API_PROXY_TARGET`**，不是 `VITE_API_PROXY_TARGET`；两份 `vite.config.ts` 均调用 `loadEnv(mode, '.', '')`。需要更换后端时，在对应应用目录的 `.env.local` 写入下例并重启 Vite：

```dotenv
API_PROXY_TARGET=http://127.0.0.1:18080
```

也可在 `npm run dev` 前设置 `$env:API_PROXY_TARGET = 'http://127.0.0.1:18080'`。此变量只控制开发服务器代理，生产构建需要部署层把 `/api` 转发给后端。

## 最小体验与课件导入

学生注册后使用后端 `DEMO_JOIN_CODE` 入班，再选择班级。管理端使用显式初始化的 ADMIN 登录；TEACHER 必须由测试/部署数据预置并具有有效班级关系，注册入口只生成学生。客户端自动发送 Bearer 令牌及当前班级的 `X-Class-Id`；自行调接口时需带相同请求头，不能用学生令牌调用管理接口。

建议依次体验：导入材料 → 检查正文与知识点 → 人工确认 AUTO 结果 → 复述与自评 → 薄弱点与复习。认知 Diff 与追问可在不接外部 AI 时使用。

课件在浏览器本地提取文字，PDF worker 随应用本地加载，无需上传原始 PDF/DOCX/PPTX 到转换服务。成功导入 PDF/DOCX/PPTX 且未填写手动知识点时，会将提取方式切换为 AUTO；已有手动知识点时保留选择，TXT/Markdown 也保持用户当前选择的提取方式。保存材料时提取出的正文仍会发送给本项目后端。

- TXT/MD/Markdown 最大 1 MiB，必须是有效 UTF-8；PDF/DOCX/PPTX 最大 20 MiB。
- 旧浏览器本地解析器最多读取 PDF 前 80 页。双 Web 的材料预览使用服务端 /materials/extract，支持最多 500 页的 PDF 和扫描件 OCR。
- Office ZIP 最多 500 条目、解压总量最多 25 MiB；旧 `.doc`、`.ppt` 需先另存为 `.docx`、`.pptx`。
- 正文超过 16000 字符会截断并提示，建议按章节拆分；导入结果需要人工检查，不能保留原课件的完整视觉排版。

## 挑战复述与复习对照

从材料的「挑战模式」或复习任务的「再次复述」进入两段挑战。独立首轮可保存，封存后显示本版本个人提示词，可补写或跳过。按知识点手动自评，或参考 AI 的预评与文字改评，最终确认后更新薄弱点和关联任务。

复习对照把看词前的两次首轮并排呈现，并在各次记录下单列补充。仅同一任务、同一材料版本下的两段挑战有可比的独立首轮时才显示表达变化。旧单段、提示模式和不可比的记录可回看原文。

学生在知识库导入个人材料。知识复述页可选个人资料或班级资料，已完成的记录可导出，或选定允许发布的目标班级后撰写成果。

打开自评页不会调用模型。学生可主动获取逐点建议，或选择一个知识点用文字讨论。界面先展示实际使用的个人或班级来源，学生点击采纳后才应用文字改评建议，也可直接手选。教师可独立控制班级连接和学生使用权限。来源撤销后需要重新选择。

Spring 通过服务端的 `AI_DIFY_WORKFLOW_KEY` 调用 Dify。未取得 AI 结果时仍可手动完成，历史和导出保留实际取得的结果和提交的最终评价。

## 构建与验证

以下均从仓库根目录 PowerShell 执行：

```powershell
npm --prefix student-web run build
npm --prefix admin-web run build
node scripts/test-courseware-parser.mjs
node scripts/test-web-keepalive.mjs
node scripts/test-innovation-ui.mjs
node scripts/test-knowledge-point-editor.mjs
node scripts/test-weak-card-save.mjs
```

两个 build 均先执行 vue-tsc 类型检查，再输出各自 `dist/`。三个 Node 脚本依赖已安装的学生端依赖，分别验证课件解析、带班级与认证头的 keepalive、关键词高亮；不需要启动后端。

Playwright 会产生测试账号与材料，请使用隔离的本机测试库。最小流程需要服务端已创建演示班级与管理员，两个 Web 项目已 `npm ci`，本机已安装 Chrome。下面从根目录设置实际 fixture（密码必须与后端设置一致）：

```powershell
$env:TEST_CLASS_JOIN_CODE = 'LocalClass-2026'
$env:TEST_ADMIN_ACCOUNT = 'local-admin'
$env:TEST_ADMIN_PASSWORD = 'Replace-Me-Admin-2026!'
cd student-web
npm run test:e2e -- learning-v3.spec.ts courseware.spec.ts --project=Chrome
```

Playwright 默认会自行启动/复用两个 Vite 开发服务器，后端需预先启动。`TEST_WEB_URL` 与 `TEST_ADMIN_WEB_URL` 可覆盖已有服务地址；设置后对应 Web 服务不再自动启动。全套浏览器用例使用 `npm run test:e2e`，另需 Edge（配置的 Edge 项目使用 msedge）；Mobile 项目是 Chrome 移动视口。当前浏览器 fixtures 实际必需的变量仅为 `TEST_CLASS_JOIN_CODE`、`TEST_ADMIN_ACCOUNT`、`TEST_ADMIN_PASSWORD`。

根目录 `scripts/` 中的其他 API/跨班级场景不是同一套 Playwright fixture：`test-image-lifecycle.mjs` 还明确要求 `TEST_TEACHER_ACCOUNT`、`TEST_TEACHER_PASSWORD`、`TEST_FOREIGN_TEACHER_ACCOUNT`、`TEST_FOREIGN_TEACHER_PASSWORD`，对应本班与外班教师；跨班级脚本还可能读取 `TEST_OTHER_COHORT_URL`、`TEST_OTHER_CLASS_JOIN_CODE`，负载脚本读取 `TEST_STUDENT_ACCOUNT`、`TEST_STUDENT_PASSWORD`，目标地址通常使用 `TEST_URL`（含 `/api/v1`）。仅演示 ADMIN + 一个班级不足以覆盖这些场景。需按各脚本预置真实角色、成员关系及第二班级；仓库没有自动生成完整这套数据的 seed 命令，不应把最小演示配置当作全套验收条件。

事实来源：两端 `package.json`、`package-lock.json`、`vite.config.ts`，`packages/web-api/courseware.ts`、`packages/web-api/index.ts`，两端课件导入组件，`student-web/playwright.config.ts`、`student-web/tests/fixtures.ts`、`student-web/tests/courseware.spec.ts`，以及上述 `scripts/` 文件。

## 修复回归与演示填充

`test-knowledge-point-editor.mjs` 验证双端知识点草稿切换，`test-weak-card-save.mjs` 验证闪卡课程切换竞态、响应丢失及重试；两者无需数据库。知识库课程、章节与卡片创建接口可选传客户端 UUID `id`，重试沿用同一编号及相同内容，服务端校验资源归属；旧客户端不传编号的行为保留。

先在隔离测试库启动后端，配置 `TEST_URL`（含 `/api/v1`）、`TEST_ADMIN_ACCOUNT`、`TEST_ADMIN_PASSWORD`、`TEST_CLASS_JOIN_CODE`，再运行 `node scripts/test-seed-demo.mjs`。该回归通过真实接口填充两次，检查学习计划、成果、评论、公告和闪卡不重复，不可对生产数据库执行。仅需本机演示时可手动运行 `node scripts/seed-demo.mjs`，读取根目录 `.env` 的数据库端口及演示班级/管理员配置，生成的材料对演示班级可见。个人数据导出同时保留首轮 `text` 与新版挑战的 `supplementBody`，不会合并或覆盖首轮正文。

相同隔离环境还可运行 `node scripts/test-workbench-fixes.mjs`，覆盖真实 MySQL 下课程/章节/卡片各 10 个并发重复请求、载荷与归属冲突，以及新版挑战补充正文导出与隐私隔离。
