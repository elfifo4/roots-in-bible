import java.io.File

/**
 * Whether the word a root points at can be a word of that root, judged by its letters.
 *
 * This is what tells a shifted verse or word index from a right one. The index alone cannot: in
 * Exodus 20 the data once numbered the verses differently from the app, and √שבת pointed at the
 * fourth word of "ששת ימים תעבד ועשית", which exists, so a range check saw nothing wrong.
 *
 * The rule: the root's strong letters (all but א ה ו י נ, which come and go) appear in the word in
 * the root's order. A root with fewer than two of them ("ירה", "בוא") says too little that way, so
 * it must also share two letters with the word, in order, with ו and י counted as one letter.
 *
 * Words that belong to a root and break the rule ("קח" of לקח, "תת" of נתן) are listed in
 * [IRREGULAR_WORDS].
 */
const val IRREGULAR_WORDS = "tools/irregular-words.txt"

private val WEAK_LETTERS = setOf('א', 'ה', 'ו', 'י', 'נ')
private val FINAL_LETTERS = mapOf('ך' to 'כ', 'ם' to 'מ', 'ן' to 'נ', 'ף' to 'פ', 'ץ' to 'צ')

/** Only the letters, with no final forms: "הַשַּׁבָּ֖ת" is "השבת", "יוֹם" is "יומ". */
fun bareLetters(word: String): String =
    withoutFinalLetters(word.filter { it in 'א'..'ת' })

fun withoutFinalLetters(word: String): String = word.map { FINAL_LETTERS[it] ?: it }.joinToString("")

fun hasFinalLetter(word: String): Boolean = word.any { it in FINAL_LETTERS }

/** [root] and [word] are given as [bareLetters]. */
fun fitsRoot(root: String, word: String): Boolean {
    val strong = root.filter { it !in WEAK_LETTERS }
        // "סב" of סבב: a doubled letter may be written once
        .fold("") { letters, letter -> if (letters.lastOrNull() == letter) letters else letters + letter }
    var from = 0
    for (letter in strong) {
        val at = word.indexOf(letter, from)
        if (at < 0) return false
        from = at + 1
    }
    return strong.length >= 2 || commonLetters(root.replace('ו', 'י'), word.replace('ו', 'י')) >= 2
}

/** The length of the longest common subsequence. */
private fun commonLetters(a: String, b: String): Int {
    var previous = IntArray(b.length + 1)
    for (x in a) {
        val current = IntArray(b.length + 1)
        for (j in b.indices) {
            current[j + 1] = if (x == b[j]) previous[j] + 1 else maxOf(previous[j + 1], current[j])
        }
        previous = current
    }
    return previous[b.length]
}

/** Root file name → its words that break the rule. Lines are "root: word word …"; # starts a comment. */
fun readIrregularWords(): Map<String, Set<String>> {
    val words = mutableMapOf<String, Set<String>>()
    File(IRREGULAR_WORDS).readLines().map { it.substringBefore('#').trim() }.filter { it.isNotEmpty() }.forEach { line ->
        val root = line.substringBefore(':').trim()
        val listed = line.substringAfter(':', "").split(Regex("\\s+")).map(::bareLetters).filter { it.isNotEmpty() }
        require(listed.isNotEmpty()) { "$IRREGULAR_WORDS: expected \"root: word word …\", got \"$line\"" }
        words[root] = words[root].orEmpty() + listed
    }
    return words
}
