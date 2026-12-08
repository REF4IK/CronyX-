package com.winlator.cmod.steam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SteamChatContentTest {
    @Test fun parsesSteamImageBbcodeAndSteamSrcForm() {
        val ugc = "https://images.steamusercontent.com/ugc/123/ABC/"
        assertEquals(ugc, SteamChatContent.imageUrl("before [img]$ugc[/img] after"))
        assertEquals("https://cdn.example.org/photo.webp", SteamChatContent.imageUrl("[img src='https://cdn.example.org/photo.webp']"))
        assertEquals("https://example.org/pic.jpg?size=small", SteamChatContent.imageUrl("https://example.org/pic.jpg?size=small"))
    }

    @Test fun doesNotTreatJavascriptOrMalformedUrlAsAnImage() {
        assertNull(SteamChatContent.imageUrl("[img]javascript:alert(1)[/img]"))
        assertNull(SteamChatContent.webUrl("javascript:alert(1)"))
        assertNull(SteamChatContent.webUrl("https://user@example.org/pic.png"))
    }

    @Test fun convertsFriendCodesAndAcceptsSteamId64() {
        assertEquals(76561197960265728L + 123456789L, SteamChatContent.friendId("123456789"))
        assertEquals(76561197960265728L + 123456789L, SteamChatContent.friendId("https://steamcommunity.com/profiles/123456789/"))
        assertEquals(76561197960265728L + 123456789L, SteamChatContent.friendId((76561197960265728L + 123456789L).toString()))
        assertNull(SteamChatContent.friendId("-1"))
        assertNull(SteamChatContent.friendId("76561197960265728"))
        assertNull(SteamChatContent.friendId("123456789abc"))
    }

    @Test fun exposesBbcodeTagsForSafeComposeRendering() {
        val tags = SteamChatContent.tags.findAll("[b]hello[/b] [url=https://example.org]site[/url]").toList()
        assertEquals(listOf("b", "b", "url", "url"), tags.map { it.groupValues[2].lowercase() })
        assertTrue(tags[2].groupValues[3].contains("https://example.org"))
    }
}
