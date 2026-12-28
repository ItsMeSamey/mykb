package dev.mykb

import java.util.TreeMap

private val token = Regex("[\\p{L}]+(?:['’][\\p{L}]+)*")
fun prefix(text: String) = token.findAll(text).lastOrNull()?.takeIf { it.range.last == text.lastIndex }?.value.orEmpty()
private fun context(text: String) = token.findAll(text.substringAfterLast('.').substringAfterLast('!')
    .substringAfterLast('?').substringAfterLast('\n')).map { it.value.lowercase() }.toList().takeLast(2)

class Model {
    private val vocab = TreeMap<String, Int>()
    private val next = HashMap<String, MutableMap<String, Int>>()
    private val recent = ArrayDeque<Pair<List<String>,String>>()
    // Sparse dot-product attention over the last 256 local examples.
    private fun support(left:String):Map<String,Double> {
        val query=keys(left)
        val votes=HashMap<String,Double>()
        var total=0.0
        for((k,w) in recent) {
            val mass=kotlin.math.exp(2.0*k.count {it in query})
            votes[w]=(votes[w] ?: 0.0)+mass
            total+=mass
        }
        return votes.mapValues {it.value/total}
    }
    private val spelling = mutableMapOf<String, String>()
    private val weights = HashMap<String, Int>()
    private val fixes = HashMap<String, MutableMap<String,Int>>()
    private val net=Verifier()
    private val typos=hashMapOf<String,String>()
    private val mixed=hashSetOf<String>()
    private val ranker=Ranker(vocab)
    private val glide=Glide(vocab)
    private val common=linkedSetOf<String>()
    private val custom=linkedSetOf<String>()
    fun trace(keys:String)=glide.decode(glide.letters(keys),DoubleArray(6),weights).map {it.word}
    fun swipe(path:List<Pair<Double,Double>>,delta:DoubleArray,times:List<Long> = emptyList())=
        glide.decode(path,delta,weights,times=times)
    fun display(word:String)=spelling[word] ?: word
    fun replay(path:List<Pair<Double,Double>>,word:String,delta:DoubleArray)=glide.decode(path,delta,weights,word).firstOrNull()
    fun fix(text:String):Fix? {
        val raw=prefix(text)
        val p=raw.lowercase()
        val left=text.dropLast(raw.length)
        if(p in mixed || p.length !in 3..18 || raw.drop(1).any {it.isUpperCase()} ||
            raw.any {!it.isLetter()} || left.lastOrNull()?.isWhitespace()==false) return null
        val learned=knownFix(p)
        if(learned!=null) return Fix(raw,learned,1.0)
        if(p !in custom) typos[p]?.let { return Fix(raw,it,1.0) }
        if(p in vocab || p.length<4 || context(left).any {it in mixed && it.length>=3 && (vocab[it] ?: 0)<100}) return null
        val options=ranker.byFrequency(p)
        return options.map { w ->
            val rival=options.filter { it!=w }.maxOfOrNull {vocab[it] ?: 0} ?: 0
            Fix(raw,w,net.confidence(p,w,vocab[w] ?: 0,rival,false))
        }.sortedByDescending { it.score }.let { best ->
            best.firstOrNull()?.takeIf {it.score-(best.getOrNull(1)?.score ?: 0.0)>.25 && (vocab[it.word] ?:0)>=20}
        }
    }
    fun snapshotNet()=net.snapshot()
    fun peerNet(update:Update) {net.peer=update}
    fun feedback(typed:String,word:String,yes:Boolean) {
        val p=typed.lowercase()
        val rival=ranker.byFrequency(p).filter {it!=word}.maxOfOrNull {vocab[it] ?: 0} ?: 0
        net.confidence(p,word,vocab[word] ?: 0,rival,false,yes)
    }
    fun knownFix(raw:String):String? = fixes[raw.lowercase()]?.maxByOrNull {it.value}?.takeIf { it.value>=4 }?.key
    fun retrain()=ranker.train()
    fun frequencyOnly(p:String)=ranker.byFrequency(p)
    private var total = 0

