package com.example.drawing_app.cloud

import java.util.Locale

enum class CloudCategory(val label: String) {
    OWN("My Cloud Images"), SENT("Shared by Me"), RECEIVED("Shared with Me")
}

data class CloudDrawing(
    val id: String,
    val drawingId: String,
    val ownerId: String,
    val ownerEmail: String,
    val title: String,
    val imageUrl: String,
    val storagePath: String,
    val timestamp: Long,
    val receiverEmail: String? = null
)

/** Used by queries, share document IDs, and both security rule sets. */
fun normalizedEmail(email: String): String = email.trim().lowercase(Locale.ROOT)

fun shareDocumentId(drawingId: String, email: String): String =
    "${drawingId}_${normalizedEmail(email)}"

fun recipientError(email: String, ownEmail: String): String? {
    val value = normalizedEmail(email)
    return when {
        value.length > 254 || !Regex("^[^\\s/@]+@[^\\s/@]+\\.[^\\s/@]+$").matches(value) ->
            "Enter the recipient's email address."
        value == normalizedEmail(ownEmail) -> "This drawing is already in your cloud gallery."
        else -> null
    }
}
