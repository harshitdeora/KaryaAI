package app.karyaai.phone

import android.icu.text.Transliterator
import android.os.Build

/** Compares names the way people say them: "राहुल" and "Rahul" are the same person. */
object Names {
    private val toLatin: Transliterator? by lazy {
        if (Build.VERSION.SDK_INT >= 29) Transliterator.getInstance("Any-Latin; Latin-ASCII") else null
    }

    enum class Match { Exact, Partial, None }

    fun compare(wanted: String, shown: String, latin: (String) -> String = ::latin): Match {
        val a = words(latin(wanted))
        val b = words(latin(shown))
        return when {
            a.isEmpty() || b.isEmpty() -> Match.None
            a == b -> Match.Exact
            b.containsAll(a) -> Match.Partial
            else -> Match.None
        }
    }

    /** What WhatsApp adds to the name of the user's own chat, in each of its languages: "Asha (You)". */
    val YOU = listOf("You", "आप", "तुम्ही", "आपण", "আপনি", "તમે", "ನೀವು", "നിങ്ങൾ", "ଆପଣ", "ਤੁਸੀਂ", "நீங்கள்", "మీరు")
    private val own = Regex(".*\\((?:${YOU.joinToString("|")})\\)", RegexOption.IGNORE_CASE)

    /** Whether this is the user's chat with themselves. */
    fun isOwnChat(shown: String): Boolean = own.matches(shown.filterNot { it in "\u200e\u200f\u2068\u2069" }.trim())

    /** Which of the [names] on the buttons the user said. Null if none, or if it could be more than one. */
    fun choose(said: String, names: List<String>, latin: (String) -> String = ::latin): String? {
        names.firstOrNull { it == said }?.let { return it }
        val matches = names.map { it to compare(it, said, latin) }
        return matches.singleOrNull { it.second == Match.Exact }?.first
            ?: names.singleOrNull { compare(said, it, latin) != Match.None }
            // "Rahul Office wale ko" has more words than the name.
            ?: matches.filter { it.second == Match.Partial }.map { it.first }.let { found -> found.singleOrNull { name -> found.all { it == name || it in name } } }
    }

    /**
     * Whether two spellings can be one name: Deepak and दीपक, but not राहुल and Ravi, which the model has offered as
     * a second spelling. A photo must not go to someone else because of that. Vowels are written in too many ways to count.
     */
    fun sameSound(one: String, other: String, latin: (String) -> String = ::latin): Boolean {
        val a = consonants(latin(one))
        return a.isNotEmpty() && a == consonants(latin(other))
    }

    private fun consonants(text: String): String = text.lowercase()
        .replace("ph", "f").replace("x", "ks").replace(Regex("[^b-df-gj-np-tvwz]"), "").replace(Regex("(.)\\1+"), "$1")
        .map { ALIKE[it] ?: it }.joinToString("")

    private val ALIKE = mapOf('w' to 'v', 'z' to 'j', 'q' to 'k', 'c' to 'k')

    private fun latin(text: String): String = toLatin?.transliterate(text) ?: text

    /**
     * Each word without its short "a" sounds and doubled letters, because spellings differ
     * there: Rahul, Raahul and rāhula all become "rhul".
     */
    private fun words(text: String): List<String> = text.lowercase()
        .split(Regex("[^\\p{L}\\p{N}]+"))
        .filter { it.isNotEmpty() }
        .map { word -> word.replace("a", "").replace(Regex("(.)\\1+"), "$1").ifEmpty { word } }
}
