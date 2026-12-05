package cn.shixin.diary

import java.time.LocalDate
import java.util.UUID

internal data class PartnerMoodSignal(val label: EmotionLabel, val corrected: Boolean, val confidence: Double?)
internal data class PartnerCarePrompt(val key: String, val text: String)

internal fun careTopic(signals: List<PartnerMoodSignal>): EmotionLabel? {
    val eligible = signals.filter {
        it.label in setOf(EmotionLabel.SADNESS, EmotionLabel.ANXIETY, EmotionLabel.LONELINESS)
    }
    return eligible.firstOrNull { it.corrected }?.label
        ?: eligible.filter { (it.confidence ?: 0.0) >= 0.8 }
            .groupBy(PartnerMoodSignal::label).entries.firstOrNull { it.value.size >= 2 }?.key
        ?: signals.firstOrNull {
            it.label == EmotionLabel.JOY && (it.corrected || (it.confidence ?: 0.0) >= 0.90)
        }?.label
}

internal fun localCatGreeting(day: LocalDate, hasChatted: Boolean): String {
    if (hasChatted) return "继续聊聊？"
    val lines = listOf(
        "来坐会儿？",
        "喵，我在听。",
        "想聊什么？",
        "本猫陪你。"
    )
    return lines[Math.floorMod(day.toEpochDay(), lines.size.toLong()).toInt()]
}

internal fun greetingTurn(signals: List<PartnerMoodSignal>): ChatTurn {
    val labels = signals.map { it.label.title }.distinct().joinToString("、")
    return ChatTurn(sessionId = UUID.randomUUID().toString(), requestId = UUID.randomUUID().toString(),
        message = "你要在首页主动说一句简短问候，30个字以内。近期情绪概况：$labels。不要提到记录、标签、日期或具体事件，不做判断，也不加括号动作。",
        createdAt = System.currentTimeMillis(), consentRevision = 0)
}
