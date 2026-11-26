# 拾心

项目仓库为 [ShixinDiary](https://github.com/augenstern333/ShixinDiary)。

拾心是一个 Android 情感日记课程项目，使用 Kotlin 和 Jetpack Compose。

## 运行

用 Android Studio 打开仓库根目录，安装 Android SDK 37 并同步 Gradle。本项目的 Gradle Wrapper 使用 Java 25 运行。App 支持 Android 10 及以上，可先在 Android 模拟器上使用。

```powershell
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

## 当前进度

M0 包含随手记、草稿箱、日记编辑与选图、搜索、周/月回顾、伙伴聊天和授权原型。日记和设置暂存在内存，伙伴回复与样例倾向为模拟数据。M1 计划接入 Room 和 RoBERTa，M2 接入 DeepSeek。

课程演示时可在本地创建 `app/src/debug/res/values/app_name.local.xml`，覆盖 `app_name` 为老师要求的标题。该文件已加入 Git 忽略规则。
