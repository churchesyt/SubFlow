package subflow.translation

private const val START_ID = "18370429"
private const val END_ID = "29461853"
private const val NEIGHBOR_LIMIT = 160
private const val CENTRAL_LIMIT = 420
private val marker = Regex("""\[\s*\[\s*($START_ID|$END_ID)\s*\]\s*\]""")

/**
 * Adapts an engine that only accepts text. Only return the central translation when
 * both markers survive and their placement is consistent with the supplied window.
 */
suspend fun translateWithNeighborContext(
    unit: TranslationUnit,
    neighbors: Int = 1,
    translate: suspend (String) -> String
): String {
    val previous = unit.previous.takeLast(neighbors).joinToString(" ").trim()
        .takeLast(NEIGHBOR_LIMIT).trimStart()
    val next = unit.next.take(neighbors).joinToString(" ").trim()
        .take(NEIGHBOR_LIMIT).trimEnd()
    if (unit.text.length > CENTRAL_LIMIT || (previous.isBlank() && next.isBlank()) ||
        listOf(previous, unit.text, next).any { START_ID in it || END_ID in it }) {
        return translate(unit.text)
    }
    val window = listOf(previous, "[[$START_ID]]", unit.text, "[[$END_ID]]", next)
        .filter(String::isNotEmpty).joinToString(" ")
    val reply = translate(window)
    val boundaries = marker.findAll(reply).toList()
    if (boundaries.map { it.groupValues[1] } == listOf(START_ID, END_ID)) {
        val before = reply.substring(0, boundaries.first().range.first)
        val central = reply.substring(boundaries.first().range.last + 1, boundaries.last().range.first).trim()
        val after = reply.substring(boundaries.last().range.last + 1)
        if (previous.isBlank() == before.isBlank() && next.isBlank() == after.isBlank() &&
            central.isNotBlank() && START_ID !in central && END_ID !in central) {
            return central
        }
    }
    return translate(unit.text)
}
