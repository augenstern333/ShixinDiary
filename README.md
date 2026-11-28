# 拾心

项目仓库为 [ShixinDiary](https://github.com/augenstern333/ShixinDiary)。

拾心是一个 Android 情感日记课程项目，使用 Kotlin 和 Jetpack Compose。

## 运行

用 Android Studio 打开仓库根目录，安装 Android SDK 37 并同步 Gradle。本项目的 Gradle Wrapper 使用 Java 25 运行。App 支持 Android 10 及以上，可先在 Android 模拟器上使用。

```powershell
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

## 当前进度

M1-A 提供离线日记、自动草稿、应用私有图片、标签、标题和正文搜索、周/月基础回顾。正式日记和草稿写入 Room，手选心情独立统计。情感倾向显示「未分析」，伙伴界面保留 M0 的本地演示。

## M1-A 模拟器验收

Debug 安装名称为「拾心 M1-A」，应用 ID 为 `cn.shixin.diary.m1a`。可以和原型并存，使用单独的数据目录。

连接模拟器后运行 `.\gradlew.bat :app:connectedDebugAndroidTest`，可验证 Room 重开恢复、草稿转正、正文版本与哈希、图片顺序和清理。当前分支建立首个正式 Room schema，后续变更 schema 时须添加对应的 Migration 和迁移测试。
