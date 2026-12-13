package cn.shixin.diary

import java.time.LocalDate

internal fun demoDiaries(today: LocalDate): List<Entry> {
    fun sample(
        daysAgo: Long, title: String, body: String, mood: Mood,
        emotionCode: String, tags: List<String> = emptyList()
    ) =
        Entry(
            id = "demo-diary-$daysAgo",
            title = title,
            body = body,
            date = today.minusDays(daysAgo),
            mood = mood,
            tags = tags,
            images = emptyList(),
            contentVersion = 0,
            contentHash = "",
            isSample = true,
            demoEmotionCode = emotionCode
        )

    return listOf(
        sample(
            0, "忙碌但充实的一天",
            "今天终于把拖了很久的报告改完了。虽然过程有点累，但完成的时候特别有成就感！\n" +
                "下午去图书馆看了一会儿书，窗外阳光很暖，整个人都放松了不少。",
            Mood.CALM, EmotionLabel.SATISFACTION.code, listOf("学习", "日常")
        ),
        sample(
            1, "一个放松又充电的周末",
            "看了喜欢的电影，出来时天还亮着。沿着小路慢慢走回家，整个人都轻松了。",
            Mood.HAPPY, EmotionLabel.JOY.code, listOf("生活")
        ),
        sample(
            2, "有点疲惫的一天",
            "工作有点多，脑袋快转不动了。晚上给自己热了杯牛奶，决定早点休息。",
            Mood.TIRED, InferenceStatus.NO_CLEAR.wire
        ),
        sample(
            3, "意外的小惊喜",
            "收到了好久没联系的朋友的消息，心里暖暖的。约好了下周见面。",
            Mood.CALM, EmotionLabel.MOVED.code
        )
    )
}

internal fun Entry.demoAnalysisTitle(): String? {
    if (!isSample) return null
    return when (demoEmotionCode) {
        InferenceStatus.NO_CLEAR.wire -> "无明显情绪"
        else -> EmotionLabel.fromCode(demoEmotionCode)?.title
    }
}

internal fun List<Entry>.withDemoDiaries(samples: List<Entry>): List<Entry> =
    if (samples.isEmpty()) this else (this + samples).sortedByDescending(Entry::date)

internal fun List<Entry>.matchDemoDiaries(query: String): List<Entry> {
    val keyword = query.trim()
    return filter { it.title.contains(keyword, ignoreCase = true) || it.body.contains(keyword, ignoreCase = true) }
}

internal data class ReviewMoodSummary(val counts: Map<Mood, Int>, val unmarkedCount: Int) {
    val markedCount: Int get() = counts.values.sum()
}

internal data class ReviewRecords(
    val entries: List<Entry>,
    val samplesAvailable: Boolean
) {
    val sampleCount: Int get() = entries.count(Entry::isSample)
    val recordedDayCount: Int get() = entries.map(Entry::date).toSet().size

    // 总篇数按条计数，记录天数按日期去重。手选心情和情绪分析结果分别汇总。
    fun moodSummary(records: List<Entry> = entries): ReviewMoodSummary {
        val moods = records.mapNotNull(Entry::mood)
        return ReviewMoodSummary(moods.groupingBy { it }.eachCount(), records.size - moods.size)
    }

    fun completedModelCount(outcomes: Map<String, EmotionOverview>): Int = entries.count { entry ->
        val outcome = outcomes[entry.id]
        !entry.isSample && outcome?.inferenceStatus != null &&
            outcome.contentVersion == entry.contentVersion && outcome.contentHash == entry.contentHash
    }

    fun polarityBuckets(
        outcomes: Map<String, EmotionOverview>, records: List<Entry> = entries
    ): Map<String, Int> = records.groupingBy { entry ->
        if (entry.isSample) {
            val label = EmotionLabel.fromCode(entry.demoEmotionCode)
            when {
                label != null -> EffectiveDiaryEmotion(InferenceStatus.PREDICTED, label).polarityTitle
                entry.demoAnalysisTitle() == "无明显情绪" -> "无明显情绪"
                else -> "未分析"
            }
        } else entry.effectiveDiaryEmotion(outcomes).polarityTitle
    }.eachCount()

    fun emotionBuckets(outcomes: Map<String, EmotionOverview>, records: List<Entry> = entries): Map<String, Int> {
        val (samples, personal) = records.partition(Entry::isSample)
        val counts = personal.emotionBuckets(outcomes).toMutableMap()
        for (sample in samples) {
            val title = sample.demoAnalysisTitle() ?: "未分析"
            counts[title] = counts.getOrDefault(title, 0) + 1
        }
        return counts
    }
}

internal fun selectReviewRecords(
    personal: List<Entry>,
    samples: List<Entry>,
    from: LocalDate,
    until: LocalDate,
    onlyPersonal: Boolean
): ReviewRecords {
    val personalInPeriod = personal.filter { it.date >= from && it.date < until }
    val samplesInPeriod = samples.filter { it.date >= from && it.date < until }
    val records = if (onlyPersonal) personalInPeriod else personalInPeriod.withDemoDiaries(samplesInPeriod)
    return ReviewRecords(records, samplesAvailable = samplesInPeriod.isNotEmpty())
}
