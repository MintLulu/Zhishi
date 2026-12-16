# 学生端 Android App

学生端 App 当前采用原生 Android `WebView` 封装。它加载 `student-web` 提供的学生端网页，复用现有服务端接口和登录流程。App 层负责网页入口配置、WebView 登录态、文件选择上传、返回键网页导航，以及外部链接跳转。

App 不维护独立的学生业务页面和数据库。学生端 Web 的页面、接口和权限仍以 [学生端 Web](../web/Web.md)、[需求与架构设计](../智识有方-需求更新.md) 及实际代码为准。

项目源码位于 [`student-app/`](../../student-app/)。构建环境、API 版本、网页入口、Debug/Release APK 命令、签名和常见问题统一写在 [`student-app/README.md`](../../student-app/README.md)。

当前 Android 工程使用 `compileSdk 37`、`targetSdk 37`、`minSdk 31`，默认打开 `http://120.78.121.213/`，也可以在构建时通过 `-PstudentWebUrl=<绝对地址>` 指向其他 HTTP 或 HTTPS 入口。正式部署建议使用 HTTPS，并在发布环境配置正式签名密钥。
