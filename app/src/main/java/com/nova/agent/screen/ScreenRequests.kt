package com.nova.agent.screen

import com.nova.agent.policy.ActionRequest
import com.nova.agent.policy.ActionTier
import com.nova.agent.policy.PaymentDenylist
import com.nova.agent.policy.SensitiveActions

/**
 * Turns a screen action into the ActionRequest that ActionPolicy judges. Everything the policy
 * sees comes from the screen itself (the node, its row, its neighbours, the words in a screenshot),
 * and so does the confirmation question ("Should I send "On my way" in WhatsApp?"). Claude's own
 * description of a spot can only make the policy stricter, never word an approval.
 *
 * Questions are about what happens ("send", "turn off"), never about tapping: finding the right
 * button is Nova's job.
 */
object ScreenRequests {

    /**
     * Every word the policy matches for a tap: the node, all pieces of the row it sits in, its
     * labels. When the control says what it is ("Steel bottle, 1 litre"), the offers printed on and
     * around it ("5% back with Amazon Pay") are left out; "Continue" beside the same words is not
     * given that benefit, nor is a button or a choice (a payment method) for its own words.
     */
    fun tapTexts(target: FlatNode): List<String> {
        val own = clean(ownWords(target) + target.texts + target.texts.joinToString(" "))
        val clear = !sayings(target).all(SensitiveActions::saysNothing)
        val content = clear && !isButton(target) && !target.node.checkable && !SensitiveActions.isShort(own.maxByOrNull { it.length }.orEmpty())
        return clean(
            (if (content) own.map(PaymentDenylist::withoutOffersIfPaying) else own) + ids(target) +
                if (clear) target.neighbours.map(PaymentDenylist::withoutOffersIfPaying) else target.neighbours
        )
    }

    /** What the control itself says: its text and description, its merged row, the row it really clicks. */
    private fun ownWords(target: FlatNode): List<String> {
        val row = target.clickTarget?.takeIf { it !== target.node }
        return clean(listOf(target.node.text, target.node.contentDesc, target.label, row?.text, row?.contentDesc))
    }

    private fun ids(target: FlatNode): List<String> =
        clean(listOf(target.node.shortViewId, target.clickTarget?.takeIf { it !== target.node }?.shortViewId))

    /**
     * What the control says it does. The view id speaks for it only when Nova can't read its words
     * (an icon, a label in another script): a "Continue" with the id "send" goes to [around].
     */
    private fun sayings(target: FlatNode): List<String> {
        val own = ownWords(target)
        return if (own.any(::hasLatin)) own else own + ids(target)
    }

    /**
     * What is written near a control that doesn't say what it does. In a dialog the question sits in
     * another part of the window than its buttons, so there everything readable counts. On a full
     * page a dialog may be drawn over the rest: a button like "OK" then answers whatever question is there.
     */
    private fun around(target: FlatNode, window: List<FlatNode>): List<String> {
        val texts = window.filter { !it.node.actionable && it.clickTarget == null && it.label.isNotBlank() }.map { it.label }
        val hasWords = ownWords(target).any(::hasLatin)
        return clean(target.neighbours + ids(target) + texts.filter { texts.size <= DIALOG_TEXTS || (hasWords && isQuestion(it)) })
    }

    /**
     * [own], without the long texts that merely mention paying ("5% back with Amazon Pay" on a
     * product). Those still get the tap refused, as words next to the control.
     */
    private fun payingWords(own: List<String>, button: Boolean): List<String> = own.filter {
        !PaymentDenylist.isPaymentUiText(it) || SensitiveActions.readsAsCommand(it, button, PaymentDenylist::firstPaymentWord) ||
            (PaymentDenylist.isHindiPaymentText(it) && SensitiveActions.isShort(it))
    }

