package com.searchapk.app.data.language

import java.lang.Character.UnicodeScript
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/** Language codes, names and the prose of a Markdown text, as the answer-language checks need them. */
internal object Languages {

    // ---- codes ----------------------------------------------------------------------------

    /** Codes Java and Android still hand out for languages that have a newer one. */
    private val REPLACED = mapOf("iw" to "he", "in" to "id", "ji" to "yi", "tl" to "fil")

    /**
     * Languages a detector commonly mistakes for one another, or that a reader of one follows
     * in the other: an answer in any member counts as an answer in every member.
     */
    private val FAMILIES = listOf(
        setOf("no", "nb", "nn", "da"),
        setOf("id", "ms"),
        setOf("hr", "sr", "bs"),
        setOf("zh", "yue", "cmn"),
    )
    private val FAMILY_OF: Map<String, String> = FAMILIES.flatMap { family -> family.map { it to family.first() } }.toMap()

    /** Lowercase primary subtag of a BCP-47 tag ("pt-BR" gives "pt"); null for "und" or anything that is not a language code. */
    fun primary(tag: String): String? {
        val subtag = tag.trim().substringBefore('-').substringBefore('_').lowercase(Locale.ROOT)
        if (subtag.length !in 2..3 || subtag == "und" || !subtag.all { it in 'a'..'z' }) return null
        return REPLACED[subtag] ?: subtag
    }

    /** Whether two primary subtags name the same language or two languages of one family. */
    fun same(a: String, b: String): Boolean = family(a) == family(b)

    private fun family(code: String): String = FAMILY_OF[code] ?: code

    /**
     * Smaller languages a detector offers beside a larger one for a short question written in the
     * larger one. ML Kit, 2026-12-05: "Qual é a capital da Austrália?" is Portuguese 0.74 with
     * Galician 0.13, "¿quién es lionel messi?" Spanish 0.61 with Catalan 0.38, "من هو رئيس مصر؟"
     * Arabic 0.73 with Sindhi 0.19. Only pairs that such a question needed are listed: German with
     * Luxembourgish would read the Dutch "wie is max verstappen?" as German.
     *
     * Used only to decide what a question is written in, where their scores count for the larger
     * language; never the other way round, and they are not the [same] language to anything else.
     */
    private val LOOK_ALIKES = mapOf(
        "pt" to setOf("gl"),
        "es" to setOf("ca"),
        "ar" to setOf("sd"),
    )

    /** Whether a score for [candidate] also speaks for [language]: the same language, a relative, or a look-alike of it. */
    fun supports(candidate: String, language: String): Boolean =
        same(candidate, language) || candidate in LOOK_ALIKES[language].orEmpty()

    // ---- names ----------------------------------------------------------------------------

    /** English name of [code], e.g. "Portuguese"; the code itself when the platform has no name for it. */
    fun englishName(code: String): String =
        Locale.forLanguageTag(code).getDisplayLanguage(Locale.ENGLISH).ifBlank { code }

    /** English name, the language's own name and the code, e.g. "Portuguese (português, pt)". */
    fun describe(code: String): String {
        val locale = Locale.forLanguageTag(code)
        val english = englishName(code)
        val own = locale.getDisplayLanguage(locale)
        return when {
            english == code -> code
            own.isBlank() || own == code || own.equals(english, ignoreCase = true) -> "$english ($code)"
            else -> "$english ($own, $code)"
        }
    }

    /** Shorter alphabetic names ("Ido", "Twi", "Ewe") are also everyday words in other languages. */
    private const val MIN_NAME_LETTERS = 4

    /** Lowercase language names per language they are written in. */
    private val names = ConcurrentHashMap<String, List<String>>()

    /**
     * Whether [text] contains the name of a language, as English or one of [inLanguages] (primary
     * subtags) calls it. Names come from the platform's locale data and are matched as whole
     * words, so an inflected form ("по-русски") is not recognised.
     */
    fun namesLanguage(text: String, inLanguages: Collection<String>): Boolean {
        val lowered = text.lowercase(Locale.ROOT)
        return (listOf("en") + inLanguages).distinct().any { language ->
            namesIn(language).any { name -> containsWord(lowered, name) }
        }
    }

    private fun namesIn(language: String): List<String> = names.getOrPut(language) {
        val locale = Locale.forLanguageTag(language)
        Locale.getISOLanguages().mapNotNull { code ->
            val name = Locale.forLanguageTag(code).getDisplayLanguage(locale).lowercase(Locale.ROOT)
            name.takeIf { it.isNotBlank() && it != code && (it.length >= MIN_NAME_LETTERS || unspaced(it.first())) }
        }.distinct()
    }

