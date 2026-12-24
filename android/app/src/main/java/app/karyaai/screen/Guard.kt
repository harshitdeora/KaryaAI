package app.karyaai.screen

/**
 * Screens KaryaAI must not read, point at or type on. This is plain code, so it holds
 * whatever the model says.
 */
object Guard {
    /** What the guard needs to know about one thing on the screen. */
    data class Facts(val text: String, val isPassword: Boolean, val isField: Boolean)

    private val moneyApps = setOf(
        "com.phonepe.app",
        "net.one97.paytm",
        "com.google.android.apps.nbu.paisa.user", // Google Pay
        "in.org.npci.upiapp", // BHIM
        "com.dreamplug.androidapp", // CRED
        "com.csam.icici.bank.imobile",
        "com.snapwork.hdfc",
        "com.sbi.lotusintouch",
        "com.sbi.SBIFreedomPlus",
        "com.freecharge.android",
        "com.mobikwik_new",
        "com.jio.myjio.finance",
    )
    private val moneyWords = setOf("bank", "banking", "upi", "wallet", "pay", "payments", "netbanking", "mpin", "paisa")
    private val secret = Regex(
        """\b(m?pin|otp|cvv|cvc|password|passcode|passwd|upi pin|card number)\b|पासवर्ड|ओटीपी|पिन(?!\s*कोड)|कार्ड नंबर""",
        RegexOption.IGNORE_CASE,
    )
    private val postalPin = Regex("""pin\s*code|पिन\s*कोड""", RegexOption.IGNORE_CASE)

    fun isMoneyApp(packageName: String): Boolean {
        if (packageName in moneyApps) return true
        val parts = packageName.lowercase().split('.', '_', '-')
        return parts.any { it in moneyWords || it.endsWith("bank") }
    }

    /** A box that takes a PIN, OTP, password or card number. */
    fun isSecretField(item: Facts): Boolean =
        item.isPassword || (item.isField && secret.containsMatchIn(item.text) && !postalPin.containsMatchIn(item.text))

    fun isPrivate(packageName: String, items: List<Facts>): Boolean =
        isMoneyApp(packageName) || items.any(::isSecretField)
}
