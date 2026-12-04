# MacBERT 日记情绪训练与评估复现教程

本教程在一台 Linux GPU 主机上训练两份拾心情绪分类模型。第一份从原版 MacBERT 底座重训，第二份使用同一个底座并加入 54 条针对性日记。最后把发布版、同机基线和新增数据版放在同一套阈值下评分。Android 应用无需参与跑分。

## 1. 准备代码和 GPU 环境

在 GPU 主机上准备包含本教程、`experiments/emotion-domain/`、`backend/audit_emotion_thresholds.py` 和 `app/src/test/resources/emotion-*.tsv` 的这份仓库工作树。实验用 Linux x86_64、Python 3.10.8、NVIDIA RTX 6000D、驱动 595.91.07、PyTorch 2.8.0+cu128 和 Transformers 4.56.2。Python 路径可按主机环境调整。若 `python3.10` 在 PATH 中，可直接用它创建虚拟环境。代码块在同一个 Bash 会话中按顺序执行。

```bash
cd /path/to/ShixinDiary
export SHIXIN_PROJECT="$PWD"
export SHIXIN_WORK="$HOME/autodl-tmp/shixin-reproduction"
mkdir -p "$SHIXIN_WORK"

/root/miniconda3/bin/python -m venv "$SHIXIN_WORK/venv"
export SHIXIN_PY="$SHIXIN_WORK/venv/bin/python"
"$SHIXIN_PY" --version
nvidia-smi

"$SHIXIN_PY" -m pip install -r \
  "$SHIXIN_PROJECT/experiments/emotion-domain/requirements-linux-cu128.txt"
"$SHIXIN_PY" -m pip check
"$SHIXIN_PY" - <<'PY'
import torch
import transformers

assert torch.cuda.is_available(), "PyTorch 无法访问 CUDA"
assert torch.cuda.is_bf16_supported(), "当前 GPU 无法运行 BF16 训练"
x = torch.ones((16, 16), device="cuda", dtype=torch.bfloat16)
assert (x @ x)[0, 0].item() == 16
print(torch.__version__, torch.version.cuda, transformers.__version__, torch.cuda.get_device_name())
PY
```

依赖文件来自实测环境的 `pip freeze`。PyPI 下载慢时，可在相同的安装命令上加 `--index-url https://mirrors.aliyun.com/pypi/simple`，本次训练使用的就是该镜像。若探测失败，先检查驱动、GPU 是否分配给当前实例，以及打印的 PyTorch CUDA 版本。

## 2. 下载并校验两个模型包

