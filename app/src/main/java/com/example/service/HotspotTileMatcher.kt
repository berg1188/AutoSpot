package com.example.service

import android.view.accessibility.AccessibilityNodeInfo

sealed interface ToggleResult {
    data class Toggled(val nowOn: Boolean) : ToggleResult
    data class AlreadyInDesiredState(val isOn: Boolean) : ToggleResult
    data class WaitingForUnlock(val reason: String) : ToggleResult
    data class FallbackRequired(val reason: String) : ToggleResult
}

data class MatchedTileInfo(
    val node: AccessibilityNodeInfo,
    val label: String,
    val debugStateSummary: String,
    val detectedOn: Boolean?,
    val isUnavailable: Boolean
)

/**
 * Pure node snapshot used for unit-testing Quick Settings tree matching,
 * container pruning, clickable-ancestor resolution, and exclusion filtering
 * with the exact same traversal logic used against AccessibilityNodeInfo.
 */
data class TileNodeSnapshot(
    val viewId: String? = null,
    val className: String? = null,
    val text: String? = null,
    val contentDescription: String? = null,
    val stateDescription: String? = null,
    val isClickable: Boolean = false,
    val isScrollable: Boolean = false,
    val isChecked: Boolean = false,
    val isSelected: Boolean = false,
    val isEnabled: Boolean = true,
    val children: List<TileNodeSnapshot> = emptyList()
)

data class SnapshotTileMatch(
    val clickableNode: TileNodeSnapshot,
    val label: String,
    val debugStateSummary: String,
    val detectedOn: Boolean?,
    val isUnavailable: Boolean,
    val inVerifiedQsContainer: Boolean
)

/**
 * Pure matching logic for AOSP / Pixel & OEM Quick Settings Hotspot tiles.
 * Kept isolated so unit tests can verify tile label, container context, and state parsing
 * across Android versions without requiring a live device.
 */
object HotspotTileMatcher {
    private val exactHotspotLabels = setOf(
        "hotspot",
        "wi-fi hotspot",
        "wifi hotspot",
        "mobile hotspot",
        "personal hotspot",
        "portable hotspot",
        "tethering",
        "wi-fi tethering",
        "wifi tethering"
    )

    // Intentionally does NOT exclude "hotspot on" so OEM/Android tiles labeled
    // "Hotspot on" or "Wi-Fi hotspot on" can still be matched and turned OFF.
    private val excludedKeywords = listOf(
        "autospot",
        "instant hotspot",
        "hotspot settings",
        "tether settings",
        "turning hotspot",
        "turn off",
        "paused",
        "enabling",
        "queued",
        "guardrail",
        "auto-off",
        "unlock your",
        "connected to"
    )

    // Strict notification row/list, media, footer, customizer & status bar IDs.
    // NOTE: Intentionally does NOT include notification_panel, notification_shade,
    // or notification_container_parent because those wrap BOTH Quick Settings and notifications.
    private val excludedContainerViewIds = listOf(
        "notification_stack",
        "expandable_notification",
        "notification_row",
        "notification_guts",
        "notification_snooze",
        "notification_shelf",
        "notification_header",
        "notification_main_column",
        "notification_content",
        "notification_template",
        "notification_list",
        "status_bar_latest_event",
        "actions_container",
        "notification_media",
        "qs_footer",
        "footer_actions",
        "settings_button_container",
        "edit_button",
        "pm_lite",
        "fgs_manager",
        "foreground_service",
        "qs_media",
        "media_carousel",
        "qs_customize",
        "qs_edit",
        "qs_brightness",
        "brightness_slider",
        "keyguard_bottom_area",
        "keyguard_indication",
        "status_bar_contents",
        "operator_name",
        "carrier_text"
    )

    private val excludedContainerClasses = listOf(
        "expandablenotificationrow",
        "notificationstackscrolllayout",
        "notificationshelf",
        "notificationheadertop"
    )

