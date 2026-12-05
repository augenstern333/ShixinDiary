package cn.shixin.diary

internal enum class DiaryEmotionSource { MANUAL, SELF_REPORT, MODEL, POLARITY_RULE }

internal enum class DiaryPolarity(val title: String, val symbol: String) {
    POSITIVE("偏正向", "↗"), NEGATIVE("偏负向", "↘")
}

internal val polarityBucketTitles = listOf(
    DiaryPolarity.POSITIVE.title, DiaryPolarity.NEGATIVE.title,
    "平静", "无明显情绪", "倾向不确定", "未分析"
)

private fun EmotionLabel.polarity(): DiaryPolarity? = when (this) {
    EmotionLabel.JOY, EmotionLabel.SATISFACTION, EmotionLabel.MOVED,
    EmotionLabel.AFFECTION -> DiaryPolarity.POSITIVE

    EmotionLabel.SADNESS, EmotionLabel.ANXIETY, EmotionLabel.ANGER, EmotionLabel.HURT,
    EmotionLabel.LONELINESS, EmotionLabel.GUILT -> DiaryPolarity.NEGATIVE

    else -> null
}

internal data class EffectiveDiaryEmotion(
    val status: InferenceStatus? = null,
    val label: EmotionLabel? = null,
    val source: DiaryEmotionSource? = null,
    val modelConfidence: Double? = null,
    private val expressionPolarity: DiaryPolarity? = null
) {
    val polarity: DiaryPolarity? get() = expressionPolarity ?: label?.polarity()
    val polaritySource: DiaryEmotionSource?
        get() = if (expressionPolarity != null) DiaryEmotionSource.POLARITY_RULE else polarity?.let { source }
    val badgeTitle: String get() = expressionPolarity?.title ?: title

    val polarityTitle: String
        get() = polarity?.title ?: when {
            label == EmotionLabel.CALM -> "平静"
            status == InferenceStatus.NO_CLEAR -> "无明显情绪"
            status == null -> "未分析"
            else -> "倾向不确定"
        }

    val title: String
        get() = when (status) {
            InferenceStatus.PREDICTED -> label?.title ?: "未分析"
            InferenceStatus.NO_CLEAR -> "无明显情绪"
            InferenceStatus.UNCERTAIN -> if (expressionPolarity != null) "具体情绪不确定" else "无法判断"
            null -> "未分析"
        }
}

internal fun EmotionOverview?.effectiveEmotion(body: String): EffectiveDiaryEmotion {
    when (this?.correction) {
        "SET_EMOTION" -> return EffectiveDiaryEmotion(
            InferenceStatus.PREDICTED, EmotionLabel.fromCode(correctedEmotion), DiaryEmotionSource.MANUAL
        )
        "MARK_NO_CLEAR" -> return EffectiveDiaryEmotion(InferenceStatus.NO_CLEAR, source = DiaryEmotionSource.MANUAL)
    }
    val report = EmotionSelfReport.read(body)
    report.label?.let {
        return EffectiveDiaryEmotion(InferenceStatus.PREDICTED, it, DiaryEmotionSource.SELF_REPORT)
    }
    val status = InferenceStatus.entries.firstOrNull { it.wire == this?.inferenceStatus }
    val modelLabel = EmotionLabel.fromCode(this?.primaryEmotion).takeIf { status == InferenceStatus.PREDICTED }
    if (modelLabel != null) {
        return EffectiveDiaryEmotion(status, modelLabel, DiaryEmotionSource.MODEL, this?.confidence)
    }
    report.polarity?.let {
        return EffectiveDiaryEmotion(InferenceStatus.UNCERTAIN, expressionPolarity = it)
    }
    return EffectiveDiaryEmotion(status, source = if (status != null) DiaryEmotionSource.MODEL else null)
}

private data class TextEmotion(val label: EmotionLabel? = null, val polarity: DiaryPolarity? = null)

private object EmotionSelfReport {
    private val labels = EmotionLabel.entries.associateBy(EmotionLabel::title) + mapOf(
        "开心" to EmotionLabel.JOY, "高兴" to EmotionLabel.JOY,
        "难过" to EmotionLabel.SADNESS, "伤心" to EmotionLabel.SADNESS, "生气" to EmotionLabel.ANGER,
        "困惑" to EmotionLabel.CONFUSION, "迷茫" to EmotionLabel.CONFUSION,
        "想睡觉" to EmotionLabel.FATIGUE, "想睡" to EmotionLabel.FATIGUE,
        "困" to EmotionLabel.FATIGUE, "累" to EmotionLabel.FATIGUE, "疲惫" to EmotionLabel.FATIGUE
    )
    private val word = labels.keys.joinToString("|", prefix = "(", postfix = ")", transform = Regex::escape)
    private const val now = "(?:今天|现在|此刻|这会儿)"
    private const val connector = "(?:但|不过|反而|只是|其实|所以)?"
    private const val emphasis = "(?:真的|确实|就是|还是|也){0,3}"
    private const val degree = "(?:好|太|很|非常|特别|有些|有点|挺|十分)"
    private const val ending = "(?:了|啊|呀|呢|哇|诶){0,3}"

