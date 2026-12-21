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
        """\bproceed\s+to\s+(pay|payment|checkout)\b""",
        """\bplace\s+(your\s+)?order\b""",
        """\bconfirm\s+(order|payment|purchase)\b""",
        """\bcheck\s*out\b""",
        """\b(slide|swipe)\s+to\s+(pay|order|confirm)\b""",
        """\bbuy\s+now\b""",
        """\b(complete|make)\s+(purchase|payment)\b""",
        """\badd\s+money\b""",
        """\bsend\s+money\b""",
        """\btransfer\s+money\b""",
    ).map(::Regex)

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
    ).map { Regex("(?<![\\p{L}\\p{M}])(?:$it)(?![\\p{L}\\p{M}])") }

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

    fun isPaymentUiText(text: String?): Boolean {
        if (text.isNullOrBlank()) return false
        val normalised = normalise(text)
        return paymentUiPatterns.any { it.containsMatchIn(normalised) }
    }

    fun isSecretField(hint: String?): Boolean {
        if (hint.isNullOrBlank()) return false
        val normalised = normalise(hint)
        if (secretFieldPatterns.any { it.containsMatchIn(normalised) }) return true
        val nfc = Normalizer.normalize(hint, Normalizer.Form.NFC)
        return hindiSecretFieldPatterns.any { it.containsMatchIn(nfc) }
    }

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
