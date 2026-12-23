package com.sphinx.peel.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class AgentErrorDisplayTest {
    @Test fun `anthropic 401 bridge reply becomes friendly message without raw json`() {
        val raw =
            "Sorry, that didn't work: agent failed after 0 step(s) on anthropic/claude-sonnet-4-20250514: " +
                "request failed (HTTP 401: {\"type\":\"error\",\"error\":{\"type\":\"authentication_error\",\"message\":\"invalid x-api-key\"}})"
        val detected = AgentErrorDisplay.detectApiKeyError(raw)
        assertNotNull(detected)
        assertEquals("Anthropic", detected?.provider)

        val shown = AgentErrorDisplay.sanitize(raw)
        assertEquals("Your Anthropic API key was rejected. Check your key in Peel settings.", shown)
        assertFalse(shown.contains("authentication_error"))
        assertFalse(shown.contains("x-api-key"))
        assertFalse(shown.contains("{"))
    }

    @Test fun `openai 401 bridge reply hides partial key fragment and raw json`() {
        val raw =
            "Sorry, that didn't work: agent failed after 0 step(s): API call failed (HTTP 401: " +
                "{\"error\":{\"message\":\"Incorrect API key provided: sk-proj-abcd****1234. " +
                "You can find your API key at https://platform.openai.com/account/api-keys.\"," +
                "\"type\":\"invalid_request_error\",\"code\":\"invalid_api_key\"}})"
        val shown = AgentErrorDisplay.sanitize(raw)
        assertEquals("Your OpenAI API key was rejected. Check your key in Peel settings.", shown)
        assertFalse(shown.contains("sk-proj"))
        assertFalse(shown.contains("1234"))
        assertFalse(shown.contains("invalid_api_key"))
    }

    @Test fun `google 403 bridge reply becomes friendly message`() {
        val raw =
            "Sorry, that didn't work: agent failed after 0 step(s) on google/gemini-2.5-pro: " +
                "(HTTP 403: {\"error\":{\"code\":403,\"status\":\"PERMISSION_DENIED\",\"details\":[{\"reason\":\"API_KEY_INVALID\"}]}})"
        assertEquals(
            "Your Google API key was rejected. Check your key in Peel settings.",
            AgentErrorDisplay.sanitize(raw),
        )
    }

    @Test fun `openrouter model prefix takes precedence over nested model vendor`() {
        val raw =
            "Sorry, that didn't work: agent failed after 0 step(s) on openrouter/anthropic/claude-3.5-sonnet: (HTTP 401: No auth credentials found)"
        assertEquals(
            "Your OpenRouter API key was rejected. Check your key in Peel settings.",
            AgentErrorDisplay.sanitize(raw),
        )
    }

    @Test fun `unknown provider 401 falls back to generic message`() {
        val raw = "Sorry, that didn't work: agent failed after 0 step(s): provider error (HTTP 401: Unauthorized)"
        assertEquals(
            "Your API key was rejected. Check your key in Peel settings.",
            AgentErrorDisplay.sanitize(raw),
        )
    }

    @Test fun `raw agent failed prefix without sorry wrapper is also detected`() {
        val raw = "agent failed after 0 step(s) on anthropic/claude-3-5-sonnet (HTTP 401: authentication_error)"
        assertEquals(
            "Your Anthropic API key was rejected. Check your key in Peel settings.",
            AgentErrorDisplay.sanitize(raw),
        )
    }

    @Test fun `non-auth bridge errors are left unchanged`() {
        val raw = "Sorry, that didn't work: agent failed after 0 step(s) on anthropic/claude-sonnet-4: (HTTP 500: internal server error)"
        assertNull(AgentErrorDisplay.detectApiKeyError(raw))
        assertEquals(raw, AgentErrorDisplay.sanitize(raw))
    }

    @Test fun `ordinary messages mentioning HTTP 401 or authentication_error are left unchanged`() {
        val normal = "An HTTP 401 with authentication_error means the API key was rejected."
        assertNull(AgentErrorDisplay.detectApiKeyError(normal))
        assertEquals(normal, AgentErrorDisplay.sanitize(normal))
    }
}

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class AgentErrorPreviewTest {
    @Test fun `conversation preview sanitizes incoming dm bridge 401 error`() {
        val raw =
            "Sorry, that didn't work: agent failed after 0 step(s) on anthropic/claude-sonnet-4: " +
                "(HTTP 401: {\"error\":{\"type\":\"authentication_error\"}})"
        val body = org.json.JSONObject().put("content", raw).toString()
        val line = ConversationPreview.line(
            type = TEXT_MESSAGE_TYPE,
            body = body,
            deleted = false,
            fromMe = false,
            isTribe = false,
            senderJson = null,
        )
        assertEquals("Your Anthropic API key was rejected. Check your key in Peel settings.", line)
    }
}
