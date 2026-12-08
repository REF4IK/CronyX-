package com.winlator.cmod.steam

import java.net.URI

/** Small, non-HTML chat parser shared by the renderer and notification previews. */
internal object SteamChatContent {
    sealed interface Part {
        data class Text(val value: String) : Part
        data class Image(val url: String) : Part
    }

    private val images = Regex(
        """\[img](.*?)\[/img]|\[img\b[^\]]*?\bsrc\s*=\s*["']?([^\s"'\]]+)[^\]]*](?:\[/img])?|https://images\.steamusercontent\.com/ugc/[^\s<>\[\]]+|https?://[^\s<>\[\]]+\.(?:png|jpe?g|gif|webp)(?:\?[^\s<>\[\]]*)?""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    val tags = Regex("""\[(/?)(b|i|u|s|strike|code|spoiler|url)(?:=([^\]]+))?]""", RegexOption.IGNORE_CASE)

    fun webUrl(value: String): String? = runCatching {
        val uri = URI(value.trim())
        value.trim().takeIf {
            uri.scheme?.lowercase() in setOf("http", "https") && !uri.host.isNullOrBlank() && uri.userInfo == null
        }
    }.getOrNull()

    fun parts(text: String): List<Part> = buildList {
        val bounded = text.take(16384)
        var start = 0
        for (match in images.findAll(bounded).take(12)) {
            val url = webUrl(match.groups[1]?.value ?: match.groups[2]?.value ?: match.value) ?: continue
            if (match.range.first > start) add(Part.Text(bounded.substring(start, match.range.first)))
            add(Part.Image(url))
            start = match.range.last + 1
        }
        if (start < bounded.length) add(Part.Text(bounded.substring(start)))
    }

    fun imageUrl(text: String): String? = parts(text).filterIsInstance<Part.Image>().firstOrNull()?.url
    fun plainText(text: String): String = tags.replace(text, "").trim()

    /** Friend code, SteamID64 and canonical numeric profile URLs. Names stay explicit names. */
    fun friendId(input: String): Long? {
        val value = input.trim()
        val number = if (value.startsWith("https://steamcommunity.com/profiles/", true)) {
            runCatching { URI(value).path.removePrefix("/profiles/").trimEnd('/') }.getOrNull()
        } else value
        val id = number?.toLongOrNull()?.takeIf { it > 0 } ?: return null
        return when {
            id <= 0xFFFFFFFFL -> 76561197960265728L + id
            id > 76561197960265728L && id <= 76561202255233023L -> id
            else -> null
        }
    }
}