    private val firstPerson = Regex("""$connector\s*$now?我$now?\s*$emphasis(?:感到|感觉|觉得)?$degree?$word$ending""")
    private val impliedPerson = Regex("""$connector\s*$now?\s*$emphasis$degree$word$ending""")
    private val clause = Regex("""([^。！？!?；;，,\r\n]+)([。！？!?；;，,\r\n]?)""")
    private val quotation = Regex("""[“”‘’"「」『』]|(?:说|写|问|回答|表示)(?:道|着)?\s*[:：\r\n]""")
    private val thirdPerson = Regex("""^(?:今天|现在|明天|昨天)?(?:他|她|朋友|同学|同事|别人|室友|家人|妈妈|爸爸)""")
    private val hypothetical = Regex("如果|要是|假如|巴不得")
    private val cheer = Regex("""(?:哇|啊)?(?:好耶|耶|太棒了|真棒|太好了|太赞了)(?:啊|呀|哇)?""")
    private val unfavorable = listOf(
        "不好玩", "不太好玩", "不怎么好玩", "太痛苦", "好痛苦", "很痛苦", "真痛苦",
        "心都凉了", "受不了了", "撑不住了", "烦死了", "太糟了", "真糟糕", "糟透了"
    )
    private val favorable = listOf("真的好好玩", "好好玩", "特别好玩", "非常好玩", "太好玩", "很好玩", "挺好玩", "好玩")
    private val experience = Regex("""(.{0,15}?)(${(unfavorable + favorable).joinToString("|")})$ending""")
    private val indirectPrefix = Regex("说|告诉|听说|转述|写|读到|台词|问|觉得他|觉得她|他觉得|她觉得|不|没|以为|想象|好像|会不会")
    private val earlier = Regex("昨天|前天|昨晚|上周|上个月|去年|以前|曾经|当时|那天|刚才")
    private val currentTime = Regex(now)
    private val resolved = Regex("""(?:今天|现在|后来|这会儿)(?:已经|其实|感觉|真的)*(?:好多了|好些了|没事了|不再|不那么|不怎么|不$word)""")
    private val irony = Regex("笑死|才怪|呵呵|又蓝屏|又崩了")
    private val deniedLabel = Regex("""(?:我)?(?:并)?不是$degree?$word""")
    private val contrastedLabel = Regex("""(?:而是|是)$degree?$word$ending""")

    fun read(body: String): TextEmotion {
        if (body.isBlank() || quotation.containsMatchIn(body) || resolved.containsMatchIn(body)) return TextEmotion()
        val parts = clause.findAll(body).toList()
        val allowImplied = parts.none { thirdPerson.containsMatchIn(it.groupValues[1].trim()) }
        val mentionsEarlier = earlier.containsMatchIn(body)
        val ironic = irony.containsMatchIn(body)
        val allowPolarity = !hypothetical.containsMatchIn(body)
        val found = mutableSetOf<EmotionLabel>()
        val directions = mutableSetOf<DiaryPolarity>()
        for ((index, part) in parts.withIndex()) {
            val stop = part.groupValues[2]
            if (stop == "？" || stop == "?") continue
            val text = part.groupValues[1].trim()
            if (mentionsEarlier && !currentTime.containsMatchIn(text)) continue
            val previous = parts.getOrNull(index - 1)?.groupValues?.get(1)?.trim().orEmpty()
            val match = firstPerson.matchEntire(text)
                ?: if (allowImplied) {
                    impliedPerson.matchEntire(text)
                        ?: contrastedLabel.matchEntire(text)?.takeIf { deniedLabel.matches(previous) }
                } else null
            val label = match?.let { labels[it.groupValues[1]] }
            if (label != null && !(label.polarity() == DiaryPolarity.POSITIVE && ironic)) found.add(label)
            if (allowPolarity && (allowImplied || text.startsWith("我"))) {
                val direction = readPolarity(text)
                if (direction != null && !(direction == DiaryPolarity.POSITIVE && ironic)) directions.add(direction)
            }
        }

        if (found.size > 1 || directions.size > 1) return TextEmotion()
        val label = found.singleOrNull()
        val direction = directions.singleOrNull()
        if (label != null) {
            val labelDirection = label.polarity()
            return if (direction != null && labelDirection != null && direction != labelDirection) TextEmotion()
            else TextEmotion(label = label)
        }
        return TextEmotion(polarity = direction)
    }

    private fun readPolarity(text: String): DiaryPolarity? {
        if (cheer.matches(text)) return DiaryPolarity.POSITIVE
        val match = experience.matchEntire(text) ?: return null
        val prefix = match.groupValues[1]
        val phrase = match.groupValues[2]
        if (indirectPrefix.containsMatchIn(prefix) || thirdPerson.containsMatchIn(prefix)) return null
        if (phrase == "心都凉了" && (prefix.endsWith("手") || prefix.endsWith("脚"))) return null
        return if (phrase in unfavorable) DiaryPolarity.NEGATIVE else DiaryPolarity.POSITIVE
    }
}
