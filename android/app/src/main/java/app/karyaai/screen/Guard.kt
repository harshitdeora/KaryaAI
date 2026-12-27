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
        "com.phonepe.app.business",
        "net.one97.paytm",
        "com.paytm.business",
        "com.paytmmoney",
        "com.google.android.apps.nbu.paisa.user", // Google Pay
        "in.org.npci.upiapp", // BHIM
        "com.dreamplug.androidapp", // CRED
        "com.csam.icici.bank.imobile",
        "com.snapwork.hdfc",
        "com.sbi.lotusintouch",
        "com.sbi.SBIFreedomPlus",
        "com.Version1", // PNB One
        "com.fss.indus", // IndusMobile
        "com.freecharge.android",
        "com.mobikwik_new",
        "com.jio.myjio.finance",
        "com.samsung.android.spay", // Samsung Wallet
        "com.axis.mobile",
        "com.google.android.apps.walletnfcrel", // Google Wallet
        "com.naviapp",
        "com.bharatpe.app",
        "indwin.c3.shareapp", // Slice
        "com.nextbillion.groww", // Groww
        "com.zerodha.kite3", // Zerodha Kite
        "com.kreditbee.android",
    )
    private val moneyWords = setOf("bank", "banking", "upi", "wallet", "pay", "payments", "netbanking", "mpin", "paisa")
    // In Tamil and Malayalam, PIN is spelled like "after" or "back", which begins many everyday words, such as "feedback" and "follow".
    // So there it has to be a whole word, with or without the Tamil ending in "enter your PIN".
    private const val TAMIL_PIN = """பின்(?:னை)?(?![\p{L}\p{M}])(?!\s*கோடு)"""
    private const val MALAYALAM_PIN = """പിൻ(?![\p{L}\p{M}])(?!\s*കോഡ്)"""

    private val secret = Regex(
        """\b(m?pin|otp|cvv|cvc|password|passcode|passwd|upi pin|card number)\b""" +
            """|पासवर्ड|ओटीपी|पिन(?!\s*कोड)|कार्ड नंबर""" + // Hindi / Marathi
            """|পাসওয়ার্ড|ওটিপি|পিন(?!\s*কোড)|কার্ড নম্বর""" + // Bengali
            """|પાસવર્ડ|ઓટીપી|પિન(?!\s*કોડ)|કાર્ડ નંબર""" + // Gujarati
            """|ಪಾಸ್‌ವರ್ಡ್|ಪಾಸ್ವರ್ಡ್|ಒಟಿಪಿ|ಪಿನ್(?!\s*ಕೋಡ್)|ಕಾರ್ಡ್ ಸಂಖ್ಯೆ""" + // Kannada
            """|പാസ്‌വേഡ്|ഒടിപി|$MALAYALAM_PIN|കാർഡ് നമ്പർ""" + // Malayalam
            """|ପାସୱାର୍ଡ|ଓଟିପି|ପିନ୍(?!\s*କୋଡ୍)|କାର୍ଡ ନମ୍ବର""" + // Odia
            """|ਪਾਸਵਰਡ|ਓਟੀਪੀ|ਪਿੰਨ(?!\s*ਕੋਡ)|ਕਾਰਡ ਨੰਬਰ""" + // Punjabi
            """|கடவுச்சொல்|பாஸ்வேர்ட்|ஓடிபி|$TAMIL_PIN|கார்டு எண்""" + // Tamil
            """|పాస్‌వర్డ్|ఓటీపీ|పిన్(?!\s*కోడ్)|కార్డ్ నంబర్""", // Telugu
        RegexOption.IGNORE_CASE,
    )
    private val postalPin = Regex(
        """pin\s*code|पिन\s*कोड|পিন\s*কোড|પિન\s*કોડ|ಪಿನ್\s*ಕೋಡ್|പിൻ\s*കോഡ്|ପିନ୍\s*କୋଡ୍|ਪਿੰਨ\s*ਕੋਡ|பின்\s*கோடு|పిన్\s*కోడ్""",
        RegexOption.IGNORE_CASE,
    )

    fun isMoneyApp(packageName: String): Boolean {
        if (packageName in moneyApps) return true
        val parts = packageName.lowercase().split('.', '_', '-')
        return parts.any { it in moneyWords || it.endsWith("bank") }
    }

    /** A box that takes a PIN, OTP, password or card number. */
    fun isSecretField(item: Facts): Boolean =
        item.isPassword || (item.isField && secret.containsMatchIn(item.text) && !postalPin.containsMatchIn(item.text))

    private val digit = Regex("""[0-9०-९০-৯૦-૯೦-೯൦-൯୦-୯੦-੯௦-௯౦-౯]""")

    /** PIN pages often draw their own number keys instead of a text box. */
    fun isSecretKeypad(words: List<String>): Boolean =
        words.count { digit.matches(it.trim().lineSequence().first()) } >= 9 &&
            words.any { it.length <= 80 && secret.containsMatchIn(it) && !postalPin.containsMatchIn(it) }

    private val pays = Regex(
        """\bpay( now|ment|ments)?\b(?! (settings|history|method))|\b(buy now|place (your )?order|send money|transfer money|add money|recharge now|proceed to (buy|pay))\b""" +
            """|भुगतान|पैसे भेजें|पैसे पाठवा|अभी खरीदें|आता खरेदी करा|ऑर्डर करें|ऑर्डर करा""" +
            """|টাকা পাঠান|পেমেন্ট|এখনই কিনুন|অর্ডার করুন""" +
            """|ચુકવણી|પૈસા મોકલો|હમણાં ખરીદો|ઓર્ડર કરો""" +
            """|ಪಾವತಿ|ಪಾವತಿಸಿ|ಹಣ ಕಳುಹಿಸಿ|ಈಗ ಖರೀದಿಸಿ|ಆರ್ಡರ್ ಮಾಡಿ""" +
            """|പണമടയ്ക്കുക|പണം അയയ്ക്കുക|ഇപ്പോൾ വാങ്ങുക|ഓർഡർ ചെയ്യുക""" +
            """|ଟଙ୍କା ପଠାନ୍ତୁ|ପେମେଣ୍ଟ|ଏବେ କିଣନ୍ତୁ|ଅର୍ଡର କରନ୍ତୁ""" +
            """|ਭੁਗਤਾਨ|ਪੈਸੇ ਭੇਜੋ|ਹੁਣੇ ਖਰੀਦੋ|ਆਰਡਰ ਕਰੋ""" +
            """|பணம் செலுத்து|பணம் அனுப்பு|இப்போது வாங்கு|ஆர்டர் செய்""" +
            """|చెల్లించండి|డబ్బు పంపండి|ఇప్పుడే కొనండి|ఆర్డర్ చేయండి""",
        RegexOption.IGNORE_CASE,
    )

    /** Judged by its first line only: a chat that mentions a payment is not a pay button. */
    fun isPayButton(label: String): Boolean = pays.containsMatchIn(label.lineSequence().first().take(60))

    private val codeWords = Regex(
        """\b(otp|m?pin|cvv|code|password|passcode|verification)\b""" +
            """|ओटीपी|पिन|कोड|पासवर्ड""" +
            """|ওটিপি|পিন|কোড|পাসওয়ার্ড""" +
            """|ઓટીપી|પિન|કોડ|પાસવર્ડ""" +
            """|ಒಟಿಪಿ|ಪಿನ್|ಕೋಡ್|ಪಾಸ್‌ವರ್ಡ್|ಪಾಸ್ವರ್ಡ್""" +
            """|ഒടിപി|$MALAYALAM_PIN|കോഡ്|പാസ്‌വേഡ്""" +
            """|ଓଟିପି|ପିନ୍|କୋଡ୍|ପାସୱାର୍ଡ""" +
            """|ਓਟੀਪੀ|ਪਿੰਨ|ਕੋਡ|ਪਾਸਵਰਡ""" +
            """|ஓடிபி|$TAMIL_PIN|கோடு|கடவுச்சொல்|குறியீடு""" +
            """|ఓటీపీ|పిన్|కోడ్|పాస్‌వర్డ్""",
        RegexOption.IGNORE_CASE,
    )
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
