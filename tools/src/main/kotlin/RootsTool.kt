import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.system.exitProcess

/**
 * Tools for the GitHub Pages site. Run from the repository root:
 *
 *   ./gradlew -q :tools:run --args=index          rewrite roots-index.json from minified/
 *   ./gradlew -q :tools:run --args=check          check every root against text/ (and the index)
 *   ./gradlew -q :tools:run --args="check ספק שפק" check only these roots
 *
 * roots-index.json maps each root file name to its letter folder, total and diff_verses.
 * `check` fails (exit code 1) if a file name has a final letter or a needless dot, a verse does not exist
 * in text/, a word index is out of range or points at a word that does not look like one of the root (see
 * WordFit.kt), the verses or words are not in order, total/diff_verses do not match the list, formatted/
 * differs from minified/, a file is not in the encoding the app reads, or the index is out of date.
 *
 * Words are counted the way the root files were built (add_root.py, AppText._words): split on
 * whitespace (including NBSP) and makaf; a token with no Hebrew letter (a paseq, or the NBSP gap
 * between the halves of a verse in the poetic books) belongs to the previous word.
 */

private const val INDEX = "roots-index.json"
private val TOKEN = Regex("[^\\s\\u00A0\\u05BE]+")
private val LETTER = Regex("[א-ת]")

class RootFile(
    val name: String,
    val letter: String,
    val root: String,
    val total: Int,
    val diffVerses: Int,
    val list: List<Occurrence>,
    /** UTF-16 BE with a BOM, the only encoding the app reads. */
    val isReadableByApp: Boolean,
)

data class Occurrence(val b: Int, val c: Int, val v: Int, val w: List<Int>)

private val VERSE_ORDER = compareBy<Occurrence>({ it.b }, { it.c }, { it.v })

fun main(args: Array<String>) {
    when (args.firstOrNull()) {
        "index" -> File(INDEX).writeText(indexJson(readRoots()))
            .also { println("wrote $INDEX") }
        "check" -> exitProcess(if (check(args.drop(1).toSet())) 0 else 1)
        else -> {
            System.err.println("usage: index | check [root ...]")
            exitProcess(2)
        }
    }
}

fun isUtf16WithBom(bytes: ByteArray): Boolean =
    bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()

/** The files are UTF-16 BE with a BOM. One that was saved as UTF-8 is read too, so that `check` can report it. */
fun decode(bytes: ByteArray): String =
    if (isUtf16WithBom(bytes)) {
        String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
    } else {
        String(bytes, Charsets.UTF_8).removePrefix("\uFEFF")
    }

fun readRoots(folder: String = "minified"): List<RootFile> =
    File(folder).listFiles()!!.filter { it.isDirectory }.flatMap { dir ->
        dir.listFiles()!!.filter { it.name.endsWith(".json") }.map { file ->
            try {
                readRoot(file)
            } catch (e: Exception) {
                throw IllegalArgumentException("${file.path} is not a valid root file: ${e.message}", e)
            }
        }
    }.sortedBy { it.name }

private fun readRoot(file: File): RootFile {
    val bytes = file.readBytes()
    val json = Json.parseToJsonElement(decode(bytes)).jsonObject
    return RootFile(
        name = file.name.removeSuffix(".json"),
        letter = file.parentFile.name,
        root = json.getValue("root").jsonPrimitive.content,
        total = json.getValue("total").jsonPrimitive.int,
        diffVerses = json.getValue("diff_verses").jsonPrimitive.int,
        list = json.getValue("list").jsonArray.map { o ->
            val occ = o.jsonObject
            Occurrence(
                b = occ.getValue("b").jsonPrimitive.int,
                c = occ.getValue("c").jsonPrimitive.int,
                v = occ.getValue("v").jsonPrimitive.int,
                w = occ.getValue("w").jsonArray.map { it.jsonPrimitive.int },
            )
        },
        isReadableByApp = isUtf16WithBom(bytes),
    )
}

/** One root per line, so a change to one root is a one-line diff. */
fun indexJson(roots: List<RootFile>): String =
    roots.joinToString(",\n", "{\n", "\n}\n") {
        """"${it.name}":{"letter":"${it.letter}","total":${it.total},"diff_verses":${it.diffVerses}}"""
    }

fun splitWords(verse: String): List<String> {
    val words = mutableListOf<String>()
    for (token in TOKEN.findAll(verse)) {
        if (words.isEmpty() || LETTER.containsMatchIn(token.value)) words += token.value else words[words.lastIndex] += token.value
    }
    return words
}

