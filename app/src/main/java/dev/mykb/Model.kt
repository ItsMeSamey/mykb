package dev.mykb

import java.util.TreeMap

private val token = Regex("[\\p{L}]+(?:['’][\\p{L}]+)*")
fun prefix(text: String) = token.findAll(text).lastOrNull()?.takeIf { it.range.last == text.lastIndex }?.value.orEmpty()
private fun context(text: String) = token.findAll(text.substringAfterLast('.').substringAfterLast('!')
    .substringAfterLast('?').substringAfterLast('\n')).map { it.value.lowercase() }.toList().takeLast(2)

class Model {
    private val vocab = TreeMap<String, Int>()
    private val next = HashMap<String, MutableMap<String, Int>>()
    private val recent = ArrayDeque<String>()
    private val spelling = mutableMapOf<String, String>()
    private val weights = HashMap<String, Int>()
    private val fixes = HashMap<String, MutableMap<String,Int>>()
    private var total = 0

    fun seed(open: (String) -> java.io.InputStream) {
        open("counts.tsv").bufferedReader().useLines { lines ->
            lines.forEach { val (key,w,n) = it.split('\t'); add(key,w,n.toInt()) }
        }
        open("chat.txt").bufferedReader().forEachLine { line ->
            val words = line.split(" ")
            words.indices.forEach { learn(words.take(it+1).joinToString(" "), false) }
        }
    }

    private fun add(key: String, word: String, n: Int) {
        val row = if (key == "*") vocab else next.getOrPut(key) { HashMap() }
        row[word] = (row[word] ?: 0) + n
        if (key == "*") total += n
    }

    private fun keys(before: String): List<String> {
        val words = listOf("^") + context(before)
        return listOf(words.last(), words.takeLast(2).joinToString(" ")).distinct()
    }

    fun learn(text: String, online: Boolean = true) {
        val raw = prefix(text)
        if (raw.length !in 1..32) return
        val word = raw.lowercase()
        if (word !in vocab || raw.drop(1).any { it.isUpperCase() }) spelling[word] = raw
        add("*", word, 1)
        keys(text.dropLast(raw.length)).forEach { add(it, word, 4) }
        if (!online) return
        if (recent.size == 256) recent.removeFirst()
        recent.addLast(word)
    }

    fun observe(e:Example, peer:Boolean=false) {
        val word=e.word.lowercase()
        if (!peer) learn(e.phrase)
        else if (word !in vocab) { spelling[word]=e.word; add("*",word,1) }
        weights[word]=minOf(64,(weights[word] ?: 0)+e.weight)
        if (e.typo.isNotEmpty()) {
            val row=fixes.getOrPut(e.typo.lowercase()) { mutableMapOf() }
            row[word]=(row[word] ?: 0)+e.weight
        }
    }

    // PicoAgent _CountPrior, evaluated only over the matching prefix range.
    fun suggest(text: String): List<String> {
        val raw = prefix(text)
        val p = raw.lowercase()
        val rows = keys(text.dropLast(p.length)).mapNotNull { next[it] }.map { it to (it.size + it.values.sum()) }
        val cache = recent.groupingBy { it }.eachCount()
        val correction=fixes[p]?.maxByOrNull { it.value }?.key
        val best = mutableListOf<Pair<String, Double>>()
        for ((word, count) in vocab.subMap(p, p + '\uffff')) {
            if (word == p || word == correction) continue
            var score = count.toDouble() / total
            for ((row, denom) in rows) score = (score * row.size + (row[word] ?: 0)) / denom
            if (recent.isNotEmpty()) score = score * .9 + .1 * (cache[word] ?: 0) / recent.size
            score += (weights[word] ?: 0) * (if (p.isEmpty()) .0004 else .006)
            if (best.size == 3 && best.last().second >= score) continue
            best.add(best.indexOfFirst { it.second < score }.let { if (it < 0) best.size else it }, word to score)
            if (best.size > 3) best.removeAt(3)
        }
        if (correction!=null) best.add(0,correction to 1.0)
        return best.take(3).map { (key, _) ->
            val w = spelling[key] ?: if (key == "i") "I" else key
            if (raw.firstOrNull()?.isUpperCase() == true) w.replaceFirstChar { it.uppercase() } else w
        }
    }
}
