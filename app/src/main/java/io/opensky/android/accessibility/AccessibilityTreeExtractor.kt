package io.opensky.android.accessibility

import android.graphics.Rect
import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import io.opensky.android.controls.ControlMap

/**
 * Traverses the active Android Accessibility window tree (capped at 512 nodes),
 * strips password fields and own-package views, and extracts a sanitized `ControlMap.RawSnapshot`.
 */
object AccessibilityTreeExtractor {
    const val MAX_TRAVERSE_NODES = 512

    data class ExtractionResult(
        val snapshot: ControlMap.RawSnapshot,
        val nodesById: Map<String, AccessibilityNodeInfo>
    )

    fun extract(
        root: AccessibilityNodeInfo?,
        ownPackageName: String,
        screenWidth: Int,
        screenHeight: Int
    ): ExtractionResult? {
        if (root == null) return null
        val pkg = root.packageName?.toString().orEmpty()
        if (pkg.isEmpty() || pkg == ownPackageName) return null
        if (screenWidth <= 0 || screenHeight <= 0) return null

        val controls = ArrayList<ControlMap.RawControl>(64)
        val nodeRefs = HashMap<String, AccessibilityNodeInfo>(64)
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        val rect = Rect()
        var visited = 0
        var truncated = false
        var seq = 0

        while (queue.isNotEmpty()) {
            if (visited >= MAX_TRAVERSE_NODES) {
                truncated = true
                break
            }
            val node = queue.removeFirst()
            visited++

            if (node.isVisibleToUser && !node.isPassword) {
                val interactive = node.isClickable || node.isEditable || node.isCheckable
                if (interactive) {
                    val label = extractLabel(node)
                    if (label.isNotEmpty()) {
                        node.getBoundsInScreen(rect)
                        if (rect.width() > 6 && rect.height() > 6 &&
                            rect.right > 0 && rect.left < screenWidth &&
                            rect.bottom > 0 && rect.top < screenHeight
                        ) {
                            val clampedLeft = rect.left.coerceIn(0, screenWidth - 1)
                            val clampedTop = rect.top.coerceIn(0, screenHeight - 1)
                            val clampedRight = rect.right.coerceIn(clampedLeft + 1, screenWidth)
                            val clampedBottom = rect.bottom.coerceIn(clampedTop + 1, screenHeight)
                            val nativeId = node.viewIdResourceName?.let { "$it#${seq++}" } ?: "node_${seq++}"
                            val state: Boolean? = when {
                                node.isCheckable -> node.isChecked
                                node.isSelected -> true
                                else -> null
                            }
                            nodeRefs[nativeId] = node
                            controls.add(
                                ControlMap.RawControl(
                                    id = nativeId,
                                    role = classifyRole(node),
                                    name = label.take(96),
                                    x = clampedLeft,
                                    y = clampedTop,
                                    width = clampedRight - clampedLeft,
                                    height = clampedBottom - clampedTop,
                                    state = state,
                                    isPassword = node.isPassword,
                                    isEditable = node.isEditable,
                                    isClickable = node.isClickable
                                )
                            )
                        }
                    }
                }
            }

            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }

        val snap = ControlMap.RawSnapshot(
            window = "$pkg@${root.windowId}",
            packageName = pkg,
            controls = controls,
            truncated = truncated
        )
        return ExtractionResult(snapshot = snap, nodesById = nodeRefs)
    }

    fun findScrollableNode(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>().apply { add(node) }
        var visited = 0
        while (queue.isNotEmpty() && visited < MAX_TRAVERSE_NODES) {
            val current = queue.removeFirst()
            visited++
            if (current.isScrollable && current.isVisibleToUser) return current
            for (i in 0 until current.childCount) current.getChild(i)?.let { queue.add(it) }
        }
        return null
    }

    fun findEditableNode(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>().apply { add(node) }
        var visited = 0
        while (queue.isNotEmpty() && visited < MAX_TRAVERSE_NODES) {
            val current = queue.removeFirst()
            visited++
            if (current.isEditable && current.isVisibleToUser && !current.isPassword) return current
            for (i in 0 until current.childCount) current.getChild(i)?.let { queue.add(it) }
        }
        return null
    }

    private fun extractLabel(node: AccessibilityNodeInfo): String {
        if (node.isPassword) return ""
        val text = if (!node.isEditable) node.text?.toString()?.replace('\n', ' ')?.trim().orEmpty() else ""
        val desc = node.contentDescription?.toString()?.replace('\n', ' ')?.trim().orEmpty()
        val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            node.hintText?.toString()?.replace('\n', ' ')?.trim().orEmpty()
        } else ""
        if (text.isNotEmpty()) return text
        if (desc.isNotEmpty()) return desc
        if (hint.isNotEmpty()) return hint
        if (node.isClickable && node.childCount in 1..6) {
            val parts = mutableListOf<String>()
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                if (child.isPassword) continue
                val picked = child.text?.toString()?.replace('\n', ' ')?.trim().orEmpty()
                    .ifEmpty { child.contentDescription?.toString()?.replace('\n', ' ')?.trim().orEmpty() }
                if (picked.isNotEmpty()) {
                    parts.add(picked)
                    if (parts.size >= 2) break
                }
            }
            if (parts.isNotEmpty()) return parts.joinToString(" ")
        }
        return ""
    }

    private fun classifyRole(node: AccessibilityNodeInfo): String {
        val cls = node.className?.toString()?.lowercase().orEmpty()
        return when {
            node.isEditable || cls.contains("edittext") -> "input"
            cls.contains("switch") || cls.contains("toggle") -> "switch"
            cls.contains("checkbox") -> "checkbox"
            cls.contains("radiobutton") -> "radio"
            cls.contains("tab") -> "tab"
            cls.contains("menuitem") -> "menuitem"
            cls.contains("button") || node.isClickable -> "button"
            else -> "link"
        }
    }
}