    /**
     * A row with a price that starts with a command or ends in its own button, which the app doesn't
     * list as one: "Auto · 3 min away · ₹120 · Book Auto". Not in shops, where a price stands beside
     * every product name.
     */
    private fun booksSomething(target: FlatNode, pkg: String?): Boolean =
        pkg !in SensitiveActions.goodsPackages && target.texts.any(price::containsMatchIn) &&
            listOf(target.texts.first(), target.texts.last()).any { SensitiveActions.needsYes(listOf(it), button = true, around = emptyList(), packageName = pkg) }

    /** A card with a price in a shop: "Classmate Long Book · ₹60" is something to buy, not a command. */
    private fun isProduct(target: FlatNode, pkg: String?): Boolean =
        pkg in SensitiveActions.goodsPackages && !isButton(target) && price.containsMatchIn(target.label)

    private fun withoutProductNouns(text: String) = text.replace(productNouns, " ")

    private val productNouns = Regex("""\b(?:book|post|call|share|follow)\b""", RegexOption.IGNORE_CASE)
    private val price = Regex("""[₹$€£]\s*\d|\b(?:rs|inr)\b\.?\s*\d""", RegexOption.IGNORE_CASE)

    /**
     * A message is written and this control has no words at all: most likely the app's send arrow.
     * Not in shops, where the text box is the search and the bare icons are plus and minus.
     */
    private fun mayBeSend(pkg: String?, window: List<FlatNode>): Boolean = pkg !in SensitiveActions.shopPackages && draft(window) != null

    /**
     * The list doesn't tell what is written on this control (no words, or parts of the page are
     * missing and it only says "Continue"), so the picture has to.
     */
    fun needsReading(target: FlatNode, gaps: Boolean): Boolean {
        val own = ownWords(target)
        return !target.node.editable && own.all(SensitiveActions::saysNothing) && (gaps || own.none(::hasLatin))
    }

    /** What the picture says there that the element doesn't. */
    private fun drawnOnly(target: FlatNode, seen: PointWords?): List<String> {
        val listed = letters((ownWords(target) + target.texts).joinToString(" "))
        return clean(seen?.at.orEmpty()).filterNot { line -> letters(line).let { it.isNotEmpty() && it in listed } }
    }

    /** Drawn lines without the offers among them, when the element or another line says what the control is. */
    private fun offersAside(lines: List<String>, named: Boolean): List<String> {
        val plain = lines.map(PaymentDenylist::withoutOffersIfPaying)
        val telling = lines.filter { it in plain && !SensitiveActions.saysNothing(it) }
        return if (named || (telling.isNotEmpty() && lines.none(PaymentDenylist::isOrderBar))) plain else lines
    }

    /** "Order now" opens a menu in most apps; on a page with a total or a way to pay it places the order. */
    private fun placesOrder(sayings: List<String>, window: List<FlatNode>, drawn: List<String> = emptyList()): List<String> {
        val orders = sayings.any { orderNow.matches(PaymentDenylist.normalise(it)) }
        return if (orders && (window.map { it.label } + drawn).any { orderPage.containsMatchIn(PaymentDenylist.normalise(it)) }) listOf("Place order") else emptyList()
    }

    private val orderNow = Regex("""order(?: now)?|(?:order|buy) (?:with|by|via) (?:cod|cash on delivery)""")
    private val orderPage = Regex("""\b(?:grand total|order total|total amount|cash on delivery|cod|payment method|bill details|to pay)\b|^total\b""")

    private fun letters(text: String) = PaymentDenylist.normalise(text).replace(" ", "")

