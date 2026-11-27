# 拾心日记情绪分类模型

`emotion_diary_v1` 是从 HFL 中文 MacBERT 微调的单标签分类模型。提供 14 个主要情绪、`no_clear_emotion` 和 `uncertain`。后两种状态的 `primary_emotion` 为 `null`。标签 ID、代码和中文名称见 `release/model/labels.json`。委屈的接口代码采用 `hurt_unfairness`。

模型是课程联调基线。训练、验证和测试均使用为此次实验编写的虚构日记。逐类指标、混淆矩阵、验证集阈值和两种长度的测试结果在 `evaluation.json`。需要用项目组独立标注的日记验证真实使用表现。

底座为哈尔滨工业大学与科大讯飞联合实验室发布的 HFL MacBERT。此版本对其进行了日记情绪任务微调，交付包保存为 FP16 权重。与训练权重的比对结果见 `release_verification.json`。底座许可证见 `LICENSE-MacBERT.txt`。

## 快速推理

训练环境使用 Python 3.10、PyTorch 2.8.0+cu128 和 RTX PRO 6000 Blackwell。使用 CPU 推理时可从 [PyTorch 官方安装页](https://pytorch.org/get-started/locally/) 选择 2.8.0 的 CPU 构建。使用 GPU 时按显卡驱动选对应构建。安装其余依赖后在解压目录运行以下命令。

```text
python -m pip install -r requirements.txt
python emotion.py --device cpu --text "把项目最后一处修好，心里终于踏实了。"
python serve.py --device cpu --port 8000
```

调试服务绑定 `127.0.0.1`。启动后可访问 `GET /health`；Android 模拟器可向 `http://10.0.2.2:8000/v1/emotion/predict` POST UTF-8 JSON，正文放在 `text` 字段。对象返回 `model_version`、`status`、`primary_emotion`、`display_name`、`confidence`。空正文会返回 HTTP 400。接口的 `confidence` 是聚合后的原始模型分数，低分或类别分差小于阈值时返回 `uncertain`；该分数未经概率校准。

每窗口 160 token（含特殊 token）、窗口重叠 32 token。推理扫描全部窗口，提高带情绪证据的窗口对整篇结果的权重。HTTP 服务接受的整个 UTF-8 请求体最大为 128 KiB，超过时返回 HTTP 413。CLI 接受 UTF-8 文件，例如 `python emotion.py --file diary.txt`。

## 复现训练

`scenarios.txt` 按标签分节。普通行是训练场景，`|` 开头为验证集，`>` 开头为冻结测试集。训练脚本只扩写训练样本。将 [hfl/chinese-macbert-base](https://huggingface.co/hfl/chinese-macbert-base/tree/main) 的 `config.json`、`tokenizer.json`、`tokenizer_config.json`、`vocab.txt` 和 `pytorch_model.bin` 下载到本地 `base/`。使用支持 BF16 的 CUDA GPU 运行：

```text
python train.py --base base --scenarios scenarios.txt --out reproduced --epochs 8
```

`test_predictions.json` 和 `long_predictions.json` 含逐条测试结果。长文本压力测试复用短测试集的情绪句，添加客观的长前缀，单独观察文末线索是否被保留。混淆矩阵的行是实际标签，列是预测标签。
