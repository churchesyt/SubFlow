package subflow.translation

import java.io.File
import kotlinx.serialization.json.*

internal class MarianTokenizer(file: File) {
    private data class Piece(val id: Int, val text: String, val score: Double)
    private class Node {
        val children = HashMap<Char, Node>()
        var piece: Piece? = null
    }

    private val pieces: List<Piece>
    private val root = Node()
    private val unknownScore: Double

    init {
        val model = Json.parseToJsonElement(file.readText()).jsonObject.getValue("model").jsonObject
        require(model.getValue("type").jsonPrimitive.content == "Unigram")
        pieces = model.getValue("vocab").jsonArray.mapIndexed { id, value ->
            val pair = value.jsonArray
            Piece(id, pair[0].jsonPrimitive.content, pair[1].jsonPrimitive.double)
        }
        require(pieces[EOS].text == "</s>" && pieces[UNK].text == "<unk>" && pieces[PAD].text == "<pad>")
        unknownScore = pieces.minOf { it.score } - 10
        for (piece in pieces) {
            if (piece.id in special || piece.text.isEmpty()) continue
            var node = root
            for (char in piece.text) node = node.children.getOrPut(char, ::Node)
            node.piece = piece
        }
    }

    fun encode(text: String): LongArray = buildList {
        for (word in tokens.findAll(text)) addAll(encodeWord("▁" + word.value))
        add(EOS.toLong())
    }.toLongArray()

    fun decode(ids: List<Long>): String = ids.asSequence().filterNot { it.toInt() in special }
        .joinToString("") { pieces[it.toInt()].text }.replace('▁', ' ').trim()

    private fun encodeWord(word: String): List<Long> {
        val scores = DoubleArray(word.length + 1) { Double.NEGATIVE_INFINITY }
        val previous = IntArray(word.length + 1)
        val ids = IntArray(word.length + 1)
        scores[0] = 0.0
        for (start in word.indices) {
            if (!scores[start].isFinite()) continue
            var node = root
            val charEnd = start + Character.charCount(word.codePointAt(start))
            var hasSingle = false
            for (index in start until word.length) {
                node = node.children[word[index]] ?: break
                val piece = node.piece ?: continue
                val end = index + 1
                if (end == charEnd) hasSingle = true
                val score = scores[start] + piece.score
                if (score > scores[end]) {
                    scores[end] = score
                    previous[end] = start
                    ids[end] = piece.id
                }
            }
            if (!hasSingle && scores[start] + unknownScore > scores[charEnd]) {
                scores[charEnd] = scores[start] + unknownScore
                previous[charEnd] = start
                ids[charEnd] = UNK
            }
        }
        val result = mutableListOf<Long>()
        var index = word.length
        while (index > 0) {
            val id = ids[index].toLong()
            if (id != UNK.toLong() || result.lastOrNull() != id) result += id
            index = previous[index]
        }
        return result.asReversed()
    }

    companion object {
        const val EOS = 0
        const val UNK = 1
        const val PAD = 65000
        private val special = setOf(EOS, UNK, PAD)
        private val tokens = Regex("""[^\s\p{Z}]+""")
    }
}
