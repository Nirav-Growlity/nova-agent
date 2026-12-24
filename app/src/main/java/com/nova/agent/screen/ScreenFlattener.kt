package com.nova.agent.screen

import kotlin.math.roundToInt

/**
 * One line of what Claude sees, with a stable [ref] for the tools to point at.
 *
 * @param label the node's own words, plus (for a clickable container) the words of the plain
 *   text views inside it, as a screen reader would read the row.
 * @param clickTarget what a tap on this ref really clicks: the node itself when clickable,
 *   else its nearest clickable ancestor, else null (the service then taps the centre).
 * @param neighbours words around the node that describe it: plain-text siblings and the
 *   parent's description. They go to ActionPolicy with the node's own words, so a "Proceed"
 *   button next to a "Pay ₹499" label is still treated as a payment step.
 * @param texts the pieces [label] was made of, uncut: "Place order" at the end of a long bar must
 *   reach ActionPolicy even when the label Claude sees is clipped before it.
 * @param inside the ref of the row or card this control is part of ("Add" in a product card).
 */
data class FlatNode(
    val ref: Int,
    val node: ScreenNode,
    val role: String,
    val label: String,
    val clickTarget: ScreenNode?,
    val neighbours: List<String>,
    val texts: List<String> = emptyList(),
    val inside: Int? = null,
)

/** How screen pixels map to the picture Claude gets: every position it sees or names is in the picture's pixels. */
data class Frame(val left: Int = 0, val top: Int = 0, val scale: Float = 1f) {
    fun x(screenX: Int): Int = ((screenX - left) * scale).roundToInt()
    fun y(screenY: Int): Int = ((screenY - top) * scale).roundToInt()
    fun toScreen(x: Int, y: Int): Pair<Int, Int> = (left + x / scale).roundToInt() to (top + y / scale).roundToInt()
}

/** What the reading of the tree couldn't get: [missing] elements Android didn't hand over, or [cut] at Nova's own limits. */
data class ReadGaps(val missing: Int = 0, val cut: Boolean = false) {
    val any: Boolean get() = missing > 0 || cut
}

data class ScreenSnapshot(
    val packageName: String?,
    val appLabel: String?,
    val nodes: List<FlatNode>,
    /** Compact text for Claude. */
    val rendered: String,
    /** Non-null when the tree can't describe the screen (Flutter, games, canvases): use a screenshot. */
    val unhelpfulReason: String?,
    val screenWidth: Int,
    val screenHeight: Int,
    val frame: Frame = Frame(),
    val gaps: ReadGaps = ReadGaps(),
    /** The accessibility window this was read from; -1 when unknown. */
    val windowId: Int = -1,
    /** The windows that lay over it, and where: anything else there later has just come up. */
    val above: Map<Int, Bounds> = emptyMap(),
) {
    /** A password box is showing: no picture of this screen is taken. */
    val hasPassword: Boolean get() = nodes.any { it.node.password }

    fun byRef(ref: Int): FlatNode? = nodes.firstOrNull { it.ref == ref }
}

/**
 * Turns a node tree into a short, numbered list Claude can act on: drops invisible and empty
 * layout nodes, folds a clickable row's text into one line, and caps the size so a long feed
 * can't blow the token budget. What is left out comes from the middle: the bottom bar (tabs, the
 * cart) is at the end of the tree and matters most.
 *
 * Each node is judged on its own: apps draw visible things (a header, a search box) inside
 * containers that Android reports as empty or hidden.
 */
object ScreenFlattener {
    const val MAX_NODES = 300
    const val MAX_CHARS = 7_000
    /** Kept for the end of the list: tab bars and "View cart" bars come last in the tree. */
    private const val TAIL_CHARS = 1_500
    const val MAX_LABEL = 80
    private const val MAX_NEIGHBOURS = 4

    private val canvasClasses = listOf(
        "SurfaceView", "TextureView", "GLSurfaceView", "FlutterView", "FlutterSurfaceView",
        "FlutterTextureView", "UnityPlayer", "WebView",
    )

