package ru.topacademy.omni.data.repository

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MutationResponseParserTest {

    @Test
    fun `accepts empty array empty string true and 1 with or without BOM`() {
        val payloads = listOf("", "  ", "[]", "true", "1", "\uFEFF", "\uFEFF[]", "\uFEFFtrue", "\uFEFF1")
        for (payload in payloads) {
            val themeRes = MutationResponseParser.parse(payload, requireExplicitSuccess = true, defaultErrorMessage = "Ошибка")
            assertTrue("Expected theme success for '$payload'", themeRes.isSuccess)

            val otherRes = MutationResponseParser.parse(payload, requireExplicitSuccess = false, defaultErrorMessage = "Ошибка")
            assertTrue("Expected mutation success for '$payload'", otherRes.isSuccess)
        }
    }

    @Test
    fun `rejects false 0 and malformed JSON without throwing`() {
        val payloads = listOf("false", "0", "\uFEFFfalse", "\uFEFF0", "{bad", "{\"success\":true", "{\"a\":1} extra", "<html>502</html>")
        for (payload in payloads) {
            val themeRes = MutationResponseParser.parse(payload, requireExplicitSuccess = true, defaultErrorMessage = "Ошибка темы")
            assertFalse("Expected theme failure for '$payload'", themeRes.isSuccess)
            assertEquals("Ошибка темы", themeRes.errorMessage)

            val otherRes = MutationResponseParser.parse(payload, requireExplicitSuccess = false, defaultErrorMessage = "Ошибка")
            assertFalse("Expected mutation failure for '$payload'", otherRes.isSuccess)
            assertEquals("Ошибка", otherRes.errorMessage)
        }
    }

    @Test
    fun `handles boolean and integer 1 or 0 for success and theme_saved`() {
        assertTrue(
            MutationResponseParser.parse("{\"success\":1}", requireExplicitSuccess = true, "Err").isSuccess
        )
        assertTrue(
            MutationResponseParser.parse("{\"theme_saved\":1}", requireExplicitSuccess = true, "Err").isSuccess
        )
        assertTrue(
            MutationResponseParser.parse("\uFEFF{\"theme_saved\":true}", requireExplicitSuccess = true, "Err").isSuccess
        )

        val failZero = MutationResponseParser.parse(
            "{\"success\":0,\"message\":\"Тема не сохранена\"}",
            requireExplicitSuccess = true,
            defaultErrorMessage = "Err"
        )
        assertFalse(failZero.isSuccess)
        assertEquals("Тема не сохранена", failZero.errorMessage)

        val failImplicit = MutationResponseParser.parse(
            "{\"success\":0,\"message\":\"Нет доступа\"}",
            requireExplicitSuccess = false,
            defaultErrorMessage = "Err"
        )
        assertFalse(failImplicit.isSuccess)
        assertEquals("Нет доступа", failImplicit.errorMessage)

        val failExplicitOverride = MutationResponseParser.parse(
            "{\"success\":false,\"theme_saved\":true}",
            requireExplicitSuccess = true,
            defaultErrorMessage = "Err"
        )
        assertFalse(failExplicitOverride.isSuccess)
    }

    @Test
    fun `handles error field consistently for strings booleans null and nested structures`() {
        val falseError = MutationResponseParser.parse(
            "{\"error\":false,\"success\":1}",
            requireExplicitSuccess = false,
            defaultErrorMessage = "Err"
        )
        assertTrue(falseError.isSuccess)

        val nullError = MutationResponseParser.parse(
            "{\"error\":null,\"new_id_vizit\":{\"10\":{\"id_vizit\":55}}}",
            requireExplicitSuccess = false,
            defaultErrorMessage = "Err"
        )
        assertTrue(nullError.isSuccess)
        assertNotNull(nullError.json)

        val stringError = MutationResponseParser.parse(
            "{\"error\":\"Студент не найден\"}",
            requireExplicitSuccess = false,
            defaultErrorMessage = "Err"
        )
        assertFalse(stringError.isSuccess)
        assertEquals("Студент не найден", stringError.errorMessage)

        val boolError = MutationResponseParser.parse(
            "{\"error\":true,\"message\":\"Сессия устарела\"}",
            requireExplicitSuccess = true,
            defaultErrorMessage = "Err"
        )
        assertFalse(boolError.isSuccess)
        assertEquals("Сессия устарела", boolError.errorMessage)

        val nestedError = MutationResponseParser.parse(
            "{\"error\":{\"theme\":[\"Слишком длинная тема\"]}}",
            requireExplicitSuccess = true,
            defaultErrorMessage = "Err"
        )
        assertFalse(nestedError.isSuccess)
        assertEquals("Слишком длинная тема", nestedError.errorMessage)
    }
}
