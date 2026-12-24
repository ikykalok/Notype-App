package com.ikykalok.notype.network

import java.util.concurrent.ConcurrentHashMap

/**
 * Rate-limit circuit breaker ported from Sources/LLMCooldownManager.swift & Windows/pipeline.py.
 * Tracks HTTP 429 cooldowns per (baseUrl, model) so primary/fallback switching skips cooling models.
 */
object LlmCooldownManager {

    private val cooldowns = ConcurrentHashMap<String, Long>()

    fun isCoolingDown(baseUrl: String, model: String, nowMillis: Long = System.currentTimeMillis()): Boolean {
        val key = key(baseUrl, model)
        val until = cooldowns[key] ?: return false
        if (nowMillis >= until) {
            cooldowns.remove(key, until)
            return false
        }
        return true
    }

    fun setCooldown(
        baseUrl: String,
        model: String,
        retryAfterSeconds: Long,
        nowMillis: Long = System.currentTimeMillis()
    ) {
        val bounded = retryAfterSeconds.coerceIn(1L, 86_400L)
        cooldowns[key(baseUrl, model)] = nowMillis + (bounded * 1_000L)
    }

    fun clearAll() {
        cooldowns.clear()
    }

    fun effectivePrimary(
        baseUrl: String,
        primary: String,
        fallback: String?,
        nowMillis: Long = System.currentTimeMillis()
    ): String? {
        val primaryCooling = isCoolingDown(baseUrl, primary, nowMillis)
        if (!primaryCooling) return primary
        if (!fallback.isNullOrBlank() && fallback != primary && !isCoolingDown(baseUrl, fallback, nowMillis)) {
            return fallback
        }
        return null
    }

    private fun key(baseUrl: String, model: String): String =
        "${baseUrl.trim().trimEnd('/').lowercase()}::${model.trim().lowercase()}"
}
