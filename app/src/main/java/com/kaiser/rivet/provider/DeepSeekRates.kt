package com.kaiser.rivet.provider

import com.kaiser.rivet.agent.ModelPricing
import java.time.Instant
import java.time.ZoneOffset

internal object DeepSeekRates {
    private val flash = ModelPricing(0.15, 0.60, 0.003)
    private val pro = ModelPricing(0.66, 1.98, 0.022)

    // MMDD, from China's published holiday calendars. Peak hours fall on the same date in UTC and Beijing.
    private val holidays = mapOf(
        2026 to listOf(101..103, 215..223, 404..406, 501..505, 619..621, 925..927, 1001..1007),
        2027 to listOf(101..103, 205..213, 403..405, 501..505, 609..609, 915..915, 1001..1007),
    )

    fun at(model: String, now: Instant): ModelPricing? {
        val rate = when (model) {
            "deepseek-flash", "deepseek-v4-flash", "deepseek-v4-flash-vision-exp" -> flash
            "deepseek-v4-pro" -> pro
            else -> return null
        }
        val utc = now.atOffset(ZoneOffset.UTC)
        if (utc.dayOfWeek.value > 5 || (utc.hour !in 1..3 && utc.hour !in 6..9)) return rate
        val dates = holidays[utc.year] ?: return null
        if (dates.any { utc.monthValue * 100 + utc.dayOfMonth in it }) return rate
        return ModelPricing(rate.inputPerMillionUsd * 2, rate.outputPerMillionUsd * 2, rate.cacheReadPerMillionUsd * 2)
    }
}
