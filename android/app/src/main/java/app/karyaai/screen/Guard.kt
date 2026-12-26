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
        "com.samsung.android.spay", // Samsung Wallet
        "com.axis.mobile",
        "com.google.android.apps.walletnfcrel", // Google Wallet
        "com.naviapp",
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

    private val digit = Regex("""[0-9०-९]""")

    /** PIN pages often draw their own number keys instead of a text box. */
    fun isSecretKeypad(words: List<String>): Boolean =
        words.count { digit.matches(it.trim().lineSequence().first()) } >= 9 &&
            words.any { it.length <= 80 && secret.containsMatchIn(it) && !postalPin.containsMatchIn(it) }

    private val pays = Regex(
        """\bpay( now|ment|ments)?\b(?! (settings|history|method))|\b(buy now|place (your )?order|send money|transfer money|add money|recharge now|proceed to (buy|pay))\b|भुगतान|पैसे भेजें|अभी खरीदें|ऑर्डर करें""",
        RegexOption.IGNORE_CASE,
    )

    /** Judged by its first line only: a chat that mentions a payment is not a pay button. */
    fun isPayButton(label: String): Boolean = pays.containsMatchIn(label.lineSequence().first().take(60))

    private val codeWords = Regex("""\b(otp|m?pin|cvv|code|password|passcode|verification)\b|ओटीपी|पिन|कोड|पासवर्ड""", RegexOption.IGNORE_CASE)
    private val codeDigits = Regex("""(?<!\d)\d(?:[ -]?\d){3,7}(?!\d)""")
    private val cardDigits = Regex("""(?<!\d)\d(?:[ -]?\d){12,18}(?!\d)""")

    /** Hides one-time codes and card numbers in messages before the words leave the phone. */
    fun mask(text: String): String {
        val noCards = cardDigits.replace(text, "••••")
        return if (codeWords.containsMatchIn(noCards)) codeDigits.replace(noCards, "••••") else noCards
    }

    fun isPrivate(packageName: String, items: List<Facts>): Boolean =
        isMoneyApp(packageName) || items.any(::isSecretField)
}
