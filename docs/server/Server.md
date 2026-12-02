# 后端本机运行

以下命令使用 **PowerShell**，默认当前目录是仓库根目录；无需 Docker。先安装 JDK 25、Maven 3.9.x、MySQL 8，并确认 `java -version`、`mvn -version`、`mysql --version` 指向预期版本。后端使用 Spring Boot 3.5.16、JDBC、Spring Security 与 Flyway。

## 初始化数据库并启动

在仓库根目录进入 MySQL（提示时输入本机 root 密码）：

```powershell
mysql -u root -p --default-character-set=utf8mb4
```

在 **MySQL 提示符**执行；`Replace-Me-Local-DB-2026!` 是示例密码，必须替换，并与后面的 `DB_PASSWORD` 保持一致。以下面向首次初始化，数据库或用户已存在时应先核对现有配置。

```sql
CREATE DATABASE zhishi CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE USER 'zhishi'@'localhost' IDENTIFIED BY 'Replace-Me-Local-DB-2026!';
GRANT ALL PRIVILEGES ON zhishi.* TO 'zhishi'@'localhost';
EXIT;
```

回到 **PowerShell**，在运行 Maven 的同一终端设置变量。Spring Boot 本机启动不会自动把根目录 `.env` 导入进程；`.env.example` 用于核对变量名称。

```powershell
$env:DB_URL = 'jdbc:mysql://localhost:3306/zhishi?useUnicode=true&characterEncoding=utf8&connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true'
$env:DB_USER = 'zhishi'
$env:DB_PASSWORD = 'Replace-Me-Local-DB-2026!'
$env:PORT = '8080'
$env:APP_TIMEZONE = 'Asia/Shanghai'
$env:DEMO_JOIN_CODE = 'LocalClass-2026'
$env:DEMO_ADMIN_ACCOUNT = 'local-admin'
$env:DEMO_ADMIN_PASSWORD = 'Replace-Me-Admin-2026!'
$env:AI_ENABLED = 'false'
$env:AI_URL = ''
$env:AI_KEY = ''
$env:AI_MODEL = ''
mvn -B -ntp -f server/pom.xml verify
mvn -B -ntp -f server/pom.xml spring-boot:run
```

管理员密码同样需要替换，长度至少 8 字符且 UTF-8 编码不超过 72 字节。首次启动连接 MySQL 后，Flyway 自动执行 `server/src/main/resources/db/migration/V1__initial_schema.sql` 至 `V7__constraints_and_indexes.sql`，无需手动导入表结构。当前基线包含 35 项单元测试，执行时以 Maven 实际输出为准。

另开仓库根目录 PowerShell 验证健康接口：

```powershell
Invoke-RestMethod 'http://127.0.0.1:8080/api/v1/health'
```

返回成功后按 [Web.md](../web/Web.md) 或 [App.md](../app/App.md) 运行客户端。停止后端使用启动终端的 `Ctrl+C`。

## 账号、班级与学习主线

`DEMO_JOIN_CODE`、`DEMO_ADMIN_ACCOUNT`、`DEMO_ADMIN_PASSWORD` 默认均为空。显式设置班级码才创建开放的“软件工程演示班”；显式设置管理员账号与密码才创建 ADMIN。已有同名账号不会被升级或重置密码。此初始化不创建教师账号、教师班级关系或第二个测试班级。

公开注册仅创建 STUDENT，提交 `account`、`displayName`、`password` 到 `/api/v1/auth/register`；不能通过注册指定角色。登录使用 `/api/v1/auth/login`，后续请求携带 `Authorization: Bearer <accessToken>`。学生通过 `/api/v1/classes/join` 提交 `joinCode` 入班，班级业务请求显式携带 `X-Class-Id: <班级ID>`；未指定时服务尝试使用第一个可访问班级。管理端允许 TEACHER/ADMIN；教师还需要有效的班级成员关系。个人资料与改密分别见 `/profile` 与 `/auth/password`。

材料与版本、知识点、复述、自评、薄弱点、复习是主要学习链路。AUTO 使用本地规则提取知识点，成功后进入待人工确认状态；确认非空知识点到 READY 后才能开始复述。提取失败可人工修订，AUTO 无需开启 AI。认知 Diff 对比表达结构和关键词变化，追问围绕复述及自评生成并保存回答；外部 AI 只是可选建议，`AI_ENABLED` 默认 `false`，`AI_URL`、`AI_KEY`、`AI_MODEL` 默认空。不要将后三个字符串变量设置为 `false`。

## 常见阻塞

- 数据库连接失败：检查 MySQL 是否启动、3306、数据库名、用户 host 匹配和密码；应用账号需要建表与迁移权限。
- 中文异常：数据库使用 utf8mb4，源码与配置保存 UTF-8；JDBC 示例明确 UTF-8。连接时区固定 UTC，业务时区默认 Asia/Shanghai，勿混淆。
- 8080 被占用：运行 `Get-NetTCPConnection -LocalPort 8080 -State Listen` 确认占用者；停止自己的旧实例，或修改 `$env:PORT`，同时更新 Web 代理与 App 地址。
- 浏览器跨域：默认允许 localhost/127.0.0.1 的 5173、5174；换来源后设置 `CORS_ALLOWED_ORIGINS` 并重启后端。

事实来源：`server/pom.xml`、`server/src/main/resources/application.yml`、`.env.example`、`account/AuthController.java`、`account/AuthService.java`、`account/Profile.java`、`common/SecurityConfig.java`、`classes/DemoClassSeed.java`、`classes/ClassScope.java`（Java 路径均位于 `server/src/main/java/cn/zhishi/`），以及 `learning/Materials.java`、`learning/Reviews.java`、`learning/FollowUp.java` 和 `server/src/test/`。

需要容器部署时可另外参考根目录 `compose.release.yml`，本机裸跑不依赖它。
