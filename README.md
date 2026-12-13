# 拾心

项目仓库为 [ShixinDiary](https://github.com/augenstern333/ShixinDiary)。

拾心是一个 Android 情感日记课程项目，使用 Kotlin 和 Jetpack Compose。

## 运行

用 Android Studio 打开仓库根目录，安装 Android SDK 37 并同步 Gradle。本项目的 Gradle Wrapper 使用 Java 25 运行。App 支持 Android 10 及以上，可先在 Android 模拟器上使用。

```powershell
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

## 当前进度

M1-A 的日记、自动草稿、图片、标签和搜索继续使用 Room 本地数据。M1-B 使用 MacBERT 提供主要情绪分析，M2 伙伴聊天可通过独立的 DeepSeek App 接口联调。

## 本机账户

首次打开拾心时可以注册本机账户，之后用用户名和密码登录。登录状态会保留，点击「设置与隐私 → 本机账户 → 退出登录」可以换用其他账户。

首个注册的账户沿用升级前的日记、草稿和设置。后续账户拥有各自的日记、图片、聊天与 AI 设置。账户和密码校验数据存放在独立的 Room 数据库，密码以带随机盐的 PBKDF2 哈希保存。本机账户支持离线使用，换设备时可以通过日记备份迁移日记。

## 连接、聊天和备份

首页和伙伴页的设置按钮直接进入「设置与隐私」，分别检测情绪分析和聊天连接。
检测会验证对应连接凭据及模型是否可用；聊天 Key 错误、余额不足与手机连接凭据错误会分别提示。
服务需同步更新到当前版本，诊断使用认证的 `POST /api/v1/analysis/connection` 与 `POST /api/v1/agent/connection`。

聊天沿用 `POST /api/v1/agent/chat`，通过 `Accept: text/event-stream` 请求增量回复，普通 JSON 请求仍兼容。
流式事件包含 `delta`、`complete` 或 `error`；只有收到有效完成事件后才将回复标记为成功。
停止生成和连接中断会保留已收到的文字，但未完成回复不参与后续上下文。重试沿用原消息编号。

「设置与隐私 → 日记备份」可以导出 ZIP 并通过系统文件选择器恢复，恢复前展示数量。
备份包含个人日记、草稿、图片、标签和手选心情，不包含聊天记录、AI 分析结果、情绪修正与凭据。
同编号记录跳过，草稿恢复为独立草稿；导入不会自动上传日记。
格式为 `shixin-diary-backup` v1，带图片 SHA-256 校验，限制解压总量 512 MB、单图 64 MB、清单 32 MB。
回顾页支持切换历史周/月，并点击每日情绪柱查看当日日记。

## M1-B 本机联调

M1-B 通过项目 App API 使用组员交付的 `emotion_diary_v1` MacBERT 模型。日记保存后，WorkManager 按授权调度整篇分析。用户可修正主情绪、标记无明显情绪或撤销纠正。周/月回顾独立统计模型结果和手选心情。

16 类拒识模型的启动步骤见 [MacBERT 部署说明](backend/macbert/README.md)。

1. 解压 [模型发布包](https://github.com/augenstern333/ShixinDiary/releases/tag/emotion_diary_v1)，按包内说明准备 Python 3.10 和依赖。在模型目录运行 `python serve.py --device cpu --port 8000`。
2. 在另一 PowerShell 窗口从本仓库根目录启动 App API。首次使用或需要换发时，生成一次 30 天的本机联调凭据并复制到剪贴板。

   ```powershell
   $env:SHIXIN_EMOTION_SESSION_TOKEN = python -c "import secrets; print(secrets.token_urlsafe(30))"
   python -B backend/emotion_api.py --issue-local-session
   if ($LASTEXITCODE -eq 0) { Set-Clipboard -Value $env:SHIXIN_EMOTION_SESSION_TOKEN }
   Remove-Item Env:SHIXIN_EMOTION_SESSION_TOKEN
   ```

   日常启动或重启只运行下面一行。若要换发，先停止 App API，再执行上面的命令并重新启动。Windows 下验签所需的摘要和到期时间保存在 `%LOCALAPPDATA%\ShixinDiary\emotion-local-session.json`。

   ```powershell
   python -B backend/emotion_api.py --port 8001 --local-session
   ```

3. 模拟器 Debug 版使用 `10.0.2.2:8001`。打开「设置 → AI 与隐私」，填写连接凭据并单独开启「日记情绪分析」。Android 17 模拟器首次访问本机服务时还需同意系统本地网络权限。旧日记可在详情主动分析，新日记及修改后的正文会自动排队。服务重启后继续使用原凭据，只有到期或手动换发时才需更新 App 中的凭据。

两个 Python 服务只监听宿主机回环地址。发行版可通过 `-PshixinEmotionApiUrl=https://服务域名` 配置地址，默认在线模式不可用。公网部署需另行提供 HTTPS 和正式的会话签发。开发凭据请留在本机，不写入工程配置或 Git。

中英文情绪模型包可用 `python serve_bilingual.py --device cpu --port 8000` 启动。纯中文日记继续使用原版 MacBERT，英文和包含英文片段的日记使用双语权重。App API 启动命令需加入 `--model-version emotion_diary_router_en_zh_v1`，已有 APK 可以继续使用。

[双语实验目录](experiments/emotion-domain/bilingual/)包括训练、推理和图谱评估脚本。英文留出集从 5/48 提升到 30/48，中英混写从 10/16 提升到 14/16，路由后中文挑战集保持 33/48。这些结果来自虚构日记。图谱在新留出的 69 条样例上开启前后均判对 44 条，默认推理使用双语模型及中文原版，无需图谱配置。

本机接口测试可运行 `python -B -m unittest discover -s backend -v`。Android 迁移和回归测试可运行 `.\gradlew.bat :app:connectedDebugAndroidTest`。 真实联调用例 `LiveMacBertTest` 默认跳过，启动两项本机服务后，单独运行该用例并通过 instrumentation 参数 `loopbackSession` 提供临时凭据。Room v2 通过显式迁移保留 M1-A 数据，Debug 应用 ID 仍为 `cn.shixin.diary.m1a`，安装名称为「拾心 M1-B」。

## M2 小猫伙伴本机联调

### USB 真机调试

真机通过 USB 连接电脑并允许 USB 调试后，用 `adb devices` 确认设备状态为 `device`。
使用 `.\gradlew.bat :app:installDebug -PshixinUsbDebug=true` 安装真机调试版，
再执行 `adb reverse tcp:18001 tcp:18001` 和 `adb reverse tcp:18002 tcp:18002`。
该构建通过手机回环地址访问电脑，拔掉 USB 后连接将中断；默认 Debug 构建仍用于模拟器。

情绪分析接口需要以 `python -B backend/emotion_api.py --port 18001 --model-url http://127.0.0.1:18010 --local-session` 启动，
MacBERT 模型包中的服务则以 `python serve.py --device cpu --port 18010` 启动。
首次使用需按前文签发情绪凭据，并填入 App。
聊天接口可在设置好 `DEEPSEEK_API_KEY` 后执行 `python -B backend/chat_api.py --port 18002`，
首次使用需先设置独立的 `SHIXIN_CHAT_SESSION_TOKEN` 并执行 `python -B backend/chat_api.py --issue-local-session`，
将该聊天凭据填入 App 的聊天设置。勿将 DeepSeek Key 填入聊天凭据栏。
`pair_chat.ps1` 的自动配对入口仅支持模拟器。

上述端口用于避开其他工程及打印软件可能占用的 8000、8002；不要据端口正在监听就判断拾心服务已运行。

伙伴聊天使用独立的 App 接口和聊天凭据。MacBERT 继续通过原有端口和凭据提供日记情绪分析。聊天历史存入同一个 Room 数据库的聊天表，首次升级从 v2 无损迁移到 v3。分析和聊天分别授权，示例对话不会写入聊天表。

1. 在 Windows PowerShell 7 从工程根目录运行下面的命令，按提示隐藏输入 DeepSeek API Key。首次启动会生成默认有效 **30 天**的聊天连接凭据并复制到剪贴板。服务仅监听本机回环地址。

   ```powershell
   .\backend\start_chat.ps1
   ```

2. 在 Debug 模拟器打开「设置 → AI 与隐私」，开启「伙伴聊天」，再点「填写聊天凭据」粘贴。首次访问本机服务时允许 Android 的本地网络权限。返回伙伴页，发送几条测试消息，再退出重开检查历史。发送失败后可以手动重试，原消息只保留一条。
3. 重启时再次运行启动脚本并输入 DeepSeek API Key。App 中的聊天凭据到期前可以一直沿用。需要提前换发时，停止服务后用 `.\backend\start_chat.ps1 -Rotate` 启动。Windows 上只保存聊天凭据的摘要和到期时间，文件在 `%LOCALAPPDATA%\ShixinDiary\chat-local-session.json`。真机的 Release 构建通过 `-PshixinChatApiUrl=https://项目域名` 指定 HTTPS 接口。


### 模拟器里直接填写 DeepSeek Key

安装 Debug 版后，可以用 `backend/pair_chat.ps1` 开启本机配对。脚本会直接打开拾心的「连接 DeepSeek」页面，在配对有效期内也可以从「设置 → AI 与隐私 → 伙伴聊天服务 → 连接 DeepSeek」重新打开。该脚本需要本机的 ADB、Python 和 OpenSSL，可分别通过 `-AdbPath`、`-PythonPath`、`-OpenSslPath` 指定路径。启动前请关闭旧的聊天服务。MacBERT 使用独立端口与凭据。

这条开通路径只用于连接到开发电脑的 Android 模拟器。一次性配对默认 15 分钟有效，Key 经 ADB 本机通道上的独立 TLS 连接提交给后端。后端用 DeepSeek 的模型列表接口验证后，把 30 天聊天凭据自动保存到 App 的安全存储。DeepSeek Key 由当前后端进程持有，重启后端时需要重新填写。配对结束后，可以在拾心「AI 与隐私」开启伙伴聊天。正式 APK 不包含该开通页面。[DeepSeek 模型列表接口](https://api-docs.deepseek.com/api/list-models/)

聊天契约为 `POST /api/v1/agent/chat`，包含请求 ID、会话 ID、当前消息、最多 5 轮成功的近期对话和受控的 `cat-v1` 人设。服务端在 [cat-v1](backend/cat-v1.txt) 管理人设，并限制请求频率、上下文长度和最大输出。模型 ID 和地址分别由 `DEEPSEEK_MODEL_ID` 和 `DEEPSEEK_BASE_URL` 配置。默认模型 ID 来源于 [DeepSeek 官方接口文档](https://api-docs.deepseek.com/api/create-chat-completion/)，实际权限需用团队账户确认。


请求与成功响应示例（均为测试内容）。

```json
{
  "request_id": "e248056b-1272-4760-8818-cafe78c017fa",
  "session_id": "f1ee3cc4-8722-4c20-936f-9cccade0f929",
  "message": "今天终于把作业写完啦",
  "recent_messages": [],
  "persona_version": "cat-v1"
}
```

```json
{
  "request_id": "e248056b-1272-4760-8818-cafe78c017fa",
  "status": "succeeded",
  "reply": "合上电脑的那一刻，是不是特别痛快？喵！",
  "model_id": "server-returned-model-id",
  "persona_version": "cat-v1"
}
```

错误响应包含 `error_code`，并在请求 ID 可读取时返回 `request_id`。App 凭据被拒绝时检查聊天设置，服务返回 429 时按 `Retry-After` 等待。用户点重试时沿用原请求 ID，服务端进程内缓存成功响应最多 30 分钟，Room 按同一条用户消息写入回复。

后端合同测试运行 `python -B -m unittest discover -s backend -v`。Android 数据库迁移和聊天恢复测试通过 `:app:connectedDebugAndroidTest` 运行。可选的 `ChatHttpTest` 需要显式传入 `chatFixtureSession`，只用于标明的本机测试替身。真实 DeepSeek 测试请使用没有私人内容的测试消息。
