package com.nova.agent.policy

import java.text.Normalizer
import java.util.Locale

/**
 * Deterministic matchers for things Nova must never touch, plus irreversible-action words.
 * Matching is on whole words of normalised text so "Display" or "Replay" never match "pay".
 */
object PaymentDenylist {

    /** Payment, wallet, UPI and banking apps (exact package names). */
    val paymentPackages: Set<String> = setOf(
        "com.phonepe.app",                          // PhonePe
        "com.google.android.apps.nbu.paisa.user",   // Google Pay (India)
        "com.google.android.apps.walletnfcrel",     // Google Wallet
        "net.one97.paytm",                          // Paytm
        "in.org.npci.upiapp",                       // BHIM
        "com.dreamplug.androidapp",                 // CRED
        "com.mobikwik_new",                         // MobiKwik
        "com.freecharge.android",                   // Freecharge
        "com.amazon.pay",                           // Amazon Pay
        "com.paypal.android.p2pmobile",             // PayPal
        "money.super.payments",                     // super.money
        "com.naviapp",                              // Navi
        "com.sbi.lotusintouch",                     // SBI YONO
        "com.sbi.SBIFreedomPlus",                   // SBI YONO Lite
        "com.sbi.upi",                              // BHIM SBI Pay
        "com.csam.icici.bank.imobile",              // ICICI iMobile
        "com.snapwork.hdfc",                        // HDFC Bank
        "com.hdfcbank.payzapp",                     // PayZapp
        "com.axis.mobile",                          // Axis Mobile
        "com.msf.kbank.mobile",                     // Kotak
        "com.bankofbaroda.mconnect",                // Bank of Baroda
        "com.infrasofttech.indianbank",             // Indian Bank
        "com.pnb.pnbone",                           // PNB ONE
        "com.canarabank.mobility",                  // Canara ai1
        "com.unionbankofindia.vyom",                // Union Bank Vyom
        "com.fss.idfcpay",                          // IDFC FIRST
        "com.idfcfirstbank.optimus",                // IDFC FIRST Bank
        "com.yesbank.iris",                         // YES Bank
        "com.indusind.indie",                       // IndusInd INDIE
        "com.jio.myjio.jiofinance",                 // Jio Finance
    )

    /** Package fragments that indicate banking/payment apps not listed above. */
    private val packageFragments = listOf(".bank", "bank.", "banking", ".upi", "upi.", ".pay.", "wallet", "payment")

    /** Whole words in an app's label that mark it as a payment or banking app. */
    private val appLabelWords = Regex("""\b(bank|banking|upi|wallet|pay|paytm|phonepe|gpay|bhim|paypal|payzapp|cred)\b""")

    /** Buttons and links that complete or move toward a payment. */
    private val paymentUiPatterns = listOf(
        """\bpay\b""",
        """\bpayments?\b""",
        """\bpay\s*now\b""",
        """\bproceed\s+to\s+(pay|payment|checkout|buy)\b""",
        // "Place my order", "Complete order", "Submit COD order".
        """\b(place|confirm|complete|submit|finish)\s+((my|your|the|this|an?|cod)\s+)*(order|payment|purchase)\b""",
        // Not "Check out this video", and not a hotel's check-out date.
        """\bcheck\s*out\b(?!\s+(?:this|these|our|how|what|why|new|date|time|(?:mon|tue|wed|thu|fri|sat|sun)[a-z]*|""" +
            """\d{1,2}\s+(?:jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*)\b)""",
        """\b(slide|swipe)\s+to\s+(pay|order|confirm|buy)\b""",
        """\bmake\s+(a\s+)?purchase\b""",
        """\bbuy\s+((it|this)\s+)?now\b""",
        """\badd\s+money\b""",
        """\bsend\s+money\b""",
        """\btransfer\s+money\b""",
    ).map(::Regex)

    /** The same on a Hindi button, matched on the original script (normalise() keeps only Latin letters). */
    private val hindiPaymentPatterns = listOf(
        "भुगतान", "पेमेंट", "पेमेन्ट", "पे\\s*करें", "चेक\\s*आउट", "(?:अभी\\s*)?खरीदें", "(?:ऑर्डर|आर्डर|ऑडर)\\s*(?:करें|दें|प्लेस|कन्फर्म)",
        "पैसे\\s*(?:भेजें|जोड़ें|डालें|ट्रांसफर)",
    ).map(::wholeHindiWords)

    /**
     * Offers printed on product cards and pages. In a long text they say nothing about what the
     * control does; see [withoutOffersIfPaying].
     */
    private val offers = Regex(
        """\b(?:with|using|via|as|on|from) (?:your )?amazon pay(?: (?:later|balance|icici|credit|card|bank|wallet|cashback))*\b|""" +
            """\bamazon pay (?:later|balance|icici|cashback|rewards?)(?: (?:credit|card|bank))*\b|""" +
            """\bpay (?:on|at) (?:delivery|your doorstep)\b(?!\s*$)"""
    )

    /** Signs that a long text is a bar at the end of an order and not a product: nothing in it is an offer. */
    private val orderBar = Regex(
        """\b(?:continue|proceed|confirm|place|swipe|slide|order|book|buy|checkout) (?:with|using|via|by|on|from)\b|""" +
            """\btotal\b|\bto pay\b|\bdeliver(?:ing)? to\b"""
    )

    /** Fields Nova may never type into. "PIN code" (Indian postal code) is deliberately allowed. */
    private val secretFieldPatterns = listOf(
        """\bpassword\b""",
        """\bpasscode\b""",
        """\botp\b""",
        """\bone\s+time\s+(password|code)\b""",
        """\bverification\s+code\b""",
        """\bcvv\b""",
        """\bcvc\b""",
        """\bm?pin\b(?!\s*code)""",
        """\bupi\b""",
        """\bcard\s*(number|no)\b""",
        """\bexpiry\b""",
        """\bsecurity\s+code\b""",
    ).map(::Regex)

