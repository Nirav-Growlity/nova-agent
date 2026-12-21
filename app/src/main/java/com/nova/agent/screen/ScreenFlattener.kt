package com.nova.agent.screen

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
 */
data class FlatNode(
    val ref: Int,
    val node: ScreenNode,
    val role: String,
    val label: String,
    val clickTarget: ScreenNode?,
    val neighbours: List<String>,
)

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
) {
    fun byRef(ref: Int): FlatNode? = nodes.firstOrNull { it.ref == ref }
}

/**
 * Turns a node tree into a short, numbered list Claude can act on: drops invisible and empty
 * layout nodes, folds a clickable row's text into one line, and caps the size so a long feed
 * can't blow the token budget.
 */
object ScreenFlattener {
    const val MAX_NODES = 120
    const val MAX_CHARS = 6_000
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
    ): ScreenSnapshot {
        val out = mutableListOf<FlatNode>()
        var truncated = false
        if (root != null) {
            truncated = !walk(root, ancestors = emptyList(), parent = null, out = out)
        }
        val unhelpful = unhelpfulReason(root, out, screenWidth, screenHeight)
        val rendered = render(packageName, appLabel, out, truncated, unhelpful)
        return ScreenSnapshot(packageName, appLabel, out, rendered, unhelpful, screenWidth, screenHeight)
    }

    /** Returns false once [MAX_NODES] is reached. */
    private fun walk(node: ScreenNode, ancestors: List<ScreenNode>, parent: ScreenNode?, out: MutableList<FlatNode>): Boolean {
        if (!node.visible || node.bounds.isEmpty) return true
        if (out.size >= MAX_NODES) return false
        val clickableAncestor = ancestors.lastOrNull { it.clickable }

        when {
            node.clickable || node.longClickable || node.checkable || node.editable -> {
                // A row/button: read its plain-text children as part of it.
                val merged = listOfNotNull(node.ownLabel) + descendantTexts(node)
                out += FlatNode(
                    ref = out.size + 1,
                    node = node,
                    role = roleOf(node),
                    label = clip(merged.distinct().joinToString(" · ")),
                    clickTarget = if (node.clickable || node.checkable) node else clickableAncestor,
                    neighbours = neighboursOf(node, parent),
                )
                // Actionable things nested inside (a delete icon in a row) still get their own ref.
                for (child in node.children) if (!walkActionableOnly(child, ancestors + node, node, out)) return false
                return true
            }
            node.scrollable -> {
                out += FlatNode(out.size + 1, node, "list", clip(node.ownLabel ?: node.shortViewId.orEmpty()), clickableAncestor, emptyList())
            }
            node.ownLabel != null -> {
                out += FlatNode(out.size + 1, node, roleOf(node), clip(node.ownLabel!!), clickableAncestor, neighboursOf(node, parent))
            }
            node.className.isCanvas() -> {
                out += FlatNode(out.size + 1, node, "canvas", node.shortViewId.orEmpty(), clickableAncestor, emptyList())
            }
        }
        for (child in node.children) if (!walk(child, ancestors + node, node, out)) return false
        return true
    }

    /** Inside a clickable container plain text is already merged; only nested controls remain. */
    private fun walkActionableOnly(node: ScreenNode, ancestors: List<ScreenNode>, parent: ScreenNode, out: MutableList<FlatNode>): Boolean {
        if (!node.visible || node.bounds.isEmpty) return true
        if (node.actionable) return walk(node, ancestors, parent, out)
        for (child in node.children) if (!walkActionableOnly(child, ancestors + node, node, out)) return false
        return true
    }

    /** Text of the non-actionable views inside [node], stopping at nested controls. */
    private fun descendantTexts(node: ScreenNode): List<String> = buildList {
        fun collect(n: ScreenNode) {
            for (c in n.children) {
                if (!c.visible || c.actionable) continue
                c.ownLabel?.let { add(it) }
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
            if (sibling === node || !sibling.visible || sibling.actionable) continue
            sibling.ownLabel?.let { words += it }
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
        if (root == null) return "no accessibility tree for this window"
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

    fun render(packageName: String?, appLabel: String?, nodes: List<FlatNode>, truncated: Boolean, unhelpful: String?): String = buildString {
        append("app: ").append(appLabel ?: "?").append(" (").append(packageName ?: "?").appendLine(")")
        if (nodes.isEmpty()) appendLine("(no elements)")
        for (n in nodes) {
            val line = line(n)
            if (length + line.length > MAX_CHARS) {
                appendLine("… (${nodes.size - n.ref + 1} more elements not shown; scroll or use wait_for)")
                break
            }
            appendLine(line)
        }
        if (truncated) appendLine("… (screen has more elements than shown)")
        unhelpful?.let { append("note: the element list is not useful here (").append(it).appendLine(")") }
    }.trimEnd()

    fun line(n: FlatNode): String = buildString {
        val node = n.node
        append('[').append(n.ref).append("] ").append(n.role)
        if (n.label.isNotBlank()) append(" \"").append(n.label).append('"')
        node.hint?.takeIf { it.isNotBlank() && it != n.label }?.let { append(" hint=\"").append(clip(it)).append('"') }
        node.shortViewId?.let { append(" id=").append(it) }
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
        append(' ').append(node.bounds)
    }

    fun clip(text: String): String {
        val single = text.replace(Regex("\\s+"), " ").trim()
        return if (single.length <= MAX_LABEL) single else single.take(MAX_LABEL - 1) + "…"
    }

    private const val MIN_LABELLED = 3
    private const val CANVAS_SHARE_PERCENT = 40
}