    private val panelBackdropViewIds = listOf(
        "notification_panel",
        "notification_shade",
        "notification_container_parent",
        "notifications_qs_container",
        "qs_frame",
        "qs_pager",
        "quick_settings_container",
        "quick_settings_panel",
        "qs_container",
        "scrim",
        "backdrop"
    )

    private val qsContainerViewIds = listOf(
        "qs_tile",
        "tile_label",
        "qs_pager",
        "quick_settings",
        "qs_panel",
        "qs_frame",
        "qs_grid",
        "qs_container",
        "tile_layout",
        "paged_tile"
    )

    private val qsContainerClasses = listOf(
        "qstile",
        "tilelayout",
        "pagedtilelayout",
        "qsscrollview"
    )

    private val invisibleFormattingRegex = Regex("[\u200B-\u200F\uFEFF\u00AD]")
    private val unicodeDashRegex = Regex("[\u2010-\u2014\u2212]")
    private val horizontalWhitespaceRegex = Regex("[ \\t\\x0B\\f]+")
    private val newlinePaddingRegex = Regex(" *\\n+ *")
    private val trailingPunctuationRegex = Regex("[.…!]+$")

    private val deviceCountRegex = Regex("""\b(\d+|no)\s+devices?\b""")
    private val connectedCountRegex = Regex("""\b\d+\s+(connected|users?|clients?)\b""")
    private val devicesLabelRegex = Regex("""\b(devices?\s+connected|connected\s+devices?)\b""")
    private val devicesColonRegex = Regex("""\bdevices?\s*:\s*(\d+|none|no)\b""")
    private val explicitOffWordRegex = Regex(
        """\b(off|disabled|inactive|not\s+active|not\s+enabled|not\s+connected|disconnected|turning\s+off|stopping)\b"""
    )
    private val explicitOnWordRegex = Regex(
        """(?<!turn\s)(?<!not\s)\b(on|active|enabled|turning\s+on|sharing|hotspot\s+active|tethering\s+active)\b"""
    )
    private val tapToTurnOnRegex = Regex("""\b(double[- ]tap|tap)\s+to\s+turn\s+on\b""")

    internal fun normalizeText(raw: CharSequence?): String {
        if (raw == null) return ""
        return raw.toString()
            .replace(invisibleFormattingRegex, "")
            .replace(unicodeDashRegex, "-")
            .replace('\u00A0', ' ')
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .replace(horizontalWhitespaceRegex, " ")
            .replace(newlinePaddingRegex, "\n")
            .trim()
            .lowercase()
    }

    internal fun containsExcludedKeyword(raw: CharSequence?): Boolean {
        val normalized = normalizeText(raw)
        if (normalized.isEmpty()) return false
        return excludedKeywords.any { normalized.contains(it) }
    }

    fun matchesHotspotLabel(text: CharSequence?, contentDescription: CharSequence?): Boolean {
        val rawInputs = listOfNotNull(
            normalizeText(text).takeIf { it.isNotEmpty() },
            normalizeText(contentDescription).takeIf { it.isNotEmpty() }
        )
        if (rawInputs.isEmpty()) return false

        val combined = rawInputs.joinToString("\n")
        if (excludedKeywords.any { combined.contains(it) }) return false

        val segments = rawInputs
            .flatMap { it.split(',', '\n', '•', '|', ';') }
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        return segments.any { it in exactHotspotLabels }
    }

