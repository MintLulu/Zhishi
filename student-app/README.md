# 智识有方学生端 Android App

学生端 App 是一个原生 Android `WebView` 容器。它复用 `student-web` 提供的学生端页面和服务端接口，负责加载入口网页、保留 WebView 登录态、选择文件上传、网页返回导航，以及把不同站点的链接交给系统浏览器处理。App 本身不新增一套业务接口。

## 目录与当前配置

- `app/`：Android 应用模块。
- `app/src/main/java/com/zhishi/student/MainActivity.kt`：WebView 容器和网页交互逻辑。
- `app/src/main/res/`：应用图标、主题和资源。
- `gradlew`、`gradlew.bat`：Gradle Wrapper 启动脚本，构建时优先使用它们。

当前工程使用以下 Android 配置。

| 项目 | 配置 |
| --- | --- |
| `compileSdk` | 37 |
| `targetSdk` | 37 |
| `minSdk` | 31 |
| Android Gradle Plugin | 9.5.0 |
| Gradle Wrapper | 9.6.0 |
| Java 编译级别 | 11 |
| 应用 ID | `com.zhishi.student` |

## 构建环境

准备 Android Studio、Android SDK Platform 37、对应的 SDK Build Tools、Android SDK Platform Tools，以及 JDK 17 或更高版本。使用 Android Studio 自带的 JDK 通常最省事。Android Studio 的 Gradle JDK 应指向同一套 JDK，避免命令行和 IDE 使用不同运行时。

第一次构建需要联网下载 Gradle Wrapper、Android Gradle Plugin 和其他依赖。若本机已缓存依赖，可以使用离线模式。网络较慢时可在当前终端临时设置代理，构建完成后关闭该终端或取消变量即可，不要把代理地址写进项目文件。

在 Android Studio 的 SDK Manager 中安装 Android 14 以上设备可用的 API 37 平台，并接受 SDK licenses。项目最低支持 API 31，因此 API 31 或更高版本的实体设备、模拟器均可安装调试包。

## 导入项目

1. 在 Android Studio 中选择 **Open**，打开 `Zhishi/student-app` 目录。
2. 等待 Gradle Sync 完成。工程已经包含 Gradle Wrapper，直接使用项目中的 `gradlew` 或 `gradlew.bat`。
3. 选择 `app` 运行配置，连接 API 31 或更高版本的设备或模拟器。
4. App 默认加载 `http://120.78.121.213/`。设备需要能够访问该地址，模拟器访问本机服务时请改用模拟器可达的地址。

## 网页入口配置

默认入口写在 `app/build.gradle.kts` 的 `studentWebUrl` Gradle 属性中。构建时可以传入绝对的 HTTP 或 HTTPS 地址覆盖默认值。

```bash
./gradlew assembleDebug -PstudentWebUrl=http://127.0.0.1:8080/
```

也可以在 Android Studio 的 **Settings/Preferences → Build, Execution, Deployment → Gradle → Gradle projects → Gradle arguments** 中填写相同的参数。地址必须包含协议和主机名，例如 `https://example.com/`。

App 会把入口主机内的 HTTP/HTTPS 链接继续交给 WebView 加载，其他主机的链接交给系统浏览器。当前 Manifest 允许明文 HTTP 流量，因为默认服务器仍使用 HTTP。正式环境建议切换到 HTTPS，并按部署域名收紧明文流量策略。

## 构建 APK

在 `student-app` 目录执行以下命令。

```bash
# 调试包
./gradlew assembleDebug

# 发布包
./gradlew assembleRelease
```

Windows 使用 `gradlew.bat assembleDebug` 或 `gradlew.bat assembleRelease`。如果脚本没有执行权限，可先运行 `chmod +x gradlew`。

APK 输出位置通常为：

```text
app/build/outputs/apk/debug/app-debug.apk
app/build/outputs/apk/release/app-release-unsigned.apk
```

发布构建是否带有其他后缀，以 Gradle 最终输出为准，可以查看 `app/build/outputs/apk/release/`。当前工程没有把正式签名密钥写入仓库，因此 release 构建默认是未签名包。未签名包适合交给发布流程继续签名，不能直接作为正式发布版本。正式发布时请在本机或 CI 的安全凭据中配置 release keystore、alias 和密码，避免把它们写入 `build.gradle.kts`、`.env` 或 Git。

调试包使用 Android 调试签名，适合本地安装和联调。使用 `adb` 安装示例：

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

若设备中已安装旧包但签名不同，先卸载旧包再安装。应用升级时应保持同一个正式签名和 `applicationId`。

## 常见问题

- **Gradle 下载很慢**：确认 Android Studio 使用的 Gradle JDK 正确，并检查当前终端的网络。可以临时设置 `HTTP_PROXY`、`HTTPS_PROXY` 或 `ALL_PROXY` 后重试，构建结束后不要把代理配置提交到仓库。
- **提示找不到 API 37**：在 SDK Manager 安装 Android SDK Platform 37，并确认 `ANDROID_HOME` 或 Android Studio SDK 路径指向同一套 SDK。
- **release 构建提示 lint 工具缺失**：联网环境下重新运行 `./gradlew assembleRelease` 让 Gradle 补齐工具。仅用于本地临时验证时，可以使用 `./gradlew assembleRelease -x lintVitalRelease`，正式发布前仍应在完整依赖环境中执行完整构建和签名。
- **网页打不开**：检查设备网络、服务器地址和入口端口。若使用 HTTP，确认服务器和 Android Manifest 都允许明文流量；若使用 HTTPS，确认证书链在设备上受信任。
- **文件上传没有弹出选择器**：确认系统有可用的文件管理器，并在设备上重新授权文件访问。WebView 只负责发起系统文件选择，不会把文件写入项目目录。

## 与学生端 Web 的关系

学生端 Web 的页面和业务接口仍由 `student-web/` 与 `server/` 提供。修改网页功能时，先按 Web 项目的开发说明启动服务，再通过 `-PstudentWebUrl` 让 App 指向对应地址。App 的构建和运行细节以本文件为准。
