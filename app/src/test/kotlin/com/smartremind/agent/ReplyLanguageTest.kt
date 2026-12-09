package com.smartremind.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The assistant answers in the language the user wrote in (2026-10-07: English in, Bulgarian out). */
class ReplyLanguageTest {

    @Test
    fun `detects the user's language, ignoring the sent stamp`() {
        assertEquals(ReplyLanguage.ENGLISH, ReplyLanguage.detect("[sent: Wed 7 Oct 2026 18:11] remove italian lessons only for tomorrow"))
        assertEquals(ReplyLanguage.BULGARIAN, ReplyLanguage.detect("махни урока по италиански само за утре"))
        assertEquals(ReplyLanguage.BULGARIAN, ReplyLanguage.detect("напомни ми в петък"))
        assertEquals(ReplyLanguage.RUSSIAN, ReplyLanguage.detect("напомни через 2 минуты выключить плиту"))
        assertEquals(ReplyLanguage.RUSSIAN, ReplyLanguage.detect("удали урок только на завтра"))
        assertNull(ReplyLanguage.detect("ok"))
        assertNull(ReplyLanguage.detect("[sent: x] 5"))
    }

    @Test
    fun `latest message wins over the app language`() {
        val d = ReplyLanguage.directive(null, listOf("[sent: x] remove italian lessons only for tomorrow"), appLanguage = "Bulgarian")
        assertTrue(d, d.startsWith("REPLY LANGUAGE: English"))
    }

    @Test
    fun `a too-short message keeps the conversation's language`() {
        val d = ReplyLanguage.directive(null, listOf("напомни ми утре в 9 за срещата", "ok"), appLanguage = "English")
        assertTrue(d, d.startsWith("REPLY LANGUAGE: Bulgarian"))
        val first = ReplyLanguage.directive(null, listOf("ok"), appLanguage = "Russian")
        assertTrue(first, first.startsWith("REPLY LANGUAGE: Russian"))
    }

    @Test
    fun `a language chosen in Settings always wins`() {
        val d = ReplyLanguage.directive("Bulgarian", listOf("remove italian lessons only for tomorrow"), appLanguage = "English")
        assertTrue(d, d.startsWith("REPLY LANGUAGE: Bulgarian"))
    }

    @Test
    fun `other Latin-script languages are mirrored, never answered in Cyrillic`() {
        val d = ReplyLanguage.directive(null, listOf("ricordami domani la lezione di italiano per favore"), appLanguage = "Bulgarian")
        assertTrue(d, d.contains("NOT Bulgarian or Russian"))
    }
}
