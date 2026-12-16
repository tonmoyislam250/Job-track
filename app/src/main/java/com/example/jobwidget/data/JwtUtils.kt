package com.example.jobwidget.data

import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.Locale

data class TokenStatus(
    val isEmpty: Boolean,
    val isValidFormat: Boolean,
    val isExpired: Boolean,
    val expiresAtEpochSec: Long?,
    val accountLabel: String?
) {
    fun formatSummary(zone: ZoneId = DeadlineUtils.DHAKA_ZONE): String {
        if (isEmpty) return "No token set (using public access)"
        if (!isValidFormat) return "Custom token (non-JWT format)"
        val exp = expiresAtEpochSec ?: return "Active token (no expiry field)"
        val formattedDate = Instant.ofEpochSecond(exp)
            .atZone(zone)
            .toLocalDateTime()
            .format(DateTimeFormatter.ofPattern("dd MMM yyyy, HH:mm", Locale.ENGLISH))
        return if (isExpired) {
            "Expired on $formattedDate"
        } else {
            "Valid until $formattedDate"
        }
    }
}

object JwtUtils {
    private val jwtRegex = Regex("""eyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}""")

    fun extractJwtToken(rawInput: String?): String? {
        val text = rawInput?.trim().orEmpty()
        if (text.isEmpty()) return null
        return jwtRegex.find(text)?.value
    }

    fun inspectToken(
        rawToken: String?,
        nowEpochSec: Long = Instant.now().epochSecond
    ): TokenStatus {
        val clean = rawToken?.trim()?.removePrefix("Bearer ")?.trim().orEmpty()
        if (clean.isEmpty()) {
            return TokenStatus(
                isEmpty = true,
                isValidFormat = false,
                isExpired = false,
                expiresAtEpochSec = null,
                accountLabel = null
            )
        }

        val parts = clean.split(".")
        if (parts.size != 3) {
            return TokenStatus(
                isEmpty = false,
                isValidFormat = false,
                isExpired = false,
                expiresAtEpochSec = null,
                accountLabel = null
            )
        }

        return try {
            val payloadBytes = Base64.getUrlDecoder().decode(padBase64(parts[1]))
            val payloadJson = JSONObject(String(payloadBytes, StandardCharsets.UTF_8))
            val exp = if (payloadJson.has("exp") && !payloadJson.isNull("exp")) {
                payloadJson.optLong("exp", -1L).takeIf { it > 0L }
            } else {
                null
            }
            val name = payloadJson.optStringOrNull("name")
            val email = payloadJson.optStringOrNull("email")
            val account = listOfNotNull(name, email).joinToString(" • ").ifBlank { null }
            val expired = exp != null && exp <= nowEpochSec

            TokenStatus(
                isEmpty = false,
                isValidFormat = true,
                isExpired = expired,
                expiresAtEpochSec = exp,
                accountLabel = account
            )
        } catch (_: Exception) {
            TokenStatus(
                isEmpty = false,
                isValidFormat = false,
                isExpired = false,
                expiresAtEpochSec = null,
                accountLabel = null
            )
        }
    }

    private fun padBase64(input: String): String {
        val mod = input.length % 4
        return if (mod == 0) input else input + "=".repeat(4 - mod)
    }
}
