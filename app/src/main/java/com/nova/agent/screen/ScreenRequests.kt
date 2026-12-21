package com.nova.agent.screen

import com.nova.agent.policy.ActionRequest
import com.nova.agent.policy.ActionTier
import com.nova.agent.policy.PaymentDenylist

/**
 * Turns a screen action into the ActionRequest that ActionPolicy judges. Everything the policy
 * sees comes from the screen itself (the node, its row, its neighbours), never from Claude's
 * description of it, and so does the confirmation question ("Should I tap "Send" in WhatsApp?").
 * Screen text can carry injected instructions; it must not be able to word its own approval.
 */
object ScreenRequests {

    /** Words the policy matches for a tap: the node, the row it sits in, its labels. */
    fun tapTexts(target: FlatNode): List<String> {
        val words = mutableListOf<String?>()
        words += target.node.text
        words += target.node.contentDesc
        words += target.node.shortViewId
        words += target.label
        target.clickTarget?.takeIf { it !== target.node }?.let { words += it.text; words += it.contentDesc; words += it.shortViewId }
        words += target.neighbours
        return clean(words)
    }

    fun tap(target: FlatNode, packageName: String?, appLabel: String?): ActionRequest = ActionRequest(
        toolName = "tap",
        declaredTier = ActionTier.SAFE,
        summary = "tap \"${describe(target)}\"${inApp(appLabel)}",
        targetPackage = target.node.packageName ?: packageName,
        targetAppLabel = appLabel,
        uiTexts = tapTexts(target),
        drivesScreen = true,
    )

    /**
     * A tap at a point with no readable element (vision fallback). The policy can't see what is
     * there, so it is always SENSITIVE: the user confirms every such tap. Words of any element
     * that does cover the point still go to the policy, and so does the label Claude gives it.
     */
    fun tapPoint(x: Int, y: Int, claudeLabel: String, covering: List<FlatNode>, packageName: String?, appLabel: String?): ActionRequest = ActionRequest(
        toolName = "tap_point",
        declaredTier = ActionTier.SENSITIVE,
        // The question names what the screen says is there, never Claude's description of it.
        summary = "tap the screen at ($x, $y)${inApp(appLabel)}" +
            (covering.lastOrNull { it.label.isNotBlank() }?.let { " on \"${it.label}\"" } ?: ", on a spot with no readable label"),
        targetPackage = covering.firstNotNullOfOrNull { it.node.packageName } ?: packageName,
        targetAppLabel = appLabel,
        uiTexts = clean(covering.flatMap(::tapTexts) + claudeLabel),
        drivesScreen = true,
    )

    /** Hint text, id, description and labels of a field: what the policy checks for secrets. */
    fun fieldHints(field: FlatNode): List<String> = clean(
        listOf(field.node.hint, field.node.shortViewId, field.node.contentDesc, field.node.labeledBy) + field.neighbours
    )

    fun type(field: FlatNode, text: String, submit: Boolean, packageName: String?, appLabel: String?): ActionRequest {
        val press = submit && !isSearchField(field)
        val name = fieldName(field)
        return ActionRequest(
            toolName = "type_text",
            declaredTier = ActionTier.SAFE,
            summary = buildString {
                append("type \"").append(ScreenFlattener.clip(text)).append("\" into ").append(name).append(inApp(appLabel))
                if (press) append(" and send it")
            },
            targetPackage = field.node.packageName ?: packageName,
            targetAppLabel = appLabel,
            // Pressing Enter outside a search box can send or submit: same rule as a "Send" button.
            uiTexts = clean(listOfNotNull(field.node.text, field.label) + field.neighbours + if (press) listOf("submit") else emptyList()),
            fieldHints = fieldHints(field),
            isPasswordField = field.node.password,
            drivesScreen = true,
        )
    }

    /**
     * Scrolling changes nothing, but stays out of payment apps like everything else. Back counts
     * as a screen action: on a permission or install dialog it answers it ("deny"), so those
     * screens refuse it, and in Settings it needs a yes like every other step there.
     */
    fun navigate(what: String, packageName: String?, appLabel: String?, answersDialogs: Boolean = false): ActionRequest = ActionRequest(
        toolName = what.substringBefore(' '),
        declaredTier = ActionTier.SAFE,
        summary = "$what${inApp(appLabel)}",
        targetPackage = packageName,
        targetAppLabel = appLabel,
        drivesScreen = answersDialogs,
    )

    /** Reading a screen: payment apps and guarded system screens are never read or sent to Claude. */
    fun readRefusal(packageName: String?, appLabel: String?): String? = when {
        PaymentDenylist.isPaymentPackage(packageName) || PaymentDenylist.isPaymentAppLabel(appLabel) ->
            "a payment or banking app is on screen"
        PaymentDenylist.isGuardedSystemPackage(packageName) -> "a permission or system screen is showing"
        else -> null
    }

    fun isSearchField(field: FlatNode): Boolean {
        val words = listOfNotNull(field.node.hint, field.node.shortViewId, field.node.contentDesc, field.label, field.node.className)
            .joinToString(" ") { PaymentDenylist.normalise(it) }
        return Regex("""\b(search|find|query|url|address\s+bar|omnibox|location\s+bar)""").containsMatchIn(words) ||
            words.contains("searchview") || words.contains("search src text")
    }

    private fun fieldName(field: FlatNode): String =
        listOfNotNull(field.node.hint, field.node.labeledBy, field.node.contentDesc, field.neighbours.firstOrNull(), field.node.shortViewId)
            .firstOrNull { it.isNotBlank() }?.let { "the \"${ScreenFlattener.clip(it)}\" field" } ?: "the text field"

    private fun describe(target: FlatNode): String =
        target.label.ifBlank { target.node.shortViewId ?: target.role }

    private fun inApp(appLabel: String?) = appLabel?.let { " in $it" }.orEmpty()

    private fun clean(words: List<String?>): List<String> =
        words.mapNotNull { it?.trim() }.filter { it.isNotEmpty() }.distinct()
}