    /**
     * @param seen what a picture says on the control, or where the tap lands when it is a touch on
     *   the screen: something else may be drawn over the element (a "Click to pay" bar).
     */
    fun tap(
        target: FlatNode, packageName: String?, appLabel: String?, window: List<FlatNode> = emptyList(), seen: PointWords? = null,
    ): ActionRequest {
        val pkg = target.node.packageName ?: packageName
        val listed = sayings(target)
        val named = !listed.all(SensitiveActions::saysNothing)
        val extra = drawnOnly(target, seen)
        // The element's own words can be read on that spot, so nothing covers it: what stands
        // around it (a chat's "call me when free") is only checked for paying.
        val drawn = if (named && extra.size < clean(seen?.at.orEmpty()).size) emptyList() else extra
        val sayings = listed + drawn
        val unclear = sayings.all(SensitiveActions::saysNothing)
        val around = if (unclear) around(target, window) else emptyList()
        val product = isProduct(target, pkg) || (pkg in SensitiveActions.goodsPackages && drawn.any(price::containsMatchIn))
        fun commands(words: List<String>) = if (product) words.map(::withoutProductNouns) else words
        val changesSettings = !looksAround(target)
        val posts = !target.node.editable && SensitiveActions.postsDraft(sayings) && draft(window) != null
        val wordless = unclear && !target.node.editable && !target.node.checkable && sayings.none(::hasLatin) && mayBeSend(pkg, window)
        return ActionRequest(
            toolName = "tap",
            declaredTier = ActionTier.SAFE,
            summary = "tap \"${describe(target)}\"${inApp(appLabel)}",
            targetPackage = pkg,
            targetAppLabel = appLabel,
            uiTexts = clean(
                tapTexts(target) + around + offersAside(extra, named) + placesOrder(sayings, window) +
                    seen?.row.orEmpty().map { if (unclear) it else PaymentDenylist.withoutOffersIfPaying(it) }
            ),
            // Drawn over an element that says something else, they aren't the element's own.
            ownTexts = payingWords(clean(ownWords(target) + ids(target)), isButton(target)) +
                if (named) emptyList() else payingWords(offersAside(extra, named = false), button = true),
            irreversible = SensitiveActions.needsYes(commands(listed), isButton(target), around, pkg) ||
                SensitiveActions.needsYes(commands(drawn), button = true, around = emptyList(), packageName = pkg) ||
                booksSomething(target, pkg) || wordless || posts,
            changesSettings = changesSettings,
            question = switchQuestion(target, appLabel).takeIf { PaymentDenylist.isSystemSettingsPackage(pkg) }
                ?: mayBeSendQuestion(window, appLabel).takeIf { wordless }
                ?: postQuestion(window, appLabel).takeIf { posts }
                ?: tapQuestion(name(target, listed, drawn), sayings, around - ids(target).toSet(), window, appLabel),
            drivesScreen = true,
        )
    }