    fun parseTileActiveState(
        isChecked: Boolean,
        isSelected: Boolean,
        stateDescription: CharSequence?,
        text: CharSequence?,
        contentDescription: CharSequence?,
        secondaryTexts: List<String> = emptyList()
    ): Pair<Boolean?, Boolean> {
        val rawSegments = buildList {
            normalizeText(stateDescription).takeIf { it.isNotEmpty() }?.let { add(it) }
            normalizeText(contentDescription).takeIf { it.isNotEmpty() }?.let { add(it) }
            normalizeText(text).takeIf { it.isNotEmpty() }?.let { add(it) }
            secondaryTexts.forEach { entry ->
                normalizeText(entry).takeIf { it.isNotEmpty() }?.let { add(it) }
            }
        }
        val splitTokens = rawSegments
            .flatMap { it.split(',', '\n', '•', '|', ';') }
            .map { it.trim().replace(trailingPunctuationRegex, "").trim() }
            .filter { it.isNotEmpty() }
        val allText = rawSegments.joinToString(" ")

        if (allText.contains("unavailable") ||
            allText.contains("disabled by") ||
            allText.contains("not available")
        ) {
            return null to true
        }

        val stateDesc = normalizeText(stateDescription)
            .replace(trailingPunctuationRegex, "")
            .trim()
        val stateDescHasOn = stateDesc.isNotEmpty() &&
            !explicitOffWordRegex.containsMatchIn(stateDesc) &&
            !tapToTurnOnRegex.containsMatchIn(stateDesc) &&
            (
                stateDesc == "on" ||
                    stateDesc.startsWith("on,") ||
                    stateDesc.startsWith("on ") ||
                    explicitOnWordRegex.containsMatchIn(stateDesc) ||
                    deviceCountRegex.containsMatchIn(stateDesc) ||
                    connectedCountRegex.containsMatchIn(stateDesc)
                )
        val stateDescHasOff = stateDesc.isNotEmpty() &&
            (
                stateDesc == "off" ||
                    stateDesc.startsWith("off,") ||
                    stateDesc.startsWith("off ") ||
                    explicitOffWordRegex.containsMatchIn(stateDesc) ||
                    tapToTurnOnRegex.containsMatchIn(stateDesc)
                )

        if (stateDescHasOn && !stateDescHasOff) return true to false
        if (stateDescHasOff && !stateDescHasOn) return false to false

        val hasDeviceCountSubtitle = deviceCountRegex.containsMatchIn(allText) ||
            connectedCountRegex.containsMatchIn(allText) ||
            devicesLabelRegex.containsMatchIn(allText) ||
            devicesColonRegex.containsMatchIn(allText)

        val explicitOff = stateDescHasOff ||
            splitTokens.any { token ->
                token == "off" || token == "disabled" || token == "not active" ||
                    token == "inactive" || token == "turning off" || token == "not connected" ||
                    token == "disconnected" || token == "not enabled"
            } ||
            explicitOffWordRegex.containsMatchIn(allText) ||
            tapToTurnOnRegex.containsMatchIn(allText)

        val explicitOn = stateDescHasOn ||
            hasDeviceCountSubtitle ||
            splitTokens.any { token ->
                token == "on" || token == "active" || token == "enabled" ||
                    token == "turning on" || token == "sharing"
            } ||
            explicitOnWordRegex.containsMatchIn(allText)

        val active: Boolean? = when {
            explicitOn && !explicitOff -> true
            explicitOff && !explicitOn -> false
            isChecked || isSelected -> true
            else -> null
        }
        return active to false
    }

    internal fun isExcludedContainer(viewId: String?, className: String?): Boolean {
        val normalizedId = viewId?.lowercase().orEmpty()
        if (normalizedId.isNotEmpty() && excludedContainerViewIds.any { normalizedId.contains(it) }) {
            return true
        }
        val normalizedClass = className?.lowercase().orEmpty()
        if (normalizedClass.isNotEmpty() && excludedContainerClasses.any { normalizedClass.contains(it) }) {
            return true
        }
        return false
    }

    internal fun isPanelOrBackdropView(viewId: String?): Boolean {
        val normalizedId = viewId?.lowercase().orEmpty()
        if (normalizedId.isEmpty()) return false
        return panelBackdropViewIds.any { normalizedId.contains(it) }
    }

    internal fun isQuickSettingsContainerNode(viewId: String?, className: String?): Boolean {
        if (isExcludedContainer(viewId, className)) return false
        val normalizedId = viewId?.lowercase().orEmpty()
        if (normalizedId.isNotEmpty() && qsContainerViewIds.any { normalizedId.contains(it) }) {
            return true
        }
        val normalizedClass = className?.lowercase().orEmpty()
        if (normalizedClass.isNotEmpty() && qsContainerClasses.any { normalizedClass.contains(it) }) {
            return true
        }
        return false
    }

