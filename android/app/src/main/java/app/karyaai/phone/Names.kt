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
