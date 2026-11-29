# Zhishi

智识有方 V1 三端初始框架。

## 技术栈

- `student-app/`: Flutter / Dart 学生端。
- `admin-web/`: Vue 3 + TypeScript + Vite 管理端。
- `server/`: Java 25 + Spring Boot 3.5 + Spring Security + JDBC + Flyway + MySQL。
- API 契约：[`docs/架构设计/API接口约定.md`](docs/架构设计/API接口约定.md)。
- OpenAPI：[`docs/架构设计/openapi.yaml`](docs/架构设计/openapi.yaml)。
- 开发规范：[`docs/开发规范.md`](docs/开发规范.md)。

## 启动前置条件

- Flutter stable SDK（含 Dart）及 Android SDK；能够运行 `flutter doctor`。
- JDK 25、Maven 3.9+、MySQL 8.0。
- Node.js 22+、npm。

Android 开发需通过 Android Studio 安装 Android SDK Platform、Build Tools、Command-line Tools、Platform Tools 和 Emulator，并完成 `flutter doctor --android-licenses`。

配置服务端数据库环境变量后，运行 Flyway 迁移再启动客户端。API 默认 `http://localhost:8080/api/v1`；Android 模拟器访问宿主机时通常使用 `10.0.2.2`，真机则配置开发电脑局域网地址。

当前仓库是待扩展的源码骨架：服务端仅有健康检查，安全配置默认拒绝尚未实现认证的业务路由；没有完整业务页面、真实知识点解析器或生产部署配置。文档中的接口是团队评审契约草案，不代表接口已经实现。

## 本地命令

```sh
# Server
cd server && mvn spring-boot:run

# Admin web
cd admin-web && npm install && npm run dev

# Student app
cd student-app && flutter pub get && flutter run
```
## 关于开发文档
开发文档一律写在`/docs`目录下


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

## V3.0 集成版本

部署、三端启动及测试见 [V3.0 集成运行说明](docs/V3集成运行.md)。
