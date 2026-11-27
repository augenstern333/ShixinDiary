# 拾心

项目仓库为 [ShixinDiary](https://github.com/augenstern333/ShixinDiary)。

拾心是一个 Android 情感日记课程项目，使用 Kotlin 和 Jetpack Compose。

## 运行

用 Android Studio 打开仓库根目录，安装 Android SDK 37 并同步 Gradle。本项目的 Gradle Wrapper 使用 Java 25 运行。App 支持 Android 10 及以上，可先在 Android 模拟器上使用。

```powershell
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

## 当前进度

应用支持随手记、草稿箱、日记编辑与选图、搜索和周/月回顾。细粒度情绪分析使用本项目微调的 `emotion_diary_v1`。日记、分析结果和授权设置使用原型的内存仓库，伙伴回复仍为本地演示。

## 在模拟器上启用情绪分析

1. 下载并解压 [emotion_diary_v1 发布包](https://github.com/augenstern333/ShixinDiary/releases/tag/emotion_diary_v1)，在解压目录用 Python 3.10 运行：

   ```powershell
   python -m pip install -r requirements.txt
   python serve.py --device cpu
   ```

2. 在 Android Studio 启动 Debug 版。模型服务就绪后，App 会通过 `http://10.0.2.2:8000` 访问开发电脑上的推理接口。
3. 在「设置 → AI 与隐私」开启「具体情绪分析」。正式保存日记后打开详情查看结果，也可对已有日记点「分析情绪」。在详情里修改主要情绪后，「回顾 → 看具体情绪」会采用手动结果。

若已有 HTTPS 推理服务，用 `-PemotionServiceUrl=https://实际部署域名` 构建。Release 版需要配置 HTTPS 地址才能启用分析。模型源码、虚构训练场景及评估数据位于 [model/emotion](model/emotion)。

课程演示时可在本地创建 `app/src/debug/res/values/app_name.local.xml`，覆盖 `app_name` 为老师要求的标题。该文件已加入 Git 忽略规则。
