# Flutter App 本机运行

App 是学生的轻量随身学习伴侣，主要覆盖登录与入班、材料与版本、知识点、复述自评、薄弱点；当前也保留自习功能。完整桌面管理与较重的课件导入可使用 Web。App 只接受 STUDENT 账号，不能用演示管理员代替学生登录。

以下命令使用 **PowerShell**，默认从仓库根目录开始；先按 [Server.md](../server/Server.md) 启动本机后端。安装 Flutter SDK 及所需平台工具链，运行 `flutter --version`、`flutter doctor`。`pubspec.yaml` 对 Dart 的约束是 `>=3.5.0 <4.0.0`，未单独固定 Flutter 版本；当前 `pubspec.lock` 的实际 SDK 下限更高：Flutter `>=3.47.0`、Dart `>=3.13.0 <4.0.0`。复现当前锁文件时应按后者准备 SDK，不能仅凭声明的 Dart 3.5 下限判断可运行。

## 启动与地址

Android 模拟器通过 `10.0.2.2` 访问宿主机。选择/启动模拟器后：

```powershell
cd student-app
flutter pub get
flutter devices
flutter run --dart-define=ZHISHI_API_BASE_URL=http://10.0.2.2:8080/api/v1
```

如有多个设备，添加 `-d <flutter devices列出的设备ID>`。当前源码读取的编译变量是 **`ZHISHI_API_BASE_URL`**；`--dart-define=API_BASE_URL=...` 不会被读取。地址必须包含 `/api/v1`，不能带查询串、片段或用户名密码。登录页也可配置 API 地址，已保存的有效地址会优先于编译参数；更换参数后仍访问旧服务时检查登录页保存的地址。

真机与电脑连接同一局域网，使用电脑的实际局域网 IP，例如将命令中的地址替换为 `http://192.168.1.10:8080/api/v1`；该 IP 仅为示例。确认电脑防火墙允许设备访问 8080。真机的 `localhost` 指向手机自身，Android 模拟器的 `10.0.2.2` 也不能照搬给真机。

Debug 允许 HTTP（Android debug manifest 显式允许明文流量），**Release 仅接受 HTTPS**；`Api.parseBase` 在 `kReleaseMode` 下拒绝 HTTP，不能通过换一个 `--dart-define` 绕过。Release 应接入具有有效证书的 HTTPS API，例如：

```powershell
cd student-app
flutter build apk --release --dart-define=ZHISHI_API_BASE_URL=https://api.example.com/api/v1
```

域名是占位示例，必须替换为已部署的真实 HTTPS 服务。

## 检查与真实后端合同测试

从仓库根目录的 PowerShell 执行：

```powershell
cd student-app
flutter pub get
flutter analyze --no-fatal-infos
flutter test
```

`test/live_contract_test.dart` 默认跳过：它通过 `String.fromEnvironment` 读取两个编译变量，而非进程环境变量。使用已经启动、配置演示班级码的隔离测试后端，在仓库根目录执行：

```powershell
cd student-app
flutter test test/live_contract_test.dart --dart-define=ZHISHI_TEST_API_URL=http://127.0.0.1:8080/api/v1 --dart-define=ZHISHI_TEST_JOIN_CODE=LocalClass-2026
```

此测试在电脑上的 Flutter test runner 中访问后端，因此用 `127.0.0.1`，无需 Android 模拟器的 `10.0.2.2`。它会注册带时间戳的学生账号、入班、创建材料与版本、保存知识点/关键词、完成复述与薄弱点检查，最后退出登录，会写入测试数据。仅设置 `$env:ZHISHI_TEST_API_URL` 不会启用此测试；App 的 `ZHISHI_API_BASE_URL` 也不能替代这两个合同测试参数。

Windows 中文路径引发 Gradle/工具链路径问题时，可在仓库根目录使用尚未占用的盘符建立映射，再从映射路径执行 Flutter 命令：

```powershell
subst Z: "$((Get-Location).Path)"
Set-Location Z:\student-app
flutter pub get
flutter run --dart-define=ZHISHI_API_BASE_URL=http://10.0.2.2:8080/api/v1
```

使用结束先关闭该目录内的终端/构建任务，再切回原始仓库路径并执行 `subst Z: /D` 解除映射；这不会删除仓库。

事实来源：`student-app/pubspec.yaml`、`student-app/pubspec.lock`、`student-app/lib/api.dart`（地址读取、持久化、Release HTTPS 校验）、`student-app/lib/main.dart`、`student-app/lib/learning_api.dart`、`student-app/lib/study.dart`、`student-app/test/live_contract_test.dart`，以及 `student-app/android/app/src/main/AndroidManifest.xml`、`student-app/android/app/src/debug/AndroidManifest.xml`。
