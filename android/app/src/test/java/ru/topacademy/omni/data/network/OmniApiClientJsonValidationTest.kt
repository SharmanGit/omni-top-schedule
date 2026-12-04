package ru.topacademy.omni.data.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OmniApiClientJsonValidationTest {

    @Test
    fun `normalizeJsonBody strips leading UTF-8 BOM and whitespace`() {
        assertEquals("{\"ok\":true}", OmniApiClient.normalizeJsonBody("\uFEFF{\"ok\":true}"))
        assertEquals("{\"ok\":true}", OmniApiClient.normalizeJsonBody("  \uFEFF  {\"ok\":true}  "))
        assertEquals("", OmniApiClient.normalizeJsonBody("\uFEFF   "))
    }

    @Test
    fun `isValidReadJsonPayload accepts valid JSON object and array including BOM`() {
        assertTrue(OmniApiClient.isValidReadJsonPayload("{}"))
        assertTrue(OmniApiClient.isValidReadJsonPayload("{\"body\":{\"1\":{}}}"))
        assertTrue(OmniApiClient.isValidReadJsonPayload("[]"))
        assertTrue(OmniApiClient.isValidReadJsonPayload("[1, 2, 3]"))
        assertTrue(OmniApiClient.isValidReadJsonPayload("\uFEFF{\"students\":[]}"))
        assertTrue(OmniApiClient.isValidReadJsonPayload(" \uFEFF [\"5\", \"4\"] "))
    }

    @Test
    fun `isValidReadJsonPayload rejects scalars empty strings HTML and truncated JSON`() {
        assertFalse(OmniApiClient.isValidReadJsonPayload(""))
        assertFalse(OmniApiClient.isValidReadJsonPayload("   "))
        assertFalse(OmniApiClient.isValidReadJsonPayload("\uFEFF"))
        assertFalse(OmniApiClient.isValidReadJsonPayload("false"))
        assertFalse(OmniApiClient.isValidReadJsonPayload("true"))
        assertFalse(OmniApiClient.isValidReadJsonPayload("0"))
        assertFalse(OmniApiClient.isValidReadJsonPayload("1"))
        assertFalse(OmniApiClient.isValidReadJsonPayload("{\"body\":"))
        assertFalse(OmniApiClient.isValidReadJsonPayload("[1, 2"))
        assertFalse(OmniApiClient.isValidReadJsonPayload("{\"a\":1} trailing"))
        assertFalse(OmniApiClient.isValidReadJsonPayload("<html><body>502 Bad Gateway</body></html>"))
    }

    @Test
    fun `isValidMutationJsonPayload accepts objects arrays scalars and empty body`() {
        assertTrue(OmniApiClient.isValidMutationJsonPayload(""))
        assertTrue(OmniApiClient.isValidMutationJsonPayload("   "))
        assertTrue(OmniApiClient.isValidMutationJsonPayload("\uFEFF"))
        assertTrue(OmniApiClient.isValidMutationJsonPayload("true"))
        assertTrue(OmniApiClient.isValidMutationJsonPayload("false"))
        assertTrue(OmniApiClient.isValidMutationJsonPayload("1"))
        assertTrue(OmniApiClient.isValidMutationJsonPayload("0"))
        assertTrue(OmniApiClient.isValidMutationJsonPayload("\uFEFFtrue"))
        assertTrue(OmniApiClient.isValidMutationJsonPayload("\uFEFF0"))
        assertTrue(OmniApiClient.isValidMutationJsonPayload("[]"))
        assertTrue(OmniApiClient.isValidMutationJsonPayload("\uFEFF[]"))
        assertTrue(OmniApiClient.isValidMutationJsonPayload("{\"success\":true}"))
        assertTrue(OmniApiClient.isValidMutationJsonPayload("\uFEFF{\"success\":1}"))
    }

    @Test
    fun `isValidMutationJsonPayload rejects malformed JSON and HTML`() {
        assertFalse(OmniApiClient.isValidMutationJsonPayload("{\"success\":"))
        assertFalse(OmniApiClient.isValidMutationJsonPayload("[1, 2"))
        assertFalse(OmniApiClient.isValidMutationJsonPayload("{\"success\":true} extra"))
        assertFalse(OmniApiClient.isValidMutationJsonPayload("<html>500</html>"))
        assertFalse(OmniApiClient.isValidMutationJsonPayload("Warning: undefined index"))
    }

    @Test
    fun `parseLoginResponseJson returns clean error on HTTP 502 HTML or malformed JSON`() {
        val http502 = OmniApiClient.parseLoginResponseJson(
            isSuccessful = false,
            code = 502,
            body = "<html><body>502 Bad Gateway</body></html>"
        )
        assertTrue(http502.isFailure)
        assertEquals("Ошибка сервера (HTTP 502)", http502.exceptionOrNull()?.message)

        val html200 = OmniApiClient.parseLoginResponseJson(
            isSuccessful = true,
            code = 200,
            body = "<html>Login</html>"
        )
        assertTrue(html200.isFailure)

        val truncated200 = OmniApiClient.parseLoginResponseJson(
            isSuccessful = true,
            code = 200,
            body = "{\"success\":true"
        )
        assertTrue(truncated200.isFailure)

        val array200 = OmniApiClient.parseLoginResponseJson(
            isSuccessful = true,
            code = 200,
            body = "[]"
        )
        assertTrue(array200.isFailure)
    }

    @Test
    fun `parseLoginResponseJson parses valid JSON object with BOM`() {
        val res = OmniApiClient.parseLoginResponseJson(
            isSuccessful = true,
            code = 200,
            body = "\uFEFF{\"success\":true,\"IdLocalHash\":\"hash123\"}"
        )
        assertTrue(res.isSuccess)
        assertEquals("hash123", res.getOrThrow().getString("IdLocalHash"))
    }

    @Test
    fun `extractLoginErrorMessage handles null false field errors and fallback message`() {
        val nullError = org.json.JSONObject("{\"success\":false,\"error\":null,\"message\":\"Неверный пароль\"}")
        assertEquals("Неверный пароль", OmniApiClient.extractLoginErrorMessage(nullError))

        val falseError = org.json.JSONObject("{\"success\":0,\"error\":false}")
        assertEquals("Неверный логин или пароль", OmniApiClient.extractLoginErrorMessage(falseError))

        val fieldError = org.json.JSONObject("{\"success\":false,\"error\":{\"password\":[\"Обязательное поле\"]}}")
        assertEquals("Обязательное поле", OmniApiClient.extractLoginErrorMessage(fieldError))
    }
}
