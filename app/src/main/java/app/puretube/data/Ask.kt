package app.puretube.data

/**
 * "Ask this video", offline: finds the parts of the transcript that best answer a question.
 * The transcript is cut into ~30-second passages, which are ranked by how many of the question's
 * meaningful words (and close word forms) they contain, with rarer words counting more.
 */
object Ask {
    data class Hit(val startMs: Long, val text: String, val score: Double)

    private val stop = setOf(
        "a","an","the","and","or","but","if","then","so","of","to","in","on","at","by","for","with","about","from","into","over",
        "is","are","was","were","be","been","being","do","does","did","doing","have","has","had","i","you","he","she","it","we","they",
        "me","him","her","us","them","my","your","his","its","our","their","this","that","these","those","what","which","who","whom",
        "whose","when","where","why","how","can","could","would","should","will","shall","may","might","must","not","no","yes",
        "any","all","some","there","here","just","also","very","really","than","too","as","up","out","tell","say","said","does",
        "video","talk","talks","talking","mention","mentions","mentioned","explain","explains","part","say","thing","things"
    )

    fun words(s: String): List<String> =
        s.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length > 1 && it !in stop }

    /** Light stemming so "investing", "invests" and "investment" meet at "invest". */
    fun stem(w: String): String {
        var x = w
        for (suf in listOf("ations", "ation", "ments", "ment", "ings", "ing", "ies", "ers", "er", "ed", "es", "s", "ly")) {
            if (x.length > suf.length + 2 && x.endsWith(suf)) { x = x.dropLast(suf.length); if (suf == "ies") x += "y"; break }
        }
        return x
    }

    fun passages(lines: List<TranscriptLine>, spanMs: Long = 30_000): List<Pair<Long, String>> {
        val out = ArrayList<Pair<Long, String>>()
        var start = -1L; val sb = StringBuilder()
        for (l in lines) {
            if (start < 0) start = l.startMs
            if (l.startMs - start >= spanMs && sb.isNotEmpty()) { out += start to sb.toString().trim(); sb.clear(); start = l.startMs }
            sb.append(l.text).append(' ')
        }
        if (sb.isNotEmpty()) out += start to sb.toString().trim()
        return out
    }

    fun answer(question: String, lines: List<TranscriptLine>, top: Int = 3): List<Hit> {
        val q = words(question).map(::stem).distinct()
        if (q.isEmpty() || lines.isEmpty()) return emptyList()
        val ps = passages(lines)
        val bags = ps.map { (_, t) -> words(t).map(::stem) }
        val df = q.associateWith { term -> bags.count { term in it }.coerceAtLeast(1) }
        val n = ps.size.toDouble()
        val hits = ps.indices.mapNotNull { i ->
            val bag = bags[i]; val set = bag.toSet()
            var score = 0.0; var matched = 0
            for (term in q) {
                val c = bag.count { it == term }
                if (c > 0) { matched++; score += (1 + kotlin.math.ln(c.toDouble())) * kotlin.math.ln(1 + n / df.getValue(term)) }
            }
            // reward passages that cover more of the question, and phrases that appear together
            score *= 0.5 + matched.toDouble() / q.size
            if (q.size > 1 && q.zipWithNext().any { (a, b) -> bag.zipWithNext().any { it.first == a && it.second == b } }) score *= 1.4
            if (matched == 0 || set.isEmpty()) null else Hit(ps[i].first, ps[i].second, score)
        }
        return hits.sortedByDescending { it.score }.take(top).sortedBy { it.startMs }
    }
}
