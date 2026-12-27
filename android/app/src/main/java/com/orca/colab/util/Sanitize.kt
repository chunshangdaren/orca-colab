package com.orca.colab.util

object Sanitize {
    private val bearer = Regex("(?i)\\b(authorization|bearer)\\s*[:=]?\\s*(?:bearer\\s+|basic\\s+)?[A-Za-z0-9._~+/=-]+")
    private val secretField = Regex("(?i)(access_token|refresh_token|id_token|client_secret|token|password)[\"']?\\s*[:=]\\s*[\"']?[^\\s,;\"'}]+")
    private val googleAccess = Regex("ya29\\.[A-Za-z0-9._-]+")
    private val googleRefresh = Regex("1//[A-Za-z0-9._-]+")
    private val urlQuery = Regex("(https?://[^\\s?#]+)\\?[^\\s]+")

    fun message(input: String?, fallback: String = "请求失败"): String {
        if (input.isNullOrBlank()) return fallback
        var s = input
        s = bearer.replace(s, "$1 [已脱敏]")
        s = secretField.replace(s, "$1=[已脱敏]")
        s = googleAccess.replace(s, "[已脱敏]")
        s = googleRefresh.replace(s, "[已脱敏]")
        s = urlQuery.replace(s, "$1?[已脱敏]")
        s = s.replace(Regex("[\\r\\n\\t]+"), " ").trim()
        return if (s.length > 400) s.take(400) + "…" else s
    }

    fun maskId(id: String?): String {
        if (id.isNullOrBlank()) return "未配置"
        return if (id.length <= 12) "••••" else id.take(6) + "…" + id.takeLast(6)
    }
}