    fun flatten(
        root: ScreenNode?,
        packageName: String? = root?.packageName,
        appLabel: String? = null,
        screenWidth: Int = root?.bounds?.width ?: 0,
        screenHeight: Int = root?.bounds?.height ?: 0,
        frame: Frame = Frame(),
        gaps: ReadGaps = ReadGaps(),
        windowId: Int = -1,
    ): ScreenSnapshot {
        val out = mutableListOf<FlatNode>()
        var truncated = false
        if (root != null) {
            val drawn = buildList { shownTexts(root, this) }
            truncated = !Walk(out, drawn, Bounds(0, 0, screenWidth, screenHeight)).walk(root, emptyList(), parent = null, inside = null)
        }
        val unhelpful = unhelpfulReason(root, out, screenWidth, screenHeight)
        val rendered = render(packageName, appLabel, out, truncated, unhelpful, frame, gaps)
        return ScreenSnapshot(
            packageName, appLabel, out, rendered, unhelpful, screenWidth, screenHeight,
            frame, gaps.copy(cut = gaps.cut || truncated), windowId,
        )
    }

    private val ScreenNode.shown: Boolean get() = visible && !bounds.isEmpty

    private fun shownTexts(node: ScreenNode, out: MutableList<ScreenNode>) {
        if (node.shown && !node.editable && node.ownLabel != null) out += node
        node.children.forEach { shownTexts(it, out) }
    }

    private class Walk(private val out: MutableList<FlatNode>, private val drawn: List<ScreenNode>, private val screen: Bounds) {
        /**
         * A text box the app hides while it draws the text itself (a search box after a search). It
         * still takes text, so it is listed, as long as something is drawn where it is.
         */
        private fun coveredBox(node: ScreenNode): Boolean = !node.visible && node.editable && !node.bounds.isEmpty &&
            screen.contains(node.bounds.centerX, node.bounds.centerY) &&
            drawn.any { node.bounds.contains(it.bounds.centerX, it.bounds.centerY) }

        /** Returns false once [MAX_NODES] is reached. */
        fun walk(node: ScreenNode, ancestors: List<ScreenNode>, parent: ScreenNode?, inside: Int?): Boolean {
            if (!node.shown && !coveredBox(node)) {
                // Not a click target either: a tap on what is inside goes to the spot itself.
                for (child in node.children) if (!walk(child, ancestors, node, inside)) return false
                return true
            }
            if (out.size >= MAX_NODES) return false
            val clickableAncestor = ancestors.lastOrNull { it.clickable }

            when {
                node.clickable || node.longClickable || node.checkable || node.editable -> {
                    // A row/button: read its plain-text children as part of it.
                    val merged = (listOfNotNull(node.ownLabel) + descendantTexts(node)).distinct()
                    out += FlatNode(
                        ref = out.size + 1,
                        node = node,
                        role = roleOf(node),
                        label = clip(merged.joinToString(" · ")),
                        clickTarget = if (node.clickable || node.checkable) node else clickableAncestor,
                        neighbours = neighboursOf(node, parent) + if (node.shown) emptyList() else textsOver(node),
                        texts = merged,
                        inside = inside,
                    )
                    // Actionable things nested inside (a delete icon in a row) still get their own ref.
                    val ref = out.size
                    for (child in node.children) if (!walkActionableOnly(child, ancestors + node, node, ref)) return false
                    return true
                }
                node.scrollable -> {
                    out += FlatNode(out.size + 1, node, "list", clip(node.ownLabel ?: node.shortViewId.orEmpty()), clickableAncestor, emptyList())
                }
                node.ownLabel != null -> {
                    out += FlatNode(out.size + 1, node, roleOf(node), clip(node.ownLabel!!), clickableAncestor, neighboursOf(node, parent), listOf(node.ownLabel!!))
                }
                node.className.isCanvas() -> {
                    out += FlatNode(out.size + 1, node, "canvas", node.shortViewId.orEmpty(), clickableAncestor, emptyList())
                }
            }
            for (child in node.children) if (!walk(child, ancestors + node, node, inside)) return false
            return true
        }

