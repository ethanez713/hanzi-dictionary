package com.hanzidictionary.core

/*
 * UI state that has to outlive a rotation, as strings. Not Serializable: Android hands the old
 * bytes back after an app update too, and a class that changed shape would crash the restore.
 * Decoders return nothing for what they can't read.
 */

/** One level in the lookup sheet's trail. Exactly one of glyphId / wordId / componentId is
 * non-null. [componentId] is the bare component character (青, 女), not a "U+" id.
 *
 * A component level can say which of the part's jobs it was opened for ([role]) and from
 * which character ([fromGlyphId]): the family page leads with that job and marks that
 * character in it. Both are null for a component reached with no job in mind. */
data class LookupEntry(
    val glyphId: String? = null,
    val wordId: String? = null,
    val componentId: String? = null,
    val displayText: String = glyphId ?: wordId ?: componentId ?: "…",
    val role: ComponentRole? = null,
    val fromGlyphId: String? = null,
)

private const val ENTRY_FIELDS = 6

fun encodeTrail(trail: List<LookupEntry>): List<String?> =
    trail.flatMap { listOf(it.glyphId, it.wordId, it.componentId, it.displayText, it.role?.name, it.fromGlyphId) }

fun decodeTrail(saved: List<String?>): List<LookupEntry> {
    if (saved.size % ENTRY_FIELDS != 0) return emptyList()
    val trail = saved.chunked(ENTRY_FIELDS).map { fields ->
        LookupEntry(
            glyphId = fields[0],
            wordId = fields[1],
            componentId = fields[2],
            displayText = fields[3] ?: "…",
            role = ComponentRole.entries.find { it.name == fields[4] },
            fromGlyphId = fields[5],
        )
    }
    val readable = trail.all { listOfNotNull(it.glyphId, it.wordId, it.componentId).size == 1 }
    return if (readable) trail else emptyList()
}

fun DeckSource.encoded(): String = when (this) {
    DeckSource.Everything -> "everything"
    DeckSource.Encountered -> "encountered"
    is DeckSource.UserList -> "list:$listId:$name"
    is DeckSource.Hsk -> "hsk:$level"
    is DeckSource.Series -> "series:${side?.name.orEmpty()}:$componentId"
}

fun decodeDeckSource(saved: String): DeckSource? {
    val parts = saved.split(":", limit = 3)
    val value = parts.getOrNull(1)
    return when (parts[0]) {
        "everything" -> DeckSource.Everything
        "encountered" -> DeckSource.Encountered
        "list" -> value?.toLongOrNull()?.let { DeckSource.UserList(it, parts.getOrNull(2).orEmpty()) }
        "hsk" -> value?.toIntOrNull()?.let { DeckSource.Hsk(it) }
        "series" -> parts.getOrNull(2)?.let { id -> DeckSource.Series(id, ComponentRole.entries.firstOrNull { it.name == value }) }
        else -> null
    }
}