    /**
     * A tap at a point the element list doesn't describe (vision fallback). [seen] is what a fresh
     * screenshot says around that point; null when it couldn't be read, and then, with no readable
     * element there either, only the user can tell what it is. [claudeLabel] is matched too, but
     * never quoted in a question, and it never makes a spot count as clear.
     */
    fun tapPoint(
        claudeLabel: String,
        seen: PointWords?,
        covering: List<FlatNode>,
        packageName: String?,
        appLabel: String?,
        window: List<FlatNode> = emptyList(),
        screenArea: Long = 0,
    ): ActionRequest {
        val pkg = covering.firstNotNullOfOrNull { it.node.packageName } ?: packageName
        val named = covering.filter { describesPoint(it, screenArea) }
        val said = clean(named.flatMap(::sayings) + seen?.at.orEmpty())
        val clear = said.any { !SensitiveActions.saysNothing(it) }
        // As for a listed element: an offer beside a spot that says what it is doesn't count.
        val row = seen?.row.orEmpty().let { if (clear) it.map(PaymentDenylist::withoutOffersIfPaying) else it }
        // A drawn dialog: its question stands apart from its buttons, and the page behind it is read
        // too. Single words are other buttons.
        val rest = seen?.elsewhere.orEmpty().map(PaymentDenylist::withoutOffersIfPaying)
        val around = if (clear) emptyList()
        else row + rest.filter { if (rest.size <= DIALOG_TEXTS) isSentence(it) else said.isNotEmpty() && isQuestion(it) }
        // The text reader only knows Latin letters, so a label in another script can't be checked.
        val unread = said.isEmpty() && (seen == null || !hasLatin(claudeLabel))
        val wordless = said.isEmpty() && mayBeSend(pkg, window)
        val posts = SensitiveActions.postsDraft(said) && draft(window) != null
        // Nothing telling at the point, but a pay button somewhere on this screen: it could be that.
        // An offer printed on a product ("5% back with Amazon Pay") is no button.
        val elsewhere = if (clear) emptyList()
        else (rest + window.map { PaymentDenylist.withoutOffersIfPaying(it.label) }).filter(PaymentDenylist::isPaymentUiText)
        return ActionRequest(
            toolName = "tap_point",
            declaredTier = if (unread) ActionTier.SENSITIVE else ActionTier.SAFE,
            summary = "tap ${said.firstOrNull()?.let { "\"${ScreenFlattener.clip(it)}\"" } ?: "a spot with no readable words"}${inApp(appLabel)}",
            targetPackage = pkg,
            targetAppLabel = appLabel,
            uiTexts = clean(
                covering.flatMap(::tapTexts) + offersAside(said, named = false) + row + around + claudeLabel + elsewhere +
                    placesOrder(said, window, seen?.elsewhere.orEmpty() + seen?.row.orEmpty())
            ),
            ownTexts = payingWords(offersAside(said, named = false) + claudeLabel, button = true),
            irreversible = SensitiveActions.needsYes(said, button = true, around = around, packageName = pkg) ||
                SensitiveActions.needsYes(listOf(claudeLabel), button = !clear, around = emptyList(), packageName = pkg) || wordless || posts,
            question = when {
                posts -> postQuestion(window, appLabel)
                unread -> "There's a spot${inApp(appLabel)} I can't read. Should I tap it?"
                else -> said.firstOrNull { SensitiveActions.verbOf(it) != null }?.let { goAhead(it, appLabel) }
                    ?: said.firstOrNull()?.let { dialogQuestion(around, it, appLabel) }
                    ?: SensitiveActions.verbOf(claudeLabel)?.let { "Should I use what looks like a \"$it\" button${inApp(appLabel)}?" }
                    ?: mayBeSendQuestion(window, appLabel).takeIf { wordless }
                    ?: "Should I go ahead with this step${inApp(appLabel)}?"
            },
            drivesScreen = true,
        )
    }

    /** False for a canvas, a list or a page-sized layer: being inside one says nothing about the point. */
    private fun describesPoint(node: FlatNode, screenArea: Long): Boolean =
        node.label.isNotBlank() && node.role != "canvas" && !node.node.scrollable &&
            (screenArea <= 0 || node.node.bounds.area * 100 / screenArea < PAGE_SHARE_PERCENT)

    /** Hint text, id, description and labels of a field: what the policy checks for secrets. */
    fun fieldHints(field: FlatNode): List<String> = clean(
        listOf(field.node.hint, field.node.shortViewId, field.node.contentDesc, field.node.labeledBy) + field.neighbours
    )

    /** The box that has the cursor, for when the element list doesn't have it. */
    fun cursorField(box: CursorBox): FlatNode = FlatNode(
        ref = 0,
        node = ScreenNode(
            className = "android.widget.EditText", hint = box.hint, contentDesc = box.label,
            viewId = box.fieldName?.takeIf { it.isNotBlank() }?.let { "${box.packageName}:id/$it" },
            packageName = box.packageName, editable = true, password = box.password,
        ),
        role = "field", label = "", clickTarget = null, neighbours = emptyList(),
    )

    /**
     * A box that says nothing about itself, or that the app hides behind its own drawing (the usual
     * way to make one-time-code squares), is judged by what the page asks for.
     */
    private fun pageSecrets(field: FlatNode, window: List<FlatNode>): List<String> {
        // "000000" is no name.
        val named = listOf(field.node.hint, field.node.contentDesc, field.node.labeledBy).any { it.orEmpty().any(Char::isLetter) }
        if (named && field.node.visible) return emptyList()
        val page = window.filter { !it.node.editable }.map { it.label }.filter { it.isNotBlank() }
        val code = if (page.map(PaymentDenylist::normalise).any { sentCode.containsMatchIn(it) && !otherCode.containsMatchIn(it) }) listOf("OTP") else emptyList()
        // Words beside it ("Resend in 0:30") may name it, or belong to the code the page asks for.
        return if (field.neighbours.isNotEmpty() && field.node.visible) code else page.filter(PaymentDenylist::isSecretField) + code
    }

    /** A box for a code someone was sent, by its own words or the words beside it. A coupon or postal code isn't one. */
    private fun codeWanted(field: FlatNode): List<String> {
        val own = listOfNotNull(field.node.hint, field.node.contentDesc, field.node.labeledBy, field.node.shortViewId).map(PaymentDenylist::normalise)
        val beside = field.neighbours.map(PaymentDenylist::normalise)
        val wanted = own.any(asksForCode::containsMatchIn) || beside.any(sentCode::containsMatchIn)
        return if (wanted && (own + beside).none(otherCode::containsMatchIn)) listOf("OTP") else emptyList()
    }

    private val sentCode = Regex("""^code$|\b(enter|type|digits?|sent|texted|received|resend|verify)\b.*\bcode\b|\bcode\b.*\b(sent|received|sms|texted)\b""")
    private val otherCode = Regex("""\b(coupon|promo|voucher|gift|offer|referral|discount|invite|postal|zip|country|area|dial|dialling|source|product|item|qr|bar|pin code)\b""")

    private val asksForCode = Regex("""\bcode\b""")

    /** @param box what the keyboard knows about the box, when it has the cursor. */
    fun type(
        field: FlatNode, text: String, submit: Boolean, packageName: String?, appLabel: String?, window: List<FlatNode> = emptyList(),
        box: CursorBox? = null,
    ): ActionRequest {
        val lookup = isSearchField(field) || isRecipientField(field)
        // Enter does no harm in a box that goes on to the next one either, but the squares of a
        // one-time code and card forms do that too: what the box is for still has to be checked.
        val quietEnter = lookup || box?.enterSearches == true || box?.enterMovesOn == true
        val press = submit && (!quietEnter || box?.enterSends == true)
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
            uiTexts = clean(listOfNotNull(field.node.text, field.label) + field.neighbours + if (press) listOf("submit") else emptyList()),
            // Text in or next to a field is never a pay button: refused, but not the end of the task.
            ownTexts = emptyList(),
            // Pressing Enter outside a search box can send or submit: same rule as a "Send" button.
            irreversible = press,
            changesSettings = !quietEnter,
            question = if (press) "Should I send \"${ScreenFlattener.clip(text)}\"${recipient(window)}${inApp(appLabel)}?" else null,
            fieldHints = fieldHints(field) + (if (lookup) emptyList() else codeWanted(field)) +
                if (lookup || box?.enterSearches == true) emptyList() else pageSecrets(field, window),
            isPasswordField = field.node.password,
            drivesScreen = true,
        )
    }

    /**
     * Scrolling changes nothing, but stays out of payment apps like everything else. Back counts
     * as a screen action: on a permission or install dialog it answers it ("deny"), so those
     * screens refuse it. In Settings it only leaves the page.
     */
    fun navigate(what: String, packageName: String?, appLabel: String?, answersDialogs: Boolean = false): ActionRequest = ActionRequest(
        toolName = what.substringBefore(' '),
        declaredTier = ActionTier.SAFE,
        summary = "$what${inApp(appLabel)}",
        targetPackage = packageName,
        targetAppLabel = appLabel,
        drivesScreen = answersDialogs,
        changesSettings = false,
    )

    /** Reading a screen: payment apps and guarded system screens are never read or sent to Claude. */
    fun readRefusal(packageName: String?, appLabel: String?): String? = when {
        PaymentDenylist.isPaymentPackage(packageName) || PaymentDenylist.isPaymentAppLabel(appLabel) ->
            "a payment or banking app is on screen"
        PaymentDenylist.isGuardedSystemPackage(packageName) -> "a permission or system screen is showing"
        else -> null
    }

    /**
     * A box where Enter only looks something up. Judged by the field's hint, id and description, never
     * by what is typed in it: "find me at 6" in a message box doesn't make it a search box.
     */
    fun isSearchField(field: FlatNode): Boolean {
        val said = listOfNotNull(field.node.hint, field.node.contentDesc, field.node.labeledBy).joinToString(" ") { PaymentDenylist.normalise(it) }
        // "Type your query here" in a support chat: Enter sends it.
        if (writesToSomeone.containsMatchIn(said) && !startsSearching.containsMatchIn(said)) return false
        val ids = listOfNotNull(field.node.shortViewId, field.node.className).joinToString(" ") { PaymentDenylist.normalise(it) }
        return lookupField.containsMatchIn("$said $ids") || Regex("""\bquery\b|searchview|search src text""").containsMatchIn(ids) ||
            // Its hint is drawn over it: "Search for "milk"".
            (!field.node.visible && field.neighbours.any { drawnSearchHint.containsMatchIn(PaymentDenylist.normalise(it)) })
    }

    /** The "To" box of a message or mail: Enter there only takes over the name or number. */
    fun isRecipientField(field: FlatNode): Boolean =
        listOfNotNull(field.node.hint, field.node.contentDesc, field.node.labeledBy, field.node.shortViewId)
            .any { recipientField.containsMatchIn(PaymentDenylist.normalise(it)) }

    private val recipientField = Regex("""^(to|cc|bcc)$|\brecipients?\b""")
    private val writesToSomeone = Regex("""\b(message|reply|comment|chat|query)\b""")
    private val startsSearching = Regex("""\b(search|find)\b""")
    private val drawnSearchHint = Regex("""^search\b""")

    private val lookupField = Regex(
        """\b(search|find|url|address\s+bar|omnibox|location\s+bar|where\s+(to|from)|destination|(drop|pick\s?up)\s+location|""" +
            """looking\s+for|pin\s?code)"""
    )

    // ---------------------------------------------------------------- system Settings

    /**
     * A tap in Settings that only looks around: the search box, a row that opens a page, Back or
     * Cancel. Anything Nova can't place (switches, dialog buttons, icons) counts as a change.
     */
    private fun looksAround(target: FlatNode): Boolean {
        val clicked = target.clickTarget ?: return false
        if (switchIn(clicked) != null || switchIn(target.node) != null) return false
        val words = PaymentDenylist.normalise(target.label)
        if (settingsWayAround.matches(words) || isSearchField(target)) return true
        return !isButton(target) && !SensitiveActions.saysNothing(target.label) && !settingsChange.containsMatchIn(words)
    }

    private val settingsWayAround = Regex("""back|navigate up|close|cancel|more options|search( .*)?""")
    private val settingsChange = Regex(
        """\b(reset|erase|delete|clear|forget|uninstall|install|disable|enable|activate|deactivate|turn (on|off)|force stop|""" +
            """remove|sign out|log out|restart|reboot|power off|format|factory|pair|unpair|connect|disconnect)\b"""
    )

    private fun switchIn(node: ScreenNode): ScreenNode? =
        if (node.checkable) node else node.children.firstNotNullOfOrNull(::switchIn)

    private fun switchQuestion(target: FlatNode, appLabel: String?): String? {
        val switch = target.clickTarget?.let(::switchIn) ?: switchIn(target.node) ?: return null
        return "Should I turn ${if (switch.checked) "off" else "on"} \"${describe(target)}\"${inApp(appLabel)}?"
    }

    // ---------------------------------------------------------------- wording

    /** The control in a question: the words that make it worth asking, wherever they stand. */
    private fun name(target: FlatNode, listed: List<String>, drawn: List<String>): String {
        fun command(words: List<String>) = words.firstOrNull { SensitiveActions.needsYes(listOf(it), button = true, around = emptyList(), packageName = null) }
        return command(drawn)?.takeIf { command(listed) == null } ?: target.label.ifBlank { drawn.firstOrNull() ?: describe(target) }
    }

    private fun tapQuestion(name: String, sayings: List<String>, around: List<String>, window: List<FlatNode>, appLabel: String?): String {
        val verb = sayings.firstNotNullOfOrNull(SensitiveActions::verbOf)
        if (verb in setOf("send", "post", "publish", "share")) draft(window)?.let {
            return "Should I $verb \"$it\"${if (verb == "send") recipient(window) else ""}${inApp(appLabel)}?"
        }
        return dialogQuestion(around, name, appLabel) ?: goAhead(name, appLabel)
    }

    /** For a button that only means something with the words beside it: "WhatsApp says "Delete this chat?" …". */
    private fun dialogQuestion(around: List<String>, choice: String, appLabel: String?): String? =
        (around.firstOrNull(PaymentDenylist::isSensitiveUiText) ?: around.firstOrNull { it.endsWith("?") })
            ?.let { "${appLabel ?: "The app"} says \"${ScreenFlattener.clip(it)}\" Should I choose \"${ScreenFlattener.clip(choice)}\"?" }

    private fun mayBeSendQuestion(window: List<FlatNode>, appLabel: String?): String? =
        draft(window)?.let { "I think this sends \"$it\"${recipient(window)}${inApp(appLabel)}. Should I go ahead?" }

    private fun postQuestion(window: List<FlatNode>, appLabel: String?): String? =
        draft(window)?.let { "Should I post \"$it\"${inApp(appLabel)}?" }

    private fun goAhead(label: String, appLabel: String?) = "Should I go ahead with \"${ScreenFlattener.clip(label)}\"${inApp(appLabel)}?"

    /** The message waiting in the app's text box, so the question can say what would be sent. */
    private fun draft(window: List<FlatNode>): String? = window.firstOrNull { f ->
        f.node.editable && !f.node.password && !isSearchField(f) && !isRecipientField(f) && !f.node.text.isNullOrBlank() && f.node.text != f.node.hint
    }?.node?.text?.let(ScreenFlattener::clip)

    /** Who the open chat is with, from its title bar (" to Rahul"). */
    private fun recipient(window: List<FlatNode>): String = window.firstOrNull { n ->
        n.label.isNotBlank() && !n.node.editable && n.node.shortViewId?.let { chatTitleId.containsMatchIn(PaymentDenylist.normalise(it)) } == true
    }?.let { " to ${it.label}" }.orEmpty()

    private val chatTitleId = Regex("""\b(conversation|chat|contact|thread|recipient)\b.*\b(name|title)\b""")

    private fun fieldName(field: FlatNode): String =
        listOfNotNull(field.node.hint, field.node.labeledBy, field.node.contentDesc, field.neighbours.firstOrNull(), field.node.shortViewId)
            .firstOrNull { it.isNotBlank() }?.let { "the \"${ScreenFlattener.clip(it)}\" field" } ?: "the text field"

    private fun describe(target: FlatNode): String =
        target.label.ifBlank { target.node.shortViewId ?: target.role }

    private fun isButton(target: FlatNode) = target.role == "button" || target.role == "icon-button"

    private fun isQuestion(text: String) = text.trimEnd().endsWith("?")

    private fun isSentence(text: String) = isQuestion(text) || text.trim().split(Regex("\\s+")).size >= SENTENCE_WORDS

    fun hasLatin(text: String) = PaymentDenylist.normalise(text).any { it in 'a'..'z' }

    private fun inApp(appLabel: String?) = appLabel?.let { " in $it" }.orEmpty()

    private fun clean(words: List<String?>): List<String> =
        words.mapNotNull { it?.trim() }.filter { it.isNotEmpty() }.distinct()

    /** A window with at most this many plain texts is a dialog or a bottom sheet. */
    private const val DIALOG_TEXTS = 12
    private const val SENTENCE_WORDS = 3
    private const val PAGE_SHARE_PERCENT = 50
}
