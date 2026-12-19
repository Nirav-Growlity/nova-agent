package com.nova.agent.exec

import android.Manifest
import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.telecom.TelecomManager
import android.telephony.PhoneNumberUtils
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import com.nova.agent.core.EventLog
import com.nova.agent.core.NovaEvent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/** What kind of number a contact's entry is, before Nova dials or texts it. Pure, unit-tested. */
sealed class DialTarget {
    data class Normal(val number: String) : DialTarget()
    /** Emergency numbers are never auto-dialled: the dialer opens with it filled in. */
    data class Emergency(val number: String) : DialTarget()
    /** USSD / MMI codes (*123#) and carrier short codes are refused: they can change settings or charge. */
    data object Code : DialTarget()
    data object Invalid : DialTarget()

    companion object {
        /** Real subscriber numbers have at least this many digits; shorter ones are service codes. */
        const val MIN_DIGITS = 7

        fun classify(raw: String, isEmergency: (String) -> Boolean): DialTarget {
            val number = raw.trim()
            if (number.any { it == '*' || it == '#' }) return Code
            val digits = number.filter { it.isDigit() }
            if (digits.isEmpty() || number.any { !(it.isDigit() || it.isWhitespace() || it in "+-()./") }) return Invalid
            if (isEmergency(digits)) return Emergency(digits)
            if (digits.length < MIN_DIGITS) return Code
            return Normal(number)
        }
    }
}

/** Calls and SMS through the default SIM. Numbers stay on the phone; only results go back. */
class Telephony(private val context: Context, private val log: EventLog) {
    private val telephony = context.getSystemService(TelephonyManager::class.java)
    private val requestCodes = AtomicInteger(0)

    fun canCall() = granted(Manifest.permission.CALL_PHONE)
    fun canSms() = granted(Manifest.permission.SEND_SMS)

    /** Country of the SIM/network for formatting numbers, e.g. "IN". */
    fun countryIso(): String =
        (telephony?.networkCountryIso?.takeIf { it.isNotBlank() } ?: telephony?.simCountryIso?.takeIf { it.isNotBlank() } ?: "in")
            .uppercase(Locale.ROOT)

    fun classify(number: String): DialTarget = DialTarget.classify(number) { digits ->
        runCatching { telephony?.isEmergencyNumber(digits) == true }.getOrDefault(false) || digits in FALLBACK_EMERGENCY
    }

    /** International format without "+", as wa.me / api.whatsapp.com expect: 919845012345. */
    fun e164Digits(number: String): String? =
        PhoneNumberUtils.formatNumberToE164(number, countryIso())?.removePrefix("+")

    /** False when Android is set to "ask every time" for calls (or there's no SIM). */
    fun hasDefaultCallSim() = SubscriptionManager.getDefaultVoiceSubscriptionId() != SubscriptionManager.INVALID_SUBSCRIPTION_ID
    fun hasDefaultSmsSim() = SubscriptionManager.getDefaultSmsSubscriptionId() != SubscriptionManager.INVALID_SUBSCRIPTION_ID

    /** Places the call through the system phone app. False if CALL_PHONE was revoked meanwhile. */
    fun placeCall(number: String): Boolean = try {
        context.getSystemService(TelecomManager::class.java)
            .placeCall(Uri.fromParts("tel", number, null), null)
        true
    } catch (e: SecurityException) {
        log.error("Call not placed: ${e.javaClass.simpleName}")
        false
    }

    /** Dialer with the number filled in; the user taps call. Used for emergency numbers. */
    fun dialIntent(number: String): Intent = Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null))

    sealed class SmsResult {
        data object Sent : SmsResult()
        data class Failed(val code: Int) : SmsResult()
        /** No report from the radio in time: it may still go out. */
        data object Unknown : SmsResult()
    }

    /** Sends [text] (split into parts if long) and waits for every part's SENT report. */
    suspend fun sendSms(number: String, text: String): SmsResult = withContext(Dispatchers.Main) {
        val sms = context.getSystemService(SmsManager::class.java)
            .createForSubscriptionId(SubscriptionManager.getDefaultSmsSubscriptionId())
        val parts = sms.divideMessage(text)
        val action = "${context.packageName}.SMS_SENT.${System.nanoTime()}"
        val remaining = AtomicInteger(parts.size)
        val done = CompletableDeferred<SmsResult>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                if (resultCode != Activity.RESULT_OK) done.complete(SmsResult.Failed(resultCode))
                else if (remaining.decrementAndGet() == 0) done.complete(SmsResult.Sent)
            }
        }
        context.registerReceiver(receiver, IntentFilter(action), Context.RECEIVER_NOT_EXPORTED)
        try {
            val sent = ArrayList(parts.map {
                PendingIntent.getBroadcast(
                    context,
                    requestCodes.incrementAndGet(),
                    Intent(action).setPackage(context.packageName),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT,
                )
            })
            sms.sendMultipartTextMessage(number, null, parts, sent, null)
            val result = withTimeoutOrNull(SMS_TIMEOUT_MS) { done.await() } ?: SmsResult.Unknown
            log.add(NovaEvent.Info("SMS: ${parts.size} part(s), $result"))
            result
        } finally {
            context.unregisterReceiver(receiver)
        }
    }

    private fun granted(permission: String) =
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private companion object {
        const val SMS_TIMEOUT_MS = 30_000L
        /** In case TelephonyManager can't answer (no SIM): India's and the common international ones. */
        val FALLBACK_EMERGENCY = setOf("112", "100", "101", "102", "108", "1091", "911", "999")
    }
}