    internal fun isScrollableQuickSettingsPager(viewId: String?, className: String?, isScrollable: Boolean): Boolean {
        if (!isScrollable) return false
        if (isExcludedContainer(viewId, className)) return false
        val normalizedId = viewId?.lowercase().orEmpty()
        val normalizedClass = className?.lowercase().orEmpty()
        return normalizedId.contains("qs_pager") ||
            normalizedId.contains("quick_settings") ||
            normalizedId.contains("qs_container") ||
            normalizedId.contains("qs_panel") ||
            normalizedId.contains("paged_tile") ||
            normalizedClass.contains("pagedtilelayout") ||
            (normalizedId.contains("pager") && !normalizedId.contains("media")) ||
            normalizedId.contains("qs")
    }

    internal interface NodeAdapter<N> {
        fun viewId(node: N): String?
        fun className(node: N): String?
        fun text(node: N): CharSequence?
        fun contentDescription(node: N): CharSequence?
        fun stateDescription(node: N): CharSequence?
        fun isClickable(node: N): Boolean
        fun isScrollable(node: N): Boolean
        fun isChecked(node: N): Boolean
        fun isSelected(node: N): Boolean
        fun childCount(node: N): Int
        fun getChild(node: N, index: Int): N?
    }

    internal class TreeVisit<N>(val node: N, val parent: TreeVisit<N>?)

    internal data class SubtreeSignals(
        val anyChecked: Boolean,
        val anySelected: Boolean,
        val allTexts: List<String>,
        val stateDescriptions: List<String>,
        val hasExcludedContent: Boolean,
        val hasExcludedDescendantContainer: Boolean,
        val visitedCount: Int
    )

    internal data class GenericTileMatch<N>(
        val clickableNode: N,
        val label: String,
        val debugStateSummary: String,
        val detectedOn: Boolean?,
        val isUnavailable: Boolean,
        val inVerifiedQsContainer: Boolean,
        val score: Int
    )