fun check(only: Set<String>): Boolean {
    val text = (0 until 39).map { b ->
        Json.parseToJsonElement(File("text/$b.json").readText()).jsonArray.map { chapter ->
            (chapter as JsonArray).map { splitWords(it.jsonPrimitive.content) }
        }
    }
    val all = readRoots()
    val names = all.map { it.name }.toSet()
    val roots = if (only.isEmpty()) all else all.filter { it.name in only }
    val formatted = readRoots("formatted").associateBy { it.name }
    val irregular = readIrregularWords()
    val irregularFound = mutableSetOf<Pair<String, String>>()

    val problems = mutableListOf<String>()
    (only - names).forEach { problems += "$it: no such root (a file name has no final letters: כספ)" }
    if (only.isEmpty()) (formatted.keys - names).forEach { problems += "$it: in formatted/ but not in minified/" }
    var occurrences = 0
    for (root in roots) {
        if (!root.name.startsWith(root.letter)) problems += "${root.name}: in folder ${root.letter}"
        if (hasFinalLetter(root.name)) {
            problems += "${root.name}: a file name has no final letters (כספ), and the app asks for ${withoutFinalLetters(root.name)}.json"
        }
        val plainName = root.name.filter { it in 'א'..'ת' }
        if (plainName != root.name) {
            val plain = all.find { it.name == plainName }
            if (plain == null || plain.list == root.list) {
                problems += "${root.name}: a dot in a file name is only for a root that differs from $plainName.json, " +
                        if (plain == null) "which does not exist" else "and the two hold the same list"
            }
        }
        if (bareLetters(root.root) != bareLetters(root.name)) problems += "${root.name}: the file says its root is ${root.root}"
        if (root.list.isEmpty()) problems += "${root.name}: no occurrences"
        val words = root.list.sumOf { it.w.size }
        if (root.total != words || root.diffVerses != root.list.size) {
            problems += "${root.name}: total=${root.total} diff_verses=${root.diffVerses}, " +
                    "but the list has $words words in ${root.list.size} verses"
        }
        problems += differences(root, formatted[root.name])
        root.list.zipWithNext().filter { (a, b) -> VERSE_ORDER.compare(a, b) >= 0 }.forEach { (_, o) ->
            problems += "${root.name}: b=${o.b} c=${o.c} v=${o.v}: listed twice or out of order"
        }
        val letters = bareLetters(root.name)
        for (o in root.list) {
            val place = "${root.name}: b=${o.b} c=${o.c} v=${o.v}"
            occurrences += o.w.size
            if (o.w.isEmpty() || o.w != o.w.distinct().sorted()) {
                problems += "$place: w=${o.w} is empty, repeats a word or is out of order"
            }
            val verse = text.getOrNull(o.b)?.getOrNull(o.c - 1)?.getOrNull(o.v - 1)
            if (verse == null) {
                problems += "$place: no such verse"
                continue
            }
            val (inRange, bad) = o.w.partition { it in 1..verse.size }
            if (bad.isNotEmpty()) {
                problems += "$place: w=$bad out of range (the verse has ${verse.size} words)"
            }
            for (w in inRange) {
                val word = bareLetters(verse[w - 1])
                if (fitsRoot(letters, word)) continue
                if (word in irregular[root.name].orEmpty()) {
                    irregularFound += root.name to word
                } else {
                    problems += "$place: w=$w is $word, which does not look like a word of this root " +
                            "(a wrong verse or index? if it is right, add it to $IRREGULAR_WORDS)"
                }
            }
        }
    }
    for ((root, words) in irregular) for (word in words) {
        if ((only.isEmpty() || root in only) && root to word !in irregularFound) {
            problems += "$IRREGULAR_WORDS: $root: $word is not needed"
        }
    }
    val index = File(INDEX).takeIf { it.exists() }?.readText().orEmpty()
    val stale = if (only.isEmpty()) index != indexJson(all) else roots.any { indexJson(listOf(it)).lines()[1] !in index }
    if (stale) {
        problems += "$INDEX is out of date: run ./gradlew -q :tools:run --args=index"
    }

    problems.forEach { println(it) }
    println("${roots.size} roots, $occurrences words: ${if (problems.isEmpty()) "OK" else "${problems.size} problem(s)"}")
    return problems.isEmpty()
}

/** What is wrong with the two files of a root as files: missing, unreadable by the app, or not the same data. */
private fun differences(minified: RootFile, formatted: RootFile?): List<String> = buildList {
    if (formatted == null) {
        add("${minified.name}: not in formatted/")
        return@buildList
    }
    if (!minified.isReadableByApp || !formatted.isReadableByApp) {
        add("${minified.name}: not UTF-16 BE with a BOM, so the app cannot read it")
    }
    val same = minified.root == formatted.root && minified.total == formatted.total &&
            minified.diffVerses == formatted.diffVerses && minified.list == formatted.list
    if (!same) add("${minified.name}: formatted/ and minified/ differ")
    if (formatted.letter != minified.letter) add("${minified.name}: in formatted/${formatted.letter}, not formatted/${minified.letter}")
}
