# MacBERT 16 类情绪分析

Android 仍调用项目的情绪分析 API。模型服务识别 15 个原有标签和新增的 `uncertain`。最高分为 `uncertain` 时返回「暂时无法判断」。具体情绪与第二名的分差低于 0.05 时也会返回该状态。

## 准备模型并启动

使用 Python 3.10。将模型包 `shixin-emotion-abstain-v1.zip` 解压到本机。其 SHA-256 为 `4e3e310ddfa25338403ea2005ebe546491512b92be3a4bf222a89c7773a131a7`。模型权重独立于 Git 源码，需要从交付的模型包取得。

从项目根目录运行下面的命令，将模型路径改成包含 `model.safetensors` 和 `inference.json` 的解压目录。启动器复用本机已有的情绪服务连接凭据。若尚未配对，按主 README 的「情绪分析」流程创建本地凭据。

```powershell
python -m pip install -r backend/macbert/requirements.txt
.\backend\start_emotion.ps1 -ModelDirectory 'D:\path\to\model'
```

默认 App API 在电脑的 `127.0.0.1:18101`，模型服务在 `127.0.0.1:18110`。USB 联调时为启动器加 `-DeviceSerial <adb devices 中的序列号>`，手机端的 `http://127.0.0.1:18001` 会转发到电脑的 18101。访问 `http://127.0.0.1:18101/api/v1/health` 应看到 `emotion_diary_abstain_v1`。

MacBERT 服务使用 FastAPI。启动后在浏览器打开 http://127.0.0.1:18110/docs，展开 POST /v1/emotion/predict 并输入带 text 字段的 JSON。模型服务接受最多 10 个同时在途的推理请求，超出时返回 503 MODEL_BUSY。若 18110 仍由旧模型进程占用，可用启动器的 -ModelPort 和 -ApiPort 启动一套新端口，再访问相应模型端口的 /docs。

原 72 条固定测试样本上答对 53 条。边界集的 24 条乱码及无关问题中，正确拒识 23 条。36 条含蓄情绪日记中，判对 21 条，误拒 1 条。模型包内含评估报告及边界对比。

[鲁棒性与泛化性测试报告](../../docs/情绪识别鲁棒性与泛化性测试报告.md) 提供新增场景样本、配对扰动、语言边界结果和复现命令。
