package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusVoiceLanguageTest {
    @Test fun unseenJapaneseLiteralSelectsExactSignedInventoryNotHandsetVoice(){
        val unseen="雨がやんだら、明日は図書館へ行きましょう。"
        assertEquals("ja",NexusVoiceLanguage.requested(unseen,listOf("en","ja","ko")))
        assertEquals("jpn",NexusVoiceLanguage.requested(unseen,listOf("en","jpn")))
        assertEquals("ja-JP",NexusVoiceLanguage.requested(unseen,listOf("en","ja-JP")))
        assertEquals("",NexusVoiceLanguage.requested("図書館",listOf("ja","zh")))
        assertEquals("",NexusVoiceLanguage.requested("こんにちは 안녕하세요",listOf("ja","ko")))
        assertEquals("ko",NexusVoiceLanguage.requested("내일 도서관에 갈까요?",listOf("en","ja","ko")))
        assertThrows(IllegalArgumentException::class.java){NexusVoiceLanguage.requested(unseen,listOf("en","ko"))}
        assertThrows(IllegalStateException::class.java){NexusVoiceLanguage.requested(unseen,listOf("ja-JP","ja-Jpan"))}
    }
}