        private fun textsOver(node: ScreenNode): List<String> =
            drawn.filter { node.bounds.contains(it.bounds.centerX, it.bounds.centerY) }.mapNotNull { it.ownLabel }.distinct().take(MAX_NEIGHBOURS)

        /** Inside a clickable container plain text is already merged; only nested controls remain. */
        private fun walkActionableOnly(node: ScreenNode, ancestors: List<ScreenNode>, parent: ScreenNode, inside: Int): Boolean {
            if (node.actionable && (node.shown || coveredBox(node))) return walk(node, ancestors, parent, inside)
            val above = if (node.shown) ancestors + node else ancestors
            for (child in node.children) if (!walkActionableOnly(child, above, node, inside)) return false
            return true
        }
    }

    /** Text of the non-actionable views inside [node], stopping at nested controls. */
    private fun descendantTexts(node: ScreenNode): List<String> = buildList {
        fun collect(n: ScreenNode) {
            for (c in n.children) {
                if (c.shown && c.actionable) continue
                if (c.shown) c.ownLabel?.let { add(it) }
                collect(c)
            }
        }
        collect(node)
    }

    private fun neighboursOf(node: ScreenNode, parent: ScreenNode?): List<String> {
        if (parent == null) return emptyList()
        val words = mutableListOf<String>()
        parent.contentDesc?.takeIf { it.isNotBlank() }?.let { words += it }
        for (sibling in parent.children) {
            if (sibling === node || (sibling.shown && sibling.actionable)) continue
            if (sibling.shown) sibling.ownLabel?.let { words += it }
            words += descendantTexts(sibling)
            if (words.size >= MAX_NEIGHBOURS) break
        }
        return words.map(::clip).distinct().take(MAX_NEIGHBOURS)
    }

    private fun roleOf(node: ScreenNode): String {
        val cls = node.className?.substringAfterLast('.').orEmpty()
        return when {
            node.editable -> "field"
            cls.contains("Switch") -> "switch"
            cls.contains("CheckBox") -> "checkbox"
            cls.contains("RadioButton") -> "radio"
            node.checkable -> "toggle"
            cls.contains("ImageButton") || (cls.contains("Image") && node.clickable) -> "icon-button"
            cls.contains("Button") -> "button"
            cls.contains("Image") -> "image"
            node.clickable -> "item"
            else -> "text"
        }
    }

    private fun String?.isCanvas(): Boolean {
        val simple = this?.substringAfterLast('.') ?: return false
        return canvasClasses.any { simple.contains(it) } || this.startsWith("io.flutter")
    }

    /**
     * The tree is no use when there's hardly any text in it (games, Flutter without semantics),
     * or when a canvas or web view covers most of the screen with nothing readable in it.
     */
    fun unhelpfulReason(root: ScreenNode?, nodes: List<FlatNode>, screenWidth: Int, screenHeight: Int): String? {
        if (root == null) return "nothing can be read: the app is still starting, or Android is asking the user for a permission, which Nova can't see or answer. " +
            "Use wait_for once"
        val labelled = nodes.count { it.label.isNotBlank() && it.role != "canvas" }
        if (labelled < MIN_LABELLED) return "only $labelled readable element${if (labelled == 1) "" else "s"} on screen"
        val screenArea = screenWidth.toLong() * screenHeight
        if (screenArea > 0) {
            val canvas = nodes.firstOrNull { flat ->
                flat.role == "canvas" && flat.node.bounds.area * 100 / screenArea >= CANVAS_SHARE_PERCENT &&
                    nodes.none { other -> other !== flat && other.label.isNotBlank() && flat.node.bounds.containsCentre(other.node.bounds) }
            }
            if (canvas != null) {
                return "a ${canvas.node.className?.substringAfterLast('.')} covers most of the screen with no readable content"
            }
        }
        return null
    }

    private fun Bounds.containsCentre(other: Bounds) = contains(other.centerX, other.centerY)

