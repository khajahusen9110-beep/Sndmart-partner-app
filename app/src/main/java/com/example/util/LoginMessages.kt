package com.example.util

import org.json.JSONObject

/** What the login screen says when the code could not be sent or was not right. Never shows technical text. */
object LoginMessages {
    private fun message(raw: String?): String = runCatching {
        val o = JSONObject(raw.orEmpty())
        listOf("msg", "message", "error_description").firstNotNullOfOrNull { k -> o.optString(k).takeIf { it.isNotBlank() } }
    }.getOrNull().orEmpty()

    fun codeNotSent(status: Int, raw: String?): String {
        val m = message(raw)
        return when {
            status == 429 || m.contains("rate limit", true) || m.contains("too many", true) || m.contains("security purposes", true) ->
                m.takeIf { it.isNotBlank() && !it.contains("security purposes", true) && !it.contains("rate limit", true) } ?: "Too many codes asked for. Please wait a minute and try again."
            m.contains("valid", true) && m.contains("number", true) -> "Enter a valid Indian mobile number."
            else -> "The code could not be sent right now. Please try again in a minute."
        }
    }

    fun codeRefused(status: Int?, fallback: String): String = when (status) {
        400, 401, 403, 422 -> "That code is wrong or too old. Check it, or ask for a new one."
        429 -> "Too many tries. Please wait a minute and try again."
        null -> "No internet connection. Please try again."
        else -> if (status >= 500) "Sndmart is busy right now. Please try again in a minute." else fallback
    }
}
