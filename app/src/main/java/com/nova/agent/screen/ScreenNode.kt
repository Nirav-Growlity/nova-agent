package com.nova.agent.screen

/** Screen rectangle in pixels (same coordinates as AccessibilityNodeInfo.getBoundsInScreen). */
data class Bounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2
    val isEmpty: Boolean get() = width <= 0 || height <= 0
    val area: Long get() = if (isEmpty) 0 else width.toLong() * height

    fun contains(x: Int, y: Int): Boolean = x in left until right && y in top until bottom

    override fun toString(): String = "($left,$top,$right,$bottom)"
}

/**
 * A plain copy of one AccessibilityNodeInfo, so the flattening and policy mapping can be
 * unit-tested without Android. [handle] carries the live node (opaque to pure code) so the
 * service can act on the node it described.
 */
data class ScreenNode(
    val className: String? = null,
    val text: String? = null,
    val contentDesc: String? = null,
    val hint: String? = null,
    /** Full resource id, e.g. "com.whatsapp:id/send". */
    val viewId: String? = null,
    val packageName: String? = null,
    val clickable: Boolean = false,
    val longClickable: Boolean = false,
    val editable: Boolean = false,
    val scrollable: Boolean = false,
    val checkable: Boolean = false,
    val checked: Boolean = false,
    val password: Boolean = false,
    val enabled: Boolean = true,
    val selected: Boolean = false,
    val visible: Boolean = true,
    val bounds: Bounds = Bounds(0, 0, 0, 0),
    /** Text of the label view that describes this one (AccessibilityNodeInfo.getLabeledBy). */
    val labeledBy: String? = null,
    val children: List<ScreenNode> = emptyList(),
    val handle: Any? = null,
) {
    val actionable: Boolean get() = clickable || longClickable || editable || scrollable || checkable

    /** "com.whatsapp:id/entry" -> "entry". */
    val shortViewId: String? get() = viewId?.substringAfter(":id/")?.takeIf { it.isNotBlank() }

    /** The node's own words: text, else content description. */
    val ownLabel: String? get() = text?.takeIf { it.isNotBlank() } ?: contentDesc?.takeIf { it.isNotBlank() }

    override fun toString(): String = "ScreenNode(${className?.substringAfterLast('.')}, \"${ownLabel.orEmpty()}\", $bounds)"
}