    private fun containsWord(text: String, word: String): Boolean {
        var from = 0
        while (true) {
            val start = text.indexOf(word, from)
            if (start < 0) return false
            val end = start + word.length
            val opens = start == 0 || !text[start - 1].isLetter() || unspaced(word.first())
            val closes = end == text.length || !text[end].isLetter() || unspaced(word.last())
            if (opens && closes) return true
            from = start + 1
        }
    }

    /** Scripts where a name sits directly against its neighbours: no spaces, or particles attached to it. */
    fun unspaced(char: Char): Boolean = when (UnicodeScript.of(char.code)) {
        UnicodeScript.HAN, UnicodeScript.HIRAGANA, UnicodeScript.KATAKANA, UnicodeScript.HANGUL,
        UnicodeScript.THAI, UnicodeScript.LAO, UnicodeScript.KHMER, UnicodeScript.MYANMAR -> true
        else -> false
    }

    private fun latin(char: Char): Boolean = UnicodeScript.of(char.code) == UnicodeScript.LATIN

    // ---- questions ------------------------------------------------------------------------

    /** A question with its names and foreign terms set aside. */
    class Outline(
        /** The words that carry the question's own language; the question itself when nothing was set aside. */
        val skeleton: String,
        /** False for a bare name or a string of keywords, whose language says little about the user's. */
        val sentence: Boolean,
    )

    private const val SENTENCE_MARKS = "?¿!¡？！؟"

    /** Without a question mark, this many words make a sentence; fewer are as often a name ("rio de janeiro"). */
    private const val SENTENCE_WORDS = 4

    /**
     * Sets aside the words of [prose] that are names or borrowed terms rather than the user's
     * own language: in a text that mixes Latin letters with another script, the words of the
     * script with fewer words; words with a digit or an inner capital ("s25", "TypeScript"); and
     * words capitalised after the first (German nouns go too, its function words stay). Text
     * without any lowercase letter keeps its capitalised words.
     *
     * What remains reads as a sentence when it has two words and the question has a question or
     * exclamation mark, when it has [SENTENCE_WORDS] words, or when it is written in a script
     * only one language uses (kana, Hangul, Thai). Two Han characters count as one word.
     */
    fun outline(prose: String): Outline {
        val words = prose.split(' ').filter { it.any(Char::isLetter) }
        val latinWords = words.count { word -> word.all { !it.isLetter() || latin(it) } }
        val latinText = latinWords > words.size - latinWords
        val cased = prose.any(Char::isLowerCase)
        var count = 0
        var ownScript = false
        val kept = words.mapIndexedNotNull { index, word ->
            val own = if (latinText) {
                word.takeIf { it.all { char -> !char.isLetter() || latin(char) } }
            } else {
                word.filterNot { it.isLetter() && latin(it) }.takeIf { it.any(Char::isLetter) }
            } ?: return@mapIndexedNotNull null
            val packed = own.count(::unspaced)
            if (packed > 0) {
                count += (packed + 1) / 2
                if (own.any { unspaced(it) && UnicodeScript.of(it.code) != UnicodeScript.HAN }) ownScript = true
                return@mapIndexedNotNull own
            }
            val letters = own.filter(Char::isLetter)
            val capitalised = letters.drop(1).any(Char::isUpperCase) || (index > 0 && letters.first().isUpperCase())
            if (own.any(Char::isDigit) || (cased && capitalised)) return@mapIndexedNotNull null
            count++
            own
        }
        return Outline(
            skeleton = if (kept == words) prose else kept.joinToString(" "),
            sentence = ownScript || count >= SENTENCE_WORDS || (count >= 2 && prose.any { it in SENTENCE_MARKS }),
        )
    }

    // ---- prose ----------------------------------------------------------------------------

    private val FENCED_CODE = Regex("""(?s)(```|~~~).*?(?:\1|\z)""")
    private val INLINE_CODE = Regex("""`[^`\n]*`""")
    private val LINK = Regex("""!?\[([^\]]*)]\([^)]*\)""")
    private val URL = Regex("""(?:https?://|www\.)\S+""")
    private val CITATION = Regex("""\[\d+(?:\s*[,–-]\s*\d+)*]""")
    private val TAG = Regex("""<[^>\n]{1,80}>""")
    private val MARKUP = Regex("""[#*_~|>`\\]+""")
    private val WHITESPACE = Regex("""\s+""")

    /**
     * [markdown] without what says nothing about the language it is written in: code, URLs, link
     * targets, citation markers, HTML tags and Markdown punctuation. A code fence still open at
     * the end (a stream cut mid-block) is dropped to the end.
     */
    fun prose(markdown: CharSequence): String =
        markdown.replace(FENCED_CODE, " ")
            .replace(INLINE_CODE, " ")
            .replace(LINK, "$1")
            .replace(URL, " ")
            .replace(CITATION, " ")
            .replace(TAG, " ")
            .replace(MARKUP, " ")
            .replace(WHITESPACE, " ")
            .trim()
}
