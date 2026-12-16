# 智识有方

智识有方由学生端 Web、管理端 Web 和 Spring Boot 服务端组成。本分支的重构范围和验收口径见 [需求与架构设计](docs/智识有方-需求更新.md)。

## 项目结构

| 目录 | 内容 |
| --- | --- |
| `server/` | Java 25、Spring Boot、JDBC、Flyway 和 MySQL 8 |
| `student-web/` | Vue、TypeScript、Vite 学生端 |
| `admin-web/` | Vue、TypeScript、Vite 管理端 |
| `packages/web-api/` | 两个 Web 共用的 API 客户端、认证、错误处理及课件解析 |
| `deploy/` | 镜像构建与 Nginx 代理 |
| `scripts/` | 开发启动和业务回归工具 |
| `docs/` | 需求、接口、开发规范和操作指引 |
| `student-app/` | 原生 Android WebView 学生端 App |

### 学生端 Android App

`student-app/` 是学生端 Web 的原生 Android WebView 封装。它复用 `student-web/` 的页面和服务端接口，支持网页登录态、文件选择上传、返回导航和外部链接处理。App 的构建、入口地址和签名要求见 [学生端 App 说明](docs/app/App.md) 和 [`student-app/README.md`](student-app/README.md)。

## 重构范围

- 管理端以班级为单位，提供数据概览、材料、掌握情况、圈子、举报、成员和班级信息。管理员可进入高级设置管理全局数据和查看操作审计。
- 学生端包含学习首页、学习计划、知识库、知识复述、自习专注、复习中心、学习圈子、学习报告和个人中心。学生可加入多个班级。
- 班级材料归创建时选中的班级。个人新建或上传的材料归学生本人。将班级材料添加到个人知识库只建立原件关联，班级删除原材料后关联不可访问。
- 管理端掌握情况按材料版本逐知识点展示本班学生的状态百分比，点击知识点查看学生明细。

## 正式部署更新

正式版使用 compose.release.yml，包含 MySQL、OCR、Java 及 Web。首次部署或从未带 OCR 的版本升级时，在部署目录的私有 .env 配置 OCR_TOKEN（用 openssl rand -hex 32 生成一次，保留已有值），不得提交或发往浏览器。默认将 `OCR_URL` 留空，Java 使用内部地址 `http://ocr:8091/v1/recognize`，无需在宿主机开放 OCR 端口。

**已运行宿主机 OCR 的服务器** 请使用 Docker Compose 2.24.4+。将原后端环境文件的 `OCR_URL` 和 `OCR_TOKEN` 移至项目根目录的私有 `.env`（权限 600）。地址应指向 Java 容器可达的私有网桥，例如 `http://172.30.89.1:8091/v1/recognize`。保留 systemd 独立的 `/etc/zhishi-ocr.env`，两端密钥必须一致。不要让 OCR 读取数据库凭据。先确认宿主机 OCR 已启动，且当前终端没有同名环境变量覆盖配置。

宿主机部署的所有 Compose 命令均按以下顺序指定两份文件，沿用原项目名。第二份配置取消 Java 对 OCR 容器的启动依赖，仅启用 MySQL、Java、Web。只改地址而不加第二份配置仍会启动内置 OCR。

```sh
docker compose -p zhishi-v3 -f compose.release.yml -f compose.host-ocr.yml config --quiet
docker compose -p zhishi-v3 -f compose.release.yml -f compose.host-ocr.yml config --services
```

独立开发环境另见 [OCR 联调](docs/server/内容审核与OCR.md)。

更新前保留旧版目录、Compose 项目名、数据库卷、AI 密钥卷和环境配置，先验证备份可恢复并核对 Flyway 历史。以原项目名执行 docker compose -p <项目名> -f compose.release.yml config --quiet 和 build，确认通过后再安排切换。GET /api/v1/ready 应在数据库可用时返回 200；检查两端入口及 OCR 的实际图片和课件处理。

V11 的历史图片在审核时不可见。首次启动约 30 秒后，每轮处理一张，间隔 15 秒；繁忙、暂时不可用或中途重启的任务两分钟后可重试。通过或整图模糊后恢复展示，无法可靠识别的图片保持 BLOCKED，需人工复核。升级前备份原图，回滚时不要直接让旧程序读取已迁移的库。

## 开发与部署

需要 JDK 25、Maven 3.9+、MySQL 8.0、Node.js 22.13+ 和 npm。本地 Web 开发入口为学生端 5173、管理端 5174（`/admin/`），开发代理默认指向后端的 8080。

> **禁止沿用重构前的数据库开展新版开发、联调、测试或部署。** 首次使用新版时创建独立的空 MySQL 8.0 数据库，由 Flyway 从[重构后的 V1 基线](server/src/main/resources/db/migration/V1__initial_schema.sql)按序执行迁移。不要复用旧库的数据卷、结构备份或 Flyway 历史。

- 只有基于重构后 V1 初始化、且迁移历史与当前脚本一致的数据库才可增量升级。若已执行本轮重编号前的 `V13`–`V16` 中任一迁移，备份后在隔离副本单独评估迁移路径。具体规则见[数据库与部署](docs/开发指导手册.md#5-数据库与部署)。
- 目标部署使用 `WEB_PORT=80` 对外提供 HTTP，入口为学生端 `/`、管理端 `/admin/` 和 API `/api/v1`。首次部署的 `.env` 通过 `ADMIN_ACCOUNT` 和 `ADMIN_PASSWORD` 初始化唯一管理员。班级由管理员登录后创建，班级与学生的 API Key 均在系统内配置。
- 服务端构建及单测运行 `mvn -f server/pom.xml clean verify`，避免构建目录中的旧迁移被打包。两个 Web 分别运行 `npm ci` 和 `npm run build`。数据库与真实 HTTP 回归使用独立测试库。

[部署要求](docs/智识有方-需求更新.md#六部署要求) · [开发规范](docs/开发规范.md) · [开发指导手册](docs/开发指导手册.md)

## Git 与 GitHub 协作

| 分支 | 用途与合并方向 |
| --- | --- |
| `main` | 可发布、可演示的稳定版本，常规发布接收 `dev` |
| `dev` | 开发集成分支，接收功能、普通修复及热修复回流 |
| `feature/*`、`bugfix/*` | 从最新 `dev` 分出，通过 PR 合回 `dev` |
| `hotfix/*` | 从发布版本分出，先通过 PR 合入 `main`，再回流 `dev` |
| `doc/*` | 文档分支，按协调后的集成目标提交 PR |

- `main` 和 `dev` 通过 PR 合并并设置分支保护，禁止直接推送、强推和删除。PR 作者完成自查、通过 CI 并满足目标分支评审条件后，可以自行合并。
- 合入 `main` 需至少一名非作者批准。权限、API 契约或数据库迁移变更需邀请架构负责人或开发主管评审。
- PR 关联 Issue 或 TAPD 用户故事，记录改动目的、构建和测试结果、配置及迁移影响。界面改动附截图。
- 提交格式为 `type(scope): action`，例如 `fix(student-web): restore recitation draft`。短期功能和缺陷 PR 默认使用 Squash and merge，合并后删除短期分支。

### 忽略规则与敏感信息

提交前检查 `git status --short`、`git diff --cached` 和 `git check-ignore -v -- <path>`。新增需要忽略的本地配置、缓存、日志或构建产物时，在同一个 PR 更新根目录或所属子目录的 `.gitignore`。已被跟踪的本地产物应解除跟踪。保留脱敏的 `.env.example`、依赖锁文件、源码和测试。密钥入库后应立即撤销或轮换。
