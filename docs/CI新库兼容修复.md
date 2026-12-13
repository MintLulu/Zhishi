# 新 V1 数据库基线 CI 修复

基于团队 dev 的 `28e9caba3ede63085e3bed161744efc6241d544a`。
按 `docs/智识有方-需求更新.md`，保留新 V1，采用唯一超级管理员。学生端 App 是复用 Web 的 Android WebView 容器，不参与服务端数据库迁移。
本次修复现有实现与新数据库之间的兼容问题，不代表需求文档中所有新功能已实现。

## 修复

- 移除旧的 Flutter job；更新 CI 建班和教师成员测试数据的 SQL。Android WebView App 使用独立 Gradle 构建，不改变服务端 CI 数据库流程。
- 超级管理员使用固定昵称，重复启动不覆盖现有管理员或密码；阻止修改管理员昵称。
- 部署改用 ADMIN_ACCOUNT / ADMIN_PASSWORD，保留旧服务进程变量的兼容读取；生产 Compose 不自动初始化班级。
- 成员角色读取 app_user.role；入班读取 school_class.class_code，使用有效的 CODE 来源。
- 材料、版本、自评、复习及统计按新外键和字段读写。
- 笔记与闪卡使用 library_entries，并按 NOTE / CARD 隔离；互动使用 post_reactions，通知使用 notices。
- 成果及评论使用 ACTIVE / DELETED、visibility 和 visibility_locked；API 保留既有状态名称，审核证据保留，撤回附件按原策略回收。
- 举报保存发布者、正文快照、原始时间，处理时保存处理人和理由。
- 删除计划时先解除本人学习记录关联，保留复述、自习历史；追问保存题目正文。
- V1 保持不变，新增 V2 补齐既有流程必要存储，包括 F3 标记、任务层级/来源/优先级、版本课程、上下文与显式分享等兼容信息。
- 三处原有 Java 测试仅适配新的 SQL 表名、字段和必填参数；不删除用例、不降低业务断言。

## 本次实际验证

环境：现有 JDK 25、Maven 3.9.11、本机 MySQL 8.0.46 的新临时实例、本机 Chrome。
仅创建和重建本次专用测试库，未改动原数据库。

| 命令或检查 | 结果 |
| --- | --- |
| mvn -B -ntp -f server/pom.xml verify | 98 项通过；本机通过额外 argLine 预加载已有 Byte Buddy agent，规避中文路径下附加失败，无仓库依赖变更 |
| npm --prefix student-web run build | 类型检查、构建通过 |
| npm --prefix admin-web run build | 类型检查、构建通过 |
| node scripts/test-integration.mjs | 通过 F1–F3、状态冻结、幂等、同班隐私及跨班拒绝 |
| test-ai-settings / test-ai-settings-transport / test-class-ai-settings | 三套通过，包含原先 500/403 失败场景 |
| test-regression.mjs | 首轮修复后六套通过；workspace-v3、learning-v3 发现问题并修复后分别复验通过，八套均有通过结果 |
| test-image-lifecycle.mjs | 图片权限、跨班隔离、撤回清理、来源删除、审核证据保留通过 |
| test-web-keepalive / test-courseware-parser / test-dev-launcher / test-phase1-workbench / test-knowledge-point-editor / test-weak-card-save | 均通过 |
| test-seed-demo / test-workbench-fixes | 真实 API 幂等初始化、并发创建、隐私和导出通过 |
| npm --prefix student-web run test:e2e -- --project=Chrome | 36/36 通过；首次因隔离端口未加入 QA CORS 而中止，补齐临时进程环境后完整重跑通过，未更改生产 CORS 或测试 |
| MySQL 空库启动、Flyway 历史及重启 | V1、V2 均 success=1，重启后仍仅一名超级管理员 |
| Workflow YAML、git diff --check | 通过 |

## 验证边界

按用户要求停止本机 Docker 验证。没有执行 compose-byok 容器重建持久性测试，留待 GitHub Actions 验证。
以上本地结果不代表远端 CI 或服务器部署已通过。未执行旧数据库升级、正式数据库清理或服务器部署。
