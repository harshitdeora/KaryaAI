package app.karyaai.net

/** Where the server is, and its password, as in the code that `server/share.ps1` shows on the laptop. */
data class LaptopLink(val server: String, val token: String)

private val HOST = Regex("""https://[a-z0-9-]+(\.[a-z0-9-]+)+""")
private val TOKEN = Regex("""[A-Za-z0-9_-]{16,128}""")

/** Null for any other code, such as one for a payment or a website. The connection has to be encrypted. */
fun laptopLink(scanned: String): LaptopLink? {
    val lines = scanned.trim().lines()
    if (lines.size != 3 || lines[0] != "karyaai" || !HOST.matches(lines[1]) || !TOKEN.matches(lines[2])) return null
    return LaptopLink(lines[1], lines[2])
}