    internal fun <N> findBestTile(
        roots: List<N>,
        adapter: NodeAdapter<N>,
        maxNodesPerRoot: Int = 900
    ): GenericTileMatch<N>? {
        val candidates = mutableListOf<GenericTileMatch<N>>()
        for (root in roots) {
            val queue = ArrayDeque<TreeVisit<N>>()
            queue.add(TreeVisit(root, null))
            var visited = 0
            while (queue.isNotEmpty() && visited < maxNodesPerRoot) {
                val visit = queue.removeFirst()
                visited++
                val node = visit.node
                val viewId = adapter.viewId(node)
                val className = adapter.className(node)

                if (isExcludedContainer(viewId, className)) continue

                val nodeText = adapter.text(node)
                val nodeDesc = adapter.contentDescription(node)
                if (matchesHotspotLabel(nodeText, nodeDesc)) {
                    val clickableVisit = findTileClickableAncestor(visit, adapter)
                    if (clickableVisit != null && !hasExcludedAncestor(clickableVisit, adapter)) {
                        val clickable = clickableVisit.node
                        val signals = collectSubtreeSignals(clickable, adapter)
                        val clickableViewId = adapter.viewId(clickable)
                        val clickableClass = adapter.className(clickable)
                        val hasQsContext = hasQsAncestorOrSelf(clickableVisit, adapter)

                        val oversizedNonQsContainer = signals.visitedCount > 24 && !hasQsContext
                        val clickableLabelText = listOfNotNull(
                            adapter.text(clickable)?.toString(),
                            adapter.contentDescription(clickable)?.toString()
                        ).joinToString(" ")
                        val isSecondaryAction = normalizeText(clickableLabelText).let {
                            it.contains("settings") || it.contains("details") || it.contains("configure")
                        }

                        if (!signals.hasExcludedDescendantContainer &&
                            !signals.hasExcludedContent &&
                            !oversizedNonQsContainer &&
                            !isSecondaryAction
                        ) {
                            val primaryStateDesc = adapter.stateDescription(clickable)
                                ?: adapter.stateDescription(node)
                                ?: signals.stateDescriptions.firstOrNull()

                            val (detectedOn, unavailable) = parseTileActiveState(
                                isChecked = adapter.isChecked(clickable) || adapter.isChecked(node) || signals.anyChecked,
                                isSelected = adapter.isSelected(clickable) || adapter.isSelected(node) || signals.anySelected,
                                stateDescription = primaryStateDesc,
                                text = adapter.text(clickable) ?: nodeText,
                                contentDescription = adapter.contentDescription(clickable) ?: nodeDesc,
                                secondaryTexts = signals.allTexts + signals.stateDescriptions
                            )

                            val label = (nodeText ?: nodeDesc ?: "Hotspot").toString()
                            val debugSummary = buildList {
                                signals.allTexts.distinct().forEach { add(it) }
                                signals.stateDescriptions.distinct().forEach {
                                    if (!contains(it)) add("state=$it")
                                }
                                if (adapter.isChecked(clickable) || adapter.isChecked(node) || signals.anyChecked) {
                                    add("checked")
                                }
                                if (adapter.isSelected(clickable) || adapter.isSelected(node) || signals.anySelected) {
                                    add("selected")
                                }
                            }.joinToString(" | ").ifBlank { "no-subtext" }

                            var score = 0
                            if (hasQsContext) score += 100
                            if (clickableViewId?.lowercase()?.contains("tile") == true ||
                                clickableClass?.lowercase()?.contains("qstile") == true
                            ) {
                                score += 30
                            }
                            if (primaryStateDesc != null ||
                                adapter.isChecked(clickable) ||
                                adapter.isSelected(clickable) ||
                                signals.anyChecked ||
                                signals.anySelected
                            ) {
                                score += 20
                            }
                            val normalizedMatched = normalizeText(nodeText ?: nodeDesc)
                            if (normalizedMatched in exactHotspotLabels) score += 10
                            if (signals.visitedCount <= 12) score += 5

                            candidates.add(
                                GenericTileMatch(
                                    clickableNode = clickable,
                                    label = label,
                                    debugStateSummary = debugSummary,
                                    detectedOn = detectedOn,
                                    isUnavailable = unavailable,
                                    inVerifiedQsContainer = hasQsContext,
                                    score = score
                                )
                            )
                        }
                    }
                }

                val count = adapter.childCount(node).coerceAtLeast(0)
                for (i in 0 until count) {
                    adapter.getChild(node, i)?.let { child ->
                        queue.add(TreeVisit(child, visit))
                    }
                }
            }
        }
        return candidates.maxByOrNull { it.score }
    }

    internal fun <N> treeContainsQuickSettings(
        roots: List<N>,
        adapter: NodeAdapter<N>,
        maxNodesPerRoot: Int = 350
    ): Boolean {
        for (root in roots) {
            val queue = ArrayDeque<N>()
            queue.add(root)
            var visited = 0
            while (queue.isNotEmpty() && visited < maxNodesPerRoot) {
                val node = queue.removeFirst()
                visited++
                val viewId = adapter.viewId(node)
                val className = adapter.className(node)
                if (isExcludedContainer(viewId, className)) continue
                if (isQuickSettingsContainerNode(viewId, className)) return true
                val count = adapter.childCount(node).coerceAtLeast(0)
                for (i in 0 until count) {
                    adapter.getChild(node, i)?.let { queue.add(it) }
                }
            }
        }
        return false
    }

    private fun <N> findTileClickableAncestor(
        start: TreeVisit<N>,
        adapter: NodeAdapter<N>
    ): TreeVisit<N>? {
        var current: TreeVisit<N>? = start
        var depth = 0
        while (current != null && depth < 7) {
            val node = current.node
            val viewId = adapter.viewId(node)
            val className = adapter.className(node)
            if (current.parent == null ||
                adapter.isScrollable(node) ||
                isPanelOrBackdropView(viewId) ||
                isExcludedContainer(viewId, className)
            ) {
                return null
            }
            if (adapter.isClickable(node)) return current
            current = current.parent
            depth++
        }
        return null
    }