GitHub 发布包提供原版训练脚本、原始虚构日记、标签和已发布的模型权重。Hugging Face 的 `hfl/chinese-macbert-base` 是两组训练共同使用的预训练底座。下面分别固定发布包散列和底座提交。可以先在本机下载这些公开文件，再通过 SFTP 上传到对应目录。 [拾心发布包](https://github.com/augenstern333/ShixinDiary/releases/tag/emotion_diary_v1) · [MacBERT 固定版本](https://huggingface.co/hfl/chinese-macbert-base/tree/a986e004d2a7f2a1c2f5a3edef4e20604a974ed1)

```bash
cd "$SHIXIN_WORK"
curl -fL --retry 3 -o shixin-emotion-v1.zip \
  https://github.com/augenstern333/ShixinDiary/releases/download/emotion_diary_v1/shixin-emotion-v1.zip
echo '02326b93515fb05386af503f80829f963bb8e335a82966c597d8b3cbd4140b4d  shixin-emotion-v1.zip' |
  sha256sum -c - && "$SHIXIN_PY" -m zipfile -e shixin-emotion-v1.zip package

mkdir -p base
revision=a986e004d2a7f2a1c2f5a3edef4e20604a974ed1
for file in config.json tokenizer.json tokenizer_config.json vocab.txt pytorch_model.bin; do
  curl -fL --retry 3 -o "base/$file" \
    "https://huggingface.co/hfl/chinese-macbert-base/resolve/$revision/$file" || break
done
```

服务器直连 Hugging Face 不通时，可用下面的 ModelScope 镜像代替上一段中的底座下载。本次训练下载后校验了权重和 tokenizer 的内容。

```bash
cd "$SHIXIN_WORK"
mkdir -p base
for file in config.json tokenizer.json tokenizer_config.json vocab.txt pytorch_model.bin; do
  curl -fL --retry 3 -o "base/$file" \
    "https://www.modelscope.cn/api/v1/models/dienstag/chinese-macbert-base/repo?Revision=master&FilePath=$file" || break
done
```

无论下载来源，进入下一步前确认下面五项均显示 `OK`。

```bash
cd "$SHIXIN_WORK"
sha256sum -c <<'SHA'
648c8a2b51c12551f94bae19a66c21a59c9bd8aa0ebb99f2a0af7236cdb99daa  base/config.json
53ff61207898738bbdc000f38abebef01041c8d23b6270c11855fc692d0a3ad6  base/tokenizer.json
61785aeaba176fba6d6489f27dccfd2ddee6aee2af0e590451cab7d8b57e0874  base/tokenizer_config.json
45bbac6b341c319adc98a532532882e91a9cefc0329aa57bac9ae761c27b291c  base/vocab.txt
db0506d985574b80c33eec1cf13bd4c130585568753175871095ca13dbad9e23  base/pytorch_model.bin
SHA
```

## 3. 数据划分与训练设置

| 数据 | 用途 |
| --- | --- |
| 发布包 `scenarios.txt` | 180 条训练、72 条验证和 72 条测试。普通行是训练，`\|` 开头是验证，`>` 开头是测试 |
| [training-additions.tsv](../experiments/emotion-domain/training-additions.tsv) | 54 条新增训练样例。14 类情绪各 3 条，另有 12 条「无明显情绪」，覆盖转述、否定和引语 |
| [emotion-challenge.tsv](../app/src/test/resources/emotion-challenge.tsv) | 上一轮的 48 条挑战样例，用于检查已发现的问题 |
| [frozen-test.tsv](../experiments/emotion-domain/frozen-test.tsv) | 本次训练前冻结的 32 条新样例，16 种推理结果各 2 条 |

脚本把新增文本追加为普通训练行，检查文本重复，并确认两组原始验证和测试数据完全一致。原训练脚本给每条训练文本增加 4 种带客观叙述的变体。基线从 180 条扩展到 900 条，新增数据版从 234 条扩展到 1,170 条。两组都从同一个 MacBERT 底座初始化 15 类分类头，做全量参数微调。

训练固定随机种子 `20261127`，每组跑 8 轮。最长输入为 160 token，batch size 为 24，采用交叉熵、AdamW 学习率 `3e-5`、权重衰减 `0.01`、10% 线性 warmup、梯度裁剪 `1.0` 和 BF16 混合精度。按原始验证集上应用拒判前的 Macro-F1 保存最佳 epoch。新增样例改变了训练规模、每轮更新步数和类别配比，这次对照衡量的是这套增广的整体效果。

## 4. 启动训练并读取结果

```bash
cd "$SHIXIN_PROJECT"
set -o pipefail
"$SHIXIN_PY" -u experiments/emotion-domain/run.py \
  --package "$SHIXIN_WORK/package" \
  --base "$SHIXIN_WORK/base" \
  --out "$SHIXIN_WORK/result" 2>&1 | tee "$SHIXIN_WORK/experiment.log"
```

如果要重复实验，把 `--out` 换成新目录。脚本会保护已有输出。SSH 连接容易中断时，可在 `tmux` 或 `screen` 会话内执行。

- `result/baseline/` 和 `result/augmented/` 保存最优权重、验证集调出的阈值、各轮训练记录以及发布测试集预测。
- `result/baseline.log`、`result/augmented.log` 保存训练终端日志。
- `result/augmented-scenarios.txt` 是实际传给增广组的文本文件。
- `result/comparison.json` 是三份权重的统一口径评分，包含数据散列、逐类 F1、按样例类型的统计和混淆项。

训练后在 CPU 上比较。三份模型统一用宽 160 token、重叠 32 token 的滑窗预测，具体情绪最低分为 30%，「无明显情绪」最低分为 45%，第一名需领先第二名 45 个百分点。正式对照以 `comparison.json` 为准。各训练目录的 `evaluation.json` 使用其验证集自行调出的阈值，可用于复查原训练流程。

Macro-F1 对 16 种推理结果等权平均。「无法判断」由推理规则输出，没有第 16 个训练类别。覆盖率是输出具体情绪或「无明显情绪」的比例，准确率使用整个测试集作为分母。

## 5. 同阈值实测结果

| 测试集 | 发布版 Macro-F1 | 同机重训基线 Macro-F1 | 新增数据版 Macro-F1 |
| --- | ---: | ---: | ---: |
| 发布短测试，72 条 | 80.50% | 80.14% | 78.90% |
| 发布长文本压力测试，72 条 | 80.50% | 81.20% | 82.34% |
| 旧挑战集，48 条 | 70.06% | 70.06% | 81.25% |
| 新冻结测试，32 条 | 49.68% | 54.72% | 75.28% |

同机基线选中了第 5 轮，拒判前验证集 Macro-F1 为 88.26%。新增数据版选中了第 4 轮，拒判前验证集 Macro-F1 为 94.92%。新增数据版在新冻结测试上判对 25/32 条，同机基线判对 19/32 条，两组覆盖率都是 78.12%。上下文对照从 8/14 提高到 12/14，隐含表达两组都是 10/14。新冻结集的否定样例从错到对，转述样例仍判错。旧挑战集的隐含表达从 7/14 提高到 9/14，但三个预期「无法判断」的样例都未被拒判。

新增数据版在两套面向日记的挑战集上有提升，发布短测试下降 1.24 个百分点（相对同机基线）。训练和两套挑战样例均为虚构文本，由同一人编写和标注。本次只跑了一个随机种子，新冻结集每种结果仅有 2 条，适合定位错误和比较这两组训练，真实日记表现仍需另约标注验证。跨 GPU、驱动或依赖版本复跑时，最优轮次和边界样例的判断可能变化。

## 6. 用候选权重试跑一条新日记

```bash
"$SHIXIN_PY" "$SHIXIN_WORK/package/emotion.py" \
  --model "$SHIXIN_WORK/result/augmented/model" \
  --device cpu \
  --text '我把新做的沙拉装好，下午送到前台冰箱里。'
```

这条命令会读取权重目录的 `inference.json`，使用新增数据版在原验证集上选出的阈值，具体情绪最低分 40%、无明显情绪最低分 45%、领先差距 6 个百分点。第 5 节的对比统一使用第 4 节的发布阈值。应用选用候选权重和阈值之前，先在独立标注的日记上复核覆盖率及误判率。

本次候选权重目录位于训练机的 `/root/autodl-tmp/shixin-macbert/domain-experiment/experiment-output/augmented/model/`。取回时复制整个目录，里面含权重、分词器、标签表和推理配置。

## 7. CPU 对照多窗口情绪证据

[长日记测试集](../experiments/emotion-domain/window-conflicts.tsv)包含 20 条手写虚构日记。每条都实际切成两个窗口，涵盖他人情绪转述、情绪随时间变化、否定和混合情绪。文本由人工撰写的情绪片段和客观叙述组合而成，集中考察跨窗口判断。所有方法和参数在跑分前固定。

脚本截取发布版滑窗推理本来就计算的窗口分数，对同一批分数做三种处理。原汇总给「无明显情绪」得分低的窗口较大权重。窗口加权在原权重上乘以 `0.25 + 0.75 × 窗口内前两名分差`。分歧排序以加权 Jensen–Shannon 散度衡量各窗口的分布差异，从原判定余量中减去归一化散度。判定余量取最高分类分数距离最低门槛、以及前两名分差距离分差门槛两者中的较小值。分歧排序保留原汇总的首选标签。

```bash
cd "$SHIXIN_PROJECT"
"$SHIXIN_PY" -B experiments/emotion-domain/compare_windows.py \
  --package "$SHIXIN_WORK/package" \
  --out "$SHIXIN_WORK/windows-published.json"

"$SHIXIN_PY" -B experiments/emotion-domain/compare_windows.py \
  --package "$SHIXIN_WORK/package" \
  --checkpoint "$SHIXIN_WORK/result/augmented/model" \
  --out "$SHIXIN_WORK/windows-augmented.json"
```

同覆盖率比较对每份权重保留与原汇总相同的输出条数，各方法分别按自己的判定余量排序。误判数只统计输出了具体情绪或「无明显情绪」的样例，整体准确率按 20 条计算，包含正确输出「无法判断」的样例。

| 权重 | 输出条数 | 原汇总误判 | 窗口加权误判 | 分歧排序误判 |
| --- | ---: | ---: | ---: | ---: |
| 发布版 | 4/20 | 4 | 4 | 4 |
| 新增数据版 | 6/20 | 2 | 1 | 2 |

新增数据版的窗口加权在同覆盖率下让整体准确率从 **25% 升至 30%**。具体变化是把一条误判为感动的喜爱样例交给拒判，并判对一条原先拒判的悲伤样例。直接使用发布版门槛时，新增数据版的窗口加权输出 9 条，仍误判 2 条，整体准确率为 40%。发布版权重在同覆盖率下没有改善，两个权重的分歧排序也都没有减少误判。20 条合成长日记的结果只支持把窗口加权留作候选，产品推理继续使用原汇总。

## 8. 说话人和否定的成对训练

[训练对照表](../experiments/emotion-domain/paired-training.tsv)有 24 个训练场景，转述和否定各 12 个。每行提供一条作者明确表达情绪的日记、一条使用同场景和情绪线索的对照日记，以及一条独立的客观叙述。对照日记改为他人的情绪或明确否定作者的情绪，作者没有表达其他可判定的心情。两种无情绪样例都标为「无明显情绪」。

三组都从同一 MacBERT 底座训练。共同基线沿用第 3 节的 234 条样例。普通增量组加入 24 条情绪日记和 24 条独立客观叙述，成对组加入同样的 24 条情绪日记和 24 条同场景的对照日记。两个增量组的每类样本数相同，扩写前都是 282 条，按原脚本扩写后都是 1,410 条。训练种子、原验证集、训练轮数和推理阈值沿用前面的设置。

[成对冻结测试集](../experiments/emotion-domain/paired-frozen-test.tsv)有 24 个新场景、48 条日记，两个变体都留在测试集。整对判对要求一条正确输出作者的情绪，另一条输出「无明显情绪」。「无法判断」在这套测试中单独计数。对照表和冻结测试均为手写的虚构日记，含为保持句意自然而补充的上下文。

```bash
cd "$SHIXIN_PROJECT"
"$SHIXIN_PY" -u -B experiments/emotion-domain/compare_pairs.py \
  --package "$SHIXIN_WORK/package" \
  --base "$SHIXIN_WORK/base" \
  --out "$SHIXIN_WORK/paired-result"
```

`pair-comparison.json` 包含整对判对数、转述和否定各自的成绩、无情绪样例被错判为具体情绪的次数及逐对预测。回归测试继续用发布版阈值，比较既有测试集的 Macro-F1、准确率和覆盖率。三个模型分别写入 `common/model`、`ordinary/model` 和 `contrast/model`。

三组训练都已生成 `evaluation.json`、评估阶段中断时，在同一命令末尾加上 `--evaluate-existing`。脚本会核对保存在输出目录的训练输入，再用已有权重完成 CPU 评估。

### 成对实验实测结果

| 冻结测试指标 | 共同基线 | 普通增量组 | 成对组 |
| --- | ---: | ---: | ---: |
| 整对判对 | 4/24 | 7/24 | 24/24 |
| 转述整对判对 | 1/12 | 4/12 | 12/12 |
| 否定整对判对 | 3/12 | 3/12 | 12/12 |
| 作者的具体情绪判对 | 22/24 | 19/24 | 24/24 |
| 无情绪样例错判为具体情绪 | 15/24 | 9/24 | 0/24 |
| 无情绪样例返回「无法判断」 | 5/24 | 8/24 | 0/24 |

| 旧测试 Macro-F1 | 共同基线 | 普通增量组 | 成对组 |
| --- | ---: | ---: | ---: |
| 发布短测试 | 78.90% | 62.05% | 85.19% |
| 发布长文本压力测试 | 82.34% | 62.93% | 82.80% |
| 48 条旧挑战集 | 81.25% | 50.77% | 77.80% |
| 32 条旧冻结集 | 75.28% | 55.48% | 85.21% |
| 20 条多窗口文本 | 18.28% | 25.22% | 59.52% |

同样的情绪样例和标签配比下，成对组比普通增量组多判对 17 对。共同基线、普通增量组和成对组分别选中第 4、第 2、第 4 轮。旧挑战集的 Macro-F1 下降 3.45 个百分点，相比共同基线，旧冻结集的两条预期「无法判断」样例从两条都拒判变为两条都给出明确判断。成对组在上述三套含「无法判断」真值的旧挑战集、旧冻结集和多窗口文本中，未正确拒判任何一条此类样例。

成对测试验证的是明显转述和明确否定。样例为单人编写和标注的虚构日记，本次使用单个随机种子。成对权重可作为后续候选，混合情绪和证据不足时的拒判仍需要独立验证。本次权重目录位于训练机的 `/root/autodl-tmp/shixin-macbert/domain-experiment/paired-output/contrast/model/`。

## 9. 用 CPU 校准成对组的拒判门槛

固定第 8 节的成对组权重。新增[校准集](../experiments/emotion-domain/rejection-calibration.tsv)和[冻结验收集](../experiments/emotion-domain/rejection-frozen-test.tsv)各 24 条手写虚构日记。每套包含 5 条混合情绪、5 条证据不足、8 条隐含但可判定的情绪、4 条明确自述和 2 条无明显情绪。校准和验收场景不同，与成对训练文本也无完全重复。

原规则使用发布门槛。三种候选分别按最高类别分、前两名分差、归一化低熵分数排序，优先接受分数最高的样例。三种候选共享同一个首选类别。候选门槛在校准集上对齐原规则的覆盖率，按输出中的误判数选方法，平手保留原规则。冻结集既评估直接应用校准门槛的结果，也按原规则的输出条数做同覆盖率比较。后者衡量排序能力，实际部署时仍使用校准集选定的门槛。

```bash
cd "$SHIXIN_PROJECT"
"$SHIXIN_PY" -B experiments/emotion-domain/calibrate_rejection.py \
  --package "$SHIXIN_WORK/package" \
  --checkpoint "$SHIXIN_WORK/paired-result/contrast/model" \
  --out "$SHIXIN_WORK/rejection-report.json"
```

校准集原规则覆盖 21/24 条，误判 9 条。三种候选在同样覆盖率下也各误判 9 条，因此校准选择原规则。

| 冻结集同覆盖率结果 | 明确输出 | 明确输出中的误判 | 正确拒判 | 整体判对 |
| --- | ---: | ---: | ---: | ---: |
| 原规则 | 18/24 | 7 | 3/10 | 14/24 |
| 最高分 | 18/24 | 7 | 3/10 | 14/24 |
| 前两名分差 | 18/24 | 7 | 3/10 | 14/24 |
| 低熵排序 | 18/24 | 6 | 4/10 | 16/24 |

直接用校准集得到的低熵门槛时，冻结集输出 19/24 条，误判仍为 7 条。四种规则用各自固定门槛复跑说话人和否定测试，均判对 24/24 对。低熵排序在这套冻结集上的同覆盖率差异只有 1 条误判，且校准集未显示同覆盖率收益，保留原规则。

原规则的 7 条误判都是把应拒判的日记判成具体情绪。其中两条混合情绪的最高原始分分别为 97.29% 和 96.64%，说明仍存在高分错判。后续训练可检验增加混合情绪和证据不足样例后，模型能否在覆盖率相近时识别这些情况。
