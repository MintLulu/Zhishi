# Zhishi

智识有方 V1 三端初始框架。

## 技术栈

- `student-app/`: Flutter / Dart 学生端。
- `admin-web/`: Vue 3 + TypeScript + Vite 管理端。
- `server/`: Java 25 + Spring Boot 3.5 + Spring Security + JDBC + Flyway + MySQL。
- 契约与数据权限：`架构设计/API接口约定.md`。

## 启动前置条件

- Flutter stable SDK（含 Dart）及 Android SDK；能够运行 `flutter doctor`。
- JDK 25、Maven 3.9+、MySQL 8.0。
- Node.js 22+、npm。

Android 开发需通过 Android Studio 安装 Android SDK Platform、Build Tools、Command-line Tools、Platform Tools 和 Emulator，并完成 `flutter doctor --android-licenses`。

配置 `server/src/main/resources/application.yml` 中的本地数据库，运行服务端迁移后再启动客户端。API 默认 `http://localhost:8080/api/v1`；Android 模拟器访问宿主机时通常应将 `localhost` 改为 `10.0.2.2`，真机则配置开发电脑局域网地址。

当前只是待扩展的源码骨架。服务端仅有健康检查，安全配置默认拒绝尚未实现认证的业务路由；没有完整业务页面、真实知识点解析器或生产部署配置。接口字段以架构设计目录中的契约为准。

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
| `hotfix/*` | 已发布版本的紧急修复 | 从 `main` 创建，通过 PR 合回 `main`，再用单独的 PR 把同一修复带回 `dev` |

如果 `dev` 的实现已经不同，就在 `dev` 上做等价修复，并在 PR 中关联原热修复。不要为了发一个补丁而把尚未验收的 `dev` 改动一并合入 `main`。

分支名用小写英文和连字符，可带 Issue 编号，例如 `feature/42-material-upload`。一条短期分支只处理一个任务；从最新远端基线开始：

```sh
git fetch origin
git switch -c feature/42-material-upload origin/dev
# 完成改动、检查并提交后：
git push -u origin feature/42-material-upload
```

开发期间及时同步目标分支（例如 `git fetch origin` 后，在自己的功能分支执行 `git merge origin/dev`）。有冲突时先解决并重跑相关测试，不要强推覆盖别人的提交。

### PR、评审与发布

- **不直接推送到 `main` 或 `dev`。** 两条分支都应设置保护，要求通过 PR 合并，并禁止删除和强制推送。成员按需授予仓库权限，离组后及时移除。
- **合入 `dev`：有写权限的开发者可以自行创建、更新和合并自己的 PR。** 不设强制审批数，但合并前要自查差异、运行受影响模块的构建和测试，并确认 CI 检查通过。涉及权限、API 契约或数据库迁移时，主动邀请队友评审。
- **合入 `main`：发布和热修复 PR 必须至少有一位非作者成员批准。** 通过检查和评审后，作者也可以执行合并，不必由仓库创建者代办。常规发布前由产品和测试确认验收范围及回归结果。
- PR 关联 Issue 或用户故事编号，写明改动目的、验证命令与结果、配置或迁移影响、已知风险；有界面改动时附截图。合并前处理评审意见，不混入无关改动。
- 提交标题使用 `type(scope): 动作`，例如 `feat(server): add material upload API`、`fix(student-app): handle expired token`。短期功能和缺陷 PR 默认使用 **Squash and merge**；发布 PR 可使用合并提交保留分支历史。合并后删除已完成的短期分支，不删除 `main` 或 `dev`。
- 合入 `dev` 后尽快联调。可交付版本在 `main` 上打标签（如 `v1.0.0`），并记录功能、修复、已知问题及数据库升级注意事项。已共享的 Flyway 迁移只新增、不回改。发现回归时用新的修复或回滚 PR，不改写共享分支历史。

### 维护 `.gitignore`

**引入新的工具或模块时，如果产生了不该提交的文件，请在同一个 PR 中补上对应的忽略规则，包括子目录。** 通用规则写在[根目录 `.gitignore`](./.gitignore)；只适用于某个模块的规则写在该模块的 `.gitignore`，例如 [Flutter 学生端](./student-app/.gitignore)或 [Android 宿主工程](./student-app/android/.gitignore)。不要为排除少数文件而忽略整个源码目录。

- 不提交本机环境配置、构建产物、依赖缓存、日志、IDE 私有配置、数据库备份或签名密钥。保留脱敏的 `.env.example`、团队共享配置、依赖锁文件、源码和测试。
- 提交前用 `git status --short` 和 `git diff --cached` 核对待提交内容；用 `git check-ignore -v -- 路径` 确认文件命中了预期规则。
- `.gitignore` 不会自动移除已经跟踪的文件。确认不再跟踪后，用 `git rm --cached -- 路径` 只从索引移除、保留本地副本，再把解除跟踪和忽略规则放进同一个 PR。
- 不要提交真实账号、密码、真实班级编号、个人数据或解析服务密钥。若密钥误入 Git 历史，立即撤销或轮换并通知维护者；仅删除文件或更新 `.gitignore` 不能消除泄露。
