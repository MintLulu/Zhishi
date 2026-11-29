# 智识有方 · Android 学生端

使用 Flutter stable SDK 和 Android SDK。安装和配置参见团队的[开发指导手册](../docs/开发指导手册.md)。

在本目录执行以下命令。Android 模拟器通过 10.0.2.2 访问运行在开发电脑上的服务端。

```sh
flutter pub get
flutter analyze
flutter test
flutter run --dart-define=ZHISHI_API_BASE_URL=http://10.0.2.2:8080/api/v1
```

真机调试时把 API 地址改为手机可访问的开发电脑地址，也可在登录页输入。正式构建需要 HTTPS 地址。切换 API 地址时，应用会清除上一地址的本地会话。

草稿正文与自评由服务端保存。使用同一账号登录后，在「草稿」选择所属班级，即可恢复已保存的复述。

Windows 上，将 Flutter SDK 和 Android 项目检出放在纯英文路径下。Android Gradle 插件会拒绝中文项目路径，本机测试用的着色器工具也可能无法读取中文 SDK 路径。