    /**
     * The same fields labelled in Hindi, matched as whole words on the original script (normalise()
     * keeps only Latin letters). पिन कोड / पिनकोड (postal code) stays allowed, as in English.
     */
    private val hindiSecretFieldPatterns = listOf(
        "पासवर्ड", "पासकोड", "ओटीपी", "सीवीवी", "एमपिन", "यूपीआई", "सत्यापन\\s*कोड", "सुरक्षा\\s*कोड", "कार्ड\\s*(नंबर|संख्या)",
        "गुप्त\\s*(कोड|संख्या|अंक)", "पिन(?!\\s*कोड)",
    ).map(::wholeHindiWords)

    /** Taps on these are irreversible and need confirmation. */
    private val sensitiveUiWords = Regex(
        """\b(send|post|share|delete|remove|book|submit|confirm|transfer|uninstall|accept|subscribe|follow|call)\b"""
    )

    /**
     * Screens Nova never reads or drives through accessibility: permission prompts, app
     * installers, the lock screen and shade, Google Play (purchases) and Play services (account
     * and payment sheets shown inside other apps), and Nova itself (its own safety settings).
     */
    private val guardedSystemPackages = setOf(
        "com.android.systemui",
        "com.android.vending",
        "com.google.android.gms",
        "com.android.permissioncontroller",
        "com.google.android.permissioncontroller",
        "com.android.packageinstaller",
        "com.google.android.packageinstaller",
        "com.nova.agent",
    )
    private val guardedFragments = listOf("permissioncontroller", "packageinstaller", "securitypermission", "keyguard")

    /** System Settings (also on OxygenOS): screen actions there need a confirmation. */
    private val systemSettingsPackages = setOf(
        "com.android.settings", "com.oplus.settings", "com.oneplus.settings",
        // Settings search runs in its own package and has inline switches (e.g. "Dark theme").
        "com.google.android.settings.intelligence", "com.android.settings.intelligence",
    )

    fun isGuardedSystemPackage(packageName: String?): Boolean {
        if (packageName.isNullOrBlank()) return false
        val pkg = packageName.lowercase(Locale.ROOT)
        return pkg in guardedSystemPackages || guardedFragments.any { pkg.contains(it) }
    }

    fun isSystemSettingsPackage(packageName: String?): Boolean =
        !packageName.isNullOrBlank() && packageName.lowercase(Locale.ROOT) in systemSettingsPackages

    fun isPaymentPackage(packageName: String?): Boolean {
        if (packageName.isNullOrBlank()) return false
        val pkg = packageName.lowercase(Locale.ROOT)
        if (paymentPackages.any { it.lowercase(Locale.ROOT) == pkg }) return true
        return packageFragments.any { pkg.contains(it) }
    }

    /** Checks both the word-split form ("Phone Pe") and the original words ("PhonePe"). */
    fun isPaymentAppLabel(label: String?): Boolean {
        if (label.isNullOrBlank()) return false
        val plainWords = label.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), " ")
        return appLabelWords.containsMatchIn(normalise(label)) || appLabelWords.containsMatchIn(plainWords)
    }

    fun isPaymentUiText(text: String?): Boolean =
        !text.isNullOrBlank() && (firstPaymentWord(normalise(text)) != null || isHindiPaymentText(text))

    fun isHindiPaymentText(text: String): Boolean = nfc(text).let { t -> hindiPaymentPatterns.any { it.containsMatchIn(t) } }

    /** [text] as it is, unless it only sounds like paying because of the offers in it; then without them. */
    fun withoutOffersIfPaying(text: String): String {
        if (!isPaymentUiText(text) || isHindiPaymentText(text)) return text
        val normalised = normalise(text)
        return if (orderBar.containsMatchIn(normalised)) text else normalised.replace(offers, " ").trim()
    }

    /** The end of an order, in one line: "Total ₹499", "Continue with …". */
    fun isOrderBar(text: String): Boolean = orderBar.containsMatchIn(normalise(text))

    /** Where the first payment wording starts in [normalised] text, or null. */
    fun firstPaymentWord(normalised: String): Int? = paymentUiPatterns.mapNotNull { it.find(normalised)?.range?.first }.minOrNull()

    fun isSecretField(hint: String?): Boolean {
        if (hint.isNullOrBlank()) return false
        val normalised = normalise(hint)
        if (secretFieldPatterns.any { it.containsMatchIn(normalised) }) return true
        val nfc = nfc(hint)
        return hindiSecretFieldPatterns.any { it.containsMatchIn(nfc) }
    }

    /** One spelling for Hindi letters that can be written in two ways (ड़, फ़). */
    fun nfc(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFC)

    private fun wholeHindiWords(pattern: String) = Regex("(?<![\\p{L}\\p{M}])(?:${nfc(pattern)})(?![\\p{L}\\p{M}])")

    /** Any mention of an irreversible action, wherever it stands. [SensitiveActions] is the finer check for one control. */
    fun isSensitiveUiText(text: String?): Boolean =
        !text.isNullOrBlank() && sensitiveUiWords.containsMatchIn(normalise(text))

    /**
     * Lowercase, strip accents, split camelCase and view ids ("btn_placeOrder" -> "btn place order"),
     * and turn punctuation into spaces so word boundaries work.
     */
    fun normalise(text: String): String {
        val decomposed = Normalizer.normalize(text, Normalizer.Form.NFKD).replace(Regex("\\p{M}+"), "")
        val camelSplit = decomposed.replace(Regex("([a-z])([A-Z])"), "$1 $2")
        return camelSplit.lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9₹]+"), " ")
            .trim()
    }
}