    private fun <N> hasExcludedAncestor(visit: TreeVisit<N>, adapter: NodeAdapter<N>): Boolean {
        var current: TreeVisit<N>? = visit
        var depth = 0
        while (current != null && depth < 20) {
            if (isExcludedContainer(adapter.viewId(current.node), adapter.className(current.node))) {
                return true
            }
            current = current.parent
            depth++
        }
        return false
    }

    private fun <N> hasQsAncestorOrSelf(visit: TreeVisit<N>, adapter: NodeAdapter<N>): Boolean {
        var current: TreeVisit<N>? = visit
        var depth = 0
        while (current != null && depth < 16) {
            if (isQuickSettingsContainerNode(adapter.viewId(current.node), adapter.className(current.node))) {
                return true
            }
            current = current.parent
            depth++
        }
        return false
    }

    private fun <N> collectSubtreeSignals(root: N, adapter: NodeAdapter<N>): SubtreeSignals {
        var anyChecked = false
        var anySelected = false
        var hasExcludedContent = false
        var hasExcludedDescendant = false
        val texts = mutableListOf<String>()
        val stateDescs = mutableListOf<String>()

        val queue = ArrayDeque<N>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < 32) {
            val current = queue.removeFirst()
            visited++
            if (isExcludedContainer(adapter.viewId(current), adapter.className(current))) {
                hasExcludedDescendant = true
            }
            if (adapter.isChecked(current)) anyChecked = true
            if (adapter.isSelected(current)) anySelected = true

            val t = adapter.text(current)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            if (t != null) {
                if (containsExcludedKeyword(t)) hasExcludedContent = true
                texts.add(t)
            }
            val cd = adapter.contentDescription(current)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            if (cd != null) {
                if (containsExcludedKeyword(cd)) hasExcludedContent = true
                texts.add(cd)
            }
            val sd = adapter.stateDescription(current)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            if (sd != null) {
                if (containsExcludedKeyword(sd)) hasExcludedContent = true
                stateDescs.add(sd)
            }

            val count = adapter.childCount(current).coerceAtLeast(0)
            for (i in 0 until count) {
                adapter.getChild(current, i)?.let { queue.add(it) }
            }
        }
        return SubtreeSignals(
            anyChecked = anyChecked,
            anySelected = anySelected,
            allTexts = texts,
            stateDescriptions = stateDescs,
            hasExcludedContent = hasExcludedContent,
            hasExcludedDescendantContainer = hasExcludedDescendant,
            visitedCount = visited
        )
    }

    fun findBestTileInSnapshot(root: TileNodeSnapshot): SnapshotTileMatch? {
        val match = findBestTile(listOf(root), SnapshotNodeAdapter) ?: return null
        return SnapshotTileMatch(
            clickableNode = match.clickableNode,
            label = match.label,
            debugStateSummary = match.debugStateSummary,
            detectedOn = match.detectedOn,
            isUnavailable = match.isUnavailable,
            inVerifiedQsContainer = match.inVerifiedQsContainer
        )
    }

    private object SnapshotNodeAdapter : NodeAdapter<TileNodeSnapshot> {
        override fun viewId(node: TileNodeSnapshot): String? = node.viewId
        override fun className(node: TileNodeSnapshot): String? = node.className
        override fun text(node: TileNodeSnapshot): CharSequence? = node.text
        override fun contentDescription(node: TileNodeSnapshot): CharSequence? = node.contentDescription
        override fun stateDescription(node: TileNodeSnapshot): CharSequence? = node.stateDescription
        override fun isClickable(node: TileNodeSnapshot): Boolean = node.isClickable
        override fun isScrollable(node: TileNodeSnapshot): Boolean = node.isScrollable
        override fun isChecked(node: TileNodeSnapshot): Boolean = node.isChecked
        override fun isSelected(node: TileNodeSnapshot): Boolean = node.isSelected
        override fun childCount(node: TileNodeSnapshot): Int = node.children.size
        override fun getChild(node: TileNodeSnapshot, index: Int): TileNodeSnapshot? =
            node.children.getOrNull(index)
    }
}