    fun render(
        packageName: String?, appLabel: String?, nodes: List<FlatNode>, truncated: Boolean, unhelpful: String?,
        frame: Frame = Frame(), gaps: ReadGaps = ReadGaps(),
    ): String = buildString {
        append("app: ").append(appLabel ?: "?").append(" (").append(packageName ?: "?").appendLine(")")
        if (nodes.isEmpty()) appendLine("(no elements)")
        val lines = withoutRepeats(nodes).map { line(it, frame) }
        val room = MAX_CHARS - length
        if (lines.sumOf { it.length + 1 } <= room) {
            lines.forEach(::appendLine)
        } else {
            val head = fitting(lines, room - TAIL_CHARS)
            val tail = fitting(lines.drop(head).asReversed(), TAIL_CHARS)
            lines.take(head).forEach(::appendLine)
            appendLine("… (${lines.size - head - tail} more elements not shown here; scroll to see them)")
            lines.takeLast(tail).forEach(::appendLine)
        }
        if (truncated || gaps.any) appendLine("note: this list is incomplete; go by the picture for what is missing")
        unhelpful?.let { append("note: the element list is not useful here (").append(it).appendLine(")") }
    }.trimEnd()

    /**
     * Without the plain texts that only repeat a piece of the text around them ("Shop for", "₹149"
     * after "Shop for ₹149"). Only the list Claude reads: the policy still gets every one.
     */
    private fun withoutRepeats(nodes: List<FlatNode>): List<FlatNode> {
        val kept = mutableListOf<FlatNode>()
        for (n in nodes) {
            val repeats = n.role == "text" && !n.node.actionable && kept.takeLast(REPEAT_WINDOW).any { k ->
                k.label.contains(n.label) && k.clickTarget === n.clickTarget && k.node.bounds.let { b ->
                    b.contains(n.node.bounds.left, n.node.bounds.top) && n.node.bounds.right <= b.right && n.node.bounds.bottom <= b.bottom
                }
            }
            if (!repeats) kept += n
        }
        return kept
    }

    /** How many of [lines], from the start, fit in [room] characters. */
    private fun fitting(lines: List<String>, room: Int): Int {
        var used = 0
        return lines.takeWhile { used += it.length + 1; used <= room }.size
    }

    fun line(n: FlatNode, frame: Frame = Frame()): String = buildString {
        val node = n.node
        append('[').append(n.ref).append("] ").append(n.role)
        if (n.label.isNotBlank()) append(" \"").append(n.label).append('"')
        node.hint?.takeIf { it.isNotBlank() && it != n.label }?.let { append(" hint=\"").append(clip(it)).append('"') }
        node.shortViewId?.let(::shortId)?.takeIf { it != n.label }?.let { append(" id=").append(it) }
        val flags = buildList {
            if (node.clickable || n.clickTarget != null) add("tap")
            if (node.editable) add("edit")
            if (node.scrollable) add("scroll")
            if (node.checkable) add(if (node.checked) "on" else "off")
            if (node.password) add("password")
            if (node.selected) add("selected")
            if (!node.enabled) add("disabled")
        }
        if (flags.isNotEmpty()) append(" {").append(flags.joinToString(",")).append('}')
        n.inside?.let { append(" in [").append(it).append(']') }
        append(" @").append(frame.x(node.bounds.centerX)).append(',').append(frame.y(node.bounds.centerY))
    }

    /** "product-card-add-button4b0a3db9-bb0f-…" -> "product-card-add-button": the rest costs a lot of tokens and says nothing. */
    fun shortId(id: String): String? = id.replace('<', ' ').replace('>', ' ').replace(uuid, "").replace(longCode, "").trim('-', '_', ':', '.', ' ').take(MAX_ID).takeIf { it.isNotEmpty() }

    private val uuid = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
    private val longCode = Regex("[0-9a-fA-F]{12,}|\\d{5,}")

    /** On one line, short, and without the brackets that could close the block it stands in. */
    fun clip(text: String): String {
        val single = text.replace(Regex("\\s+"), " ").replace('<', '\u2039').replace('>', '\u203A').trim()
        return if (single.length <= MAX_LABEL) single else single.take(MAX_LABEL - 1) + "…"
    }

    private const val MAX_ID = 40
    private const val REPEAT_WINDOW = 8
    private const val MIN_LABELLED = 3
    private const val CANVAS_SHARE_PERCENT = 40
}