    fun seed(open: (String) -> java.io.InputStream) {
        open("counts.tsv").bufferedReader().useLines { lines ->
            lines.forEach { val (key,w,n) = it.split('\t'); add(key,w,n.toInt()) }
        }
        open("spoken.txt").bufferedReader().forEachLine { line ->
            val (word,n)=line.split(' ')
            add("*",word,n.toInt())
            if(common.size<1200) common.add(word)
        }
        open("typos.txt").bufferedReader().forEachLine { line ->
            typos[line.substringBefore(' ')]=line.substringAfter(' ')
        }
        ranker.train(common.toList())
        net.load(open("correct.net").bufferedReader().use {it.readLines()})
        for(file in listOf("chat.txt","mixed.txt")) open(file).bufferedReader().forEachLine { line ->
            if(file=="mixed.txt") mixed.addAll(line.split(" "))
            val words = line.split(" ")
            words.indices.forEach { learn(words.take(it+1).joinToString(" "), false) }
        }
        glide.seed(open("gesture.net").bufferedReader().use {it.readText()},open("swipe.tsv").bufferedReader().use {it.readText()})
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
        if(online) custom.add(raw.lowercase())
        val word = raw.lowercase()
        if (word !in vocab || raw.drop(1).any { it.isUpperCase() }) spelling[word] = raw
        add("*", word, 1)
        keys(text.dropLast(raw.length)).forEach { add(it, word, 4) }
        if (!online) return
        glide.add(word)
        if (recent.size == 256) recent.removeFirst()
        recent.addLast(keys(text.dropLast(raw.length)) to word)
    }

    fun observe(e:Example, peer:Boolean=false) {
        val word=e.word.lowercase()
        custom.add(word)
        ranker.record(e)
        glide.add(word)
        if (!peer) learn(e.phrase)
        else if (word !in vocab) { spelling[word]=e.word; add("*",word,1) }
        weights[word]=minOf(64,(weights[word] ?: 0)+e.weight)
        if (e.typo.isNotEmpty()) {
            val row=fixes.getOrPut(e.typo.lowercase()) { mutableMapOf() }
            row[word]=(row[word] ?: 0)+e.weight
        }
    }

    // PicoAgent _CountPrior, evaluated only over the matching prefix range.
    fun suggest(text: String, correct:Boolean=true): List<String> {
        val raw = prefix(text)
        val p = raw.lowercase()
        val rows = keys(text.dropLast(p.length)).mapNotNull { next[it] }.map { it to (it.size + it.values.sum()) }
        val cache = support(text.dropLast(raw.length))
        val correction=if(correct) fixes[p]?.maxByOrNull { it.value }?.key ?: typos[p]?.takeUnless { p in custom || p in mixed } else null
        val best = mutableListOf<Pair<String, Double>>()
        val options = if(p.length<2 && common.isNotEmpty())
            (common + custom + rows.flatMap {it.first.keys}).filter {it.startsWith(p)}
        else vocab.subMap(p,p+'\uffff').keys
        for (word in options) {
            val count=vocab[word] ?: continue
            if (word == correction) continue
            var score = count.toDouble() / total
            for ((row, denom) in rows) score = (score * row.size + (row[word] ?: 0)) / denom
            if (recent.isNotEmpty()) score = score * .9 + .1 * (cache[word] ?: 0.0)
            score += kotlin.math.ln1p((weights[word] ?: 0).toDouble()) * (if (p.length<2) .0003 else .002)
            score /= 1.0+.12*maxOf(0,word.length-p.length-3)
            if (best.size == 3 && best.last().second >= score) continue
            best.add(best.indexOfFirst { it.second < score }.let { if (it < 0) best.size else it }, word to score)
            if (best.size > 3) best.removeAt(3)
        }
        if (correct && correction==null && p.length>=3 && p !in vocab) {
            val fixes=ranker.corrections(p) { word ->
                rows.fold(0.0) { score,(r,d) -> (score*r.size+(r[word] ?: 0))/d }
            }
            if(fixes.isNotEmpty()) {
                val fill=best.filter {it.first !in fixes}
                best.clear()
                val keep=fill.isNotEmpty() && (p.length<=3 || (vocab[fill.first().first] ?: 0)>=10)
                if(keep) best.add(fill.first())
                for(w in fixes) best.add(w to 0.0)
                best.addAll(fill.drop(if(keep) 1 else 0))
            }
        }
        if (correction!=null) best.add(0,correction to 1.0)
        return best.take(3).map { (key, _) ->
            val w = spelling[key] ?: if (key == "i") "I" else key
            if (raw.firstOrNull()?.isUpperCase() == true) w.replaceFirstChar { it.uppercase() } else w
        }
    }
}
