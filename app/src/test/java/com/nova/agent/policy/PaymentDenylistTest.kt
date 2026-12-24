package com.nova.agent.policy

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PaymentDenylistTest {

    @Test fun `payment buttons are detected`() {
        listOf(
            "Pay", "PAY", "Pay ₹249", "Pay now", "Place order", "Place Order", "Place your order",
            "Proceed to pay", "Proceed to Payment", "Proceed to checkout", "Checkout", "Check out",
            "Slide to pay", "Swipe to Pay", "Buy now", "Buy Now", "Confirm order", "Confirm payment",
            "Make payment", "Complete purchase", "Add money", "Send money", "btn_placeOrder", "checkoutButton",
            "  pay  ", "Pay via UPI", "Payment options",
            "Place my order", "Place COD order", "Complete order", "Complete your order", "Submit order", "Confirm your order",
            "Buy it now", "Finish order", "Make a purchase",
        ).forEach { assertTrue("expected payment: \"$it\"", PaymentDenylist.isPaymentUiText(it)) }
    }

    @Test fun `ordinary buttons are not payment buttons`() {
        listOf(
            "Add to cart", "Add", "Display", "Replay", "Play", "Playlist", "Search", "View cart",
            "Amul Taaza Toned Milk 1 L", "Apply coupon", "Payload", "Spay", "Repayment schedule info",
            "Order history", "Track your order", "Order placed", "Buy again", "", null,
        ).forEach { assertFalse("expected NOT payment: \"$it\"", PaymentDenylist.isPaymentUiText(it)) }
    }

    @Test fun `payment and banking packages are detected`() {
        listOf(
            "com.phonepe.app", "com.google.android.apps.nbu.paisa.user", "net.one97.paytm",
            "in.org.npci.upiapp", "com.sbi.lotusintouch", "com.csam.icici.bank.imobile", "com.snapwork.hdfc",
            "com.axis.mobile", "com.msf.kbank.mobile", "com.dreamplug.androidapp", "COM.PHONEPE.APP",
            "com.someco.banking.app", "com.example.upi.client", "com.example.wallet",
        ).forEach { assertTrue("expected payment package: $it", PaymentDenylist.isPaymentPackage(it)) }
    }

    @Test fun `ordinary packages are allowed`() {
        listOf(
            "com.instagram.android", "com.google.android.apps.maps", "com.zeptoconsumerapp", "in.swiggy.android",
            "com.whatsapp", "com.spotify.music", "com.google.android.youtube", null, "",
        ).forEach { assertFalse("expected ordinary package: $it", PaymentDenylist.isPaymentPackage(it)) }
    }

    @Test fun `payment app labels are detected`() {
        listOf("PhonePe", "Google Pay", "GPay", "Paytm", "BHIM", "HDFC Bank", "YONO SBI Banking", "Amazon Pay", "PayPal", "CRED")
            .forEach { assertTrue("expected payment label: $it", PaymentDenylist.isPaymentAppLabel(it)) }
        listOf("Instagram", "Maps", "Zepto", "Spotify", "Display Tester", "Credit Score Tips")
            .forEach { assertFalse("expected ordinary label: $it", PaymentDenylist.isPaymentAppLabel(it)) }
    }

    @Test fun `secret fields are detected`() {
        listOf(
            "Password", "Enter OTP", "One time password", "CVV", "cvc", "Enter UPI PIN", "PIN", "MPIN",
            "Card number", "card_no", "Expiry (MM/YY)", "Verification code", "Security code", "passcode",
            "et_otp", "upiPinInput",
        ).forEach { assertTrue("expected secret field: \"$it\"", PaymentDenylist.isSecretField(it)) }
    }

    @Test fun `ordinary fields are allowed, including postal PIN code`() {
        listOf("Search for products", "Name", "Address line 1", "PIN code", "Pincode", "Message", "Spinner", null)
            .forEach { assertFalse("expected ordinary field: \"$it\"", PaymentDenylist.isSecretField(it)) }
    }

    @Test fun `Hindi secret fields are detected`() {
        listOf("पासवर्ड डालें", "ओटीपी दर्ज करें", "पिन", "यूपीआई पिन", "एमपिन", "सीवीवी", "कार्ड नंबर", "सत्यापन कोड", "पासकोड")
            .forEach { assertTrue("expected secret field: \"$it\"", PaymentDenylist.isSecretField(it)) }
    }

    @Test fun `Hindi postal PIN code and ordinary Hindi fields are allowed`() {
        listOf("पिन कोड", "पिनकोड", "नाम", "पता", "संदेश", "खोजें")
            .forEach { assertFalse("expected ordinary field: \"$it\"", PaymentDenylist.isSecretField(it)) }
    }

    @Test fun `irreversible UI words are sensitive`() {
        listOf("Send", "Post", "Share", "Delete", "Remove", "Book ride", "Submit", "Confirm", "Transfer",
            "Uninstall", "Accept", "Subscribe", "Follow", "Call", "send_button")
            .forEach { assertTrue("expected sensitive: $it", PaymentDenylist.isSensitiveUiText(it)) }
        listOf("Search", "Add to cart", "Back", "Sender details", "Following list", "Callback info")
            .forEach { assertFalse("expected not sensitive: $it", PaymentDenylist.isSensitiveUiText(it)) }
    }
}
