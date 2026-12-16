package com.example.service

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.Build
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.example.system.PixelSystemProbes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.lang.ref.WeakReference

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
 * Pure matching logic for Pixel / AOSP & OEM Quick Settings Hotspot tiles.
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

    private val excludedKeywords = listOf(
        "hotspot on",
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

        // Match only exact Quick Settings tile titles or comma/newline/bullet/pipe/semicolon-delimited
        // tile descriptions (e.g. "Hotspot", "Hotspot, Off", "Wi-Fi hotspot, 0 devices").
        // Intentionally do NOT split on '.' so notification sentences never yield false matches.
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

                        // Guard against matching whole multi-tile containers or notifications lacking viewIds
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
            // Never climb into root window, scrollable containers, panel backdrops, or excluded trees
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

class HotspotAccessibilityService : AccessibilityService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val systemUiEventChannel = Channel<Unit>(Channel.CONFLATED)

    override fun onServiceConnected() {
        super.onServiceConnected()
        instanceRef = WeakReference(this)
        LiveAutomationBus.update { it.copy(isAccessibilityBound = true) }
        LiveAutomationBus.appendTrace("Hotspot Accessibility Engine connected (SystemUI scoped)")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Strictly SystemUI-scoped signal only — never captures or stores text from any screen.
        if (event?.packageName?.toString() == SYSTEM_UI_PACKAGE) {
            systemUiEventChannel.trySend(Unit)
        }
    }

    override fun onInterrupt() {
        LiveAutomationBus.appendTrace("Accessibility engine interrupted by system", isError = true)
    }

    override fun onUnbind(intent: Intent?): Boolean {
        instanceRef = WeakReference(null)
        LiveAutomationBus.update { it.copy(isAccessibilityBound = false) }
        LiveAutomationBus.appendTrace("Hotspot Accessibility Engine disconnected")
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instanceRef = WeakReference(null)
        LiveAutomationBus.update { it.copy(isAccessibilityBound = false) }
        systemUiEventChannel.close()
        serviceScope.cancel()
        super.onDestroy()
    }

    private suspend fun executeToggle(
        desiredOn: Boolean,
        reason: String,
        generation: Long
    ): ToggleResult {
        val actionWord = if (desiredOn) "ON" else "OFF"
        LiveAutomationBus.appendTrace("Toggle $actionWord requested ($reason)")

        // Fast-path idempotent check via active Pixel SoftAP network interface
        val ifaceActive = PixelSystemProbes.isHotspotInterfaceActive()
        if (desiredOn && ifaceActive) {
            LiveAutomationBus.update { it.copy(isHotspotActive = true) }
            LiveAutomationBus.appendTrace("Hotspot interface already active — skipping Quick Settings tap")
            return ToggleResult.AlreadyInDesiredState(isOn = true)
        }

        // Pixel protects the Hotspot Quick Settings tile when screen is asleep or securely locked
        if (!PixelSystemProbes.isScreenInteractive(this) || PixelSystemProbes.isDeviceSecurelyLocked(this)) {
            val msg = if (desiredOn) {
                "Pixel is locked — will start hotspot automatically when unlocked"
            } else {
                "Pixel is locked — will turn off hotspot automatically when unlocked"
            }
            LiveAutomationBus.appendTrace(msg)
            return ToggleResult.WaitingForUnlock(msg)
        }

        if (isSuperseded(generation)) {
            return ToggleResult.FallbackRequired("Superseded by newer hotspot toggle request")
        }

        // Drain stale SystemUI pulses before expanding Quick Settings
        while (systemUiEventChannel.tryReceive().isSuccess) {
            // drain
        }

        var shadeOpenedByUs = false
        var shadeDismissed = false
        try {
            // Expand Quick Settings directly using standard AOSP/Pixel global action
            val expanded = performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
            if (!expanded) {
                if (PixelSystemProbes.isDeviceLocked(this)) {
                    val msg = "Lock screen blocked Quick Settings — waiting for unlock"
                    LiveAutomationBus.appendTrace(msg)
                    return ToggleResult.WaitingForUnlock(msg)
                }
                LiveAutomationBus.appendTrace("Could not expand Quick Settings shade", isError = true)
                return ToggleResult.FallbackRequired("System blocked Quick Settings expansion")
            }
            shadeOpenedByUs = true
            LiveAutomationBus.appendTrace("Expanded Pixel Quick Settings shade")

            // Give SystemUI time to render Quick Settings tiles, then search node tree
            var matched = waitForHotspotTile(timeoutMs = PAGE_1_WAIT_TIMEOUT_MS, generation = generation)

            // If not on Page 1, try scrolling the Quick Settings pager up to MAX_QS_SCROLL_PAGES times
            if (matched == null && !isSuperseded(generation)) {
                for (page in 2..(1 + MAX_QS_SCROLL_PAGES)) {
                    if (isSuperseded(generation)) break
                    LiveAutomationBus.appendTrace("Tile not on Page ${page - 1} — checking Page $page")
                    val scrolled = tryScrollQuickSettingsForward()
                    if (!scrolled) break
                    delay(POST_SCROLL_SETTLE_MS)
                    matched = waitForHotspotTile(timeoutMs = PAGED_WAIT_TIMEOUT_MS, generation = generation)
                    if (matched != null) break
                }
            }

            if (isSuperseded(generation)) {
                return ToggleResult.FallbackRequired("Superseded by newer hotspot toggle request")
            }

            if (matched == null) {
                dismissQuickSettingsCleanly()
                shadeDismissed = true
                if (PixelSystemProbes.isDeviceLocked(this)) {
                    val msg = "Screen is locked — will toggle hotspot automatically once unlocked"
                    LiveAutomationBus.appendTrace(msg)
                    return ToggleResult.WaitingForUnlock(msg)
                }
                val hint = "Hotspot tile not found — place Pixel Hotspot tile on Page 1 of Quick Settings"
                LiveAutomationBus.appendTrace(hint, isError = true)
                return ToggleResult.FallbackRequired(hint)
            }

            if (matched.isUnavailable) {
                dismissQuickSettingsCleanly()
                shadeDismissed = true
                val msg = "Hotspot tile is currently unavailable (check Airplane Mode or Data Saver)"
                LiveAutomationBus.appendTrace(msg, isError = true)
                return ToggleResult.FallbackRequired(msg)
            }

            val currentTileOn: Boolean? = when {
                matched.detectedOn != null -> matched.detectedOn
                ifaceActive -> true
                else -> null
            }

            val stateLabel = when (currentTileOn) {
                true -> "ON"
                false -> "OFF"
                null -> "UNKNOWN"
            }
            LiveAutomationBus.appendTrace(
                "Found '${matched.label}' [${matched.debugStateSummary}] → $stateLabel"
            )

            val isAlreadyInDesiredState = when {
                desiredOn -> currentTileOn == true
                else -> currentTileOn == false && !ifaceActive
            }

            if (isAlreadyInDesiredState) {
                dismissQuickSettingsCleanly()
                shadeDismissed = true
                LiveAutomationBus.update {
                    it.copy(
                        isHotspotActive = desiredOn,
                        hotspotObservedByTile = desiredOn
                    )
                }
                LiveAutomationBus.appendTrace("Tile already $actionWord — dismissed shade cleanly")
                return ToggleResult.AlreadyInDesiredState(isOn = desiredOn)
            }

            // Guard against blindly toggling ON during an automatic disconnect if state was truly unknown
            // and we have no evidence the hotspot was active.
            val isManualTest = reason.contains("Manual", ignoreCase = true)
            if (!desiredOn &&
                currentTileOn == null &&
                !ifaceActive &&
                !LiveAutomationBus.state.value.isHotspotActive &&
                !isManualTest
            ) {
                dismissQuickSettingsCleanly()
                shadeDismissed = true
                LiveAutomationBus.appendTrace("Hotspot appears inactive — skipped OFF tap")
                return ToggleResult.AlreadyInDesiredState(isOn = false)
            }

            // Click target safely, retrying tile resolution once if SystemUI recycled the node mid-layout
            var clicked = safePerformClick(matched.node)
            if (!clicked) {
                delay(100L)
                if (!PixelSystemProbes.isDeviceLocked(this)) {
                    val refreshedMatch = findHotspotTileAcrossRoots()
                    if (refreshedMatch != null && !refreshedMatch.isUnavailable) {
                        clicked = safePerformClick(refreshedMatch.node)
                    }
                }
            }

            if (!clicked) {
                dismissQuickSettingsCleanly()
                shadeDismissed = true
                if (PixelSystemProbes.isDeviceLocked(this)) {
                    val msg = "Unlock required to toggle Hotspot — waiting for unlock"
                    LiveAutomationBus.appendTrace(msg)
                    return ToggleResult.WaitingForUnlock(msg)
                }
                val msg = "System rejected click on Hotspot tile"
                LiveAutomationBus.appendTrace(msg, isError = true)
                return ToggleResult.FallbackRequired(msg)
            }

            LiveAutomationBus.appendTrace("Tapped Hotspot tile → switching $actionWord")

            // Poll for post-tap verification so we confirm actual state transition instead of returning stale OFF/ON
            val verification = awaitPostTapVerification(desiredOn = desiredOn, generation = generation)

            if (PixelSystemProbes.isDeviceSecurelyLocked(this)) {
                val msg = "Pixel requested unlock for Hotspot — will retry automatically after unlock"
                LiveAutomationBus.appendTrace(msg)
                return ToggleResult.WaitingForUnlock(msg)
            }

            val postTile = verification.tile
            val verifiedInterface = verification.interfaceActive
            val tileState = postTile?.detectedOn

            // Detect explicit failure where tile remained stuck in opposite state (and interface agrees)
            if (desiredOn && tileState == false && !verifiedInterface) {
                dismissQuickSettingsCleanly()
                shadeDismissed = true
                if (PixelSystemProbes.isDeviceLocked(this)) {
                    val msg = "Unlock required to enable Hotspot — waiting for unlock"
                    LiveAutomationBus.appendTrace(msg)
                    return ToggleResult.WaitingForUnlock(msg)
                }
                val msg = "Hotspot tile remained OFF after tap — tap Settings to toggle manually"
                LiveAutomationBus.appendTrace(msg, isError = true)
                return ToggleResult.FallbackRequired(msg)
            }
            if (!desiredOn && tileState == true && verifiedInterface) {
                dismissQuickSettingsCleanly()
                shadeDismissed = true
                if (PixelSystemProbes.isDeviceLocked(this)) {
                    val msg = "Unlock required to disable Hotspot — waiting for unlock"
                    LiveAutomationBus.appendTrace(msg)
                    return ToggleResult.WaitingForUnlock(msg)
                }
                val msg = "Hotspot remained ON after tap — tap Settings to disable manually"
                LiveAutomationBus.appendTrace(msg, isError = true)
                return ToggleResult.FallbackRequired(msg)
            }

            val observedAfterTap = when {
                desiredOn -> tileState == true || verifiedInterface || tileState == null
                else -> tileState == true || verifiedInterface
            }

            LiveAutomationBus.appendTrace(
                "Post-tap check → ${if (observedAfterTap) "ON" else "OFF"}" +
                    (postTile?.let { " [${it.debugStateSummary}]" } ?: "")
            )

            LiveAutomationBus.update {
                it.copy(
                    isHotspotActive = observedAfterTap,
                    hotspotObservedByTile = tileState ?: observedAfterTap
                )
            }

            dismissQuickSettingsCleanly()
            shadeDismissed = true
            LiveAutomationBus.appendTrace("Dismissed Quick Settings shade cleanly")
            return ToggleResult.Toggled(nowOn = observedAfterTap)
        } finally {
            if (shadeOpenedByUs && !shadeDismissed && !hasPendingWaiter()) {
                withContext(NonCancellable) {
                    dismissQuickSettingsCleanly()
                }
            }
        }
    }

    private data class PostTapVerification(
        val tile: MatchedTileInfo?,
        val interfaceActive: Boolean
    )

    private suspend fun awaitPostTapVerification(
        desiredOn: Boolean,
        generation: Long
    ): PostTapVerification {
        delay(350L)
        val deadlineNs = System.nanoTime() + POST_TAP_VERIFY_TIMEOUT_MS * 1_000_000L
        var lastTile: MatchedTileInfo? = null
        var lastIface = PixelSystemProbes.isHotspotInterfaceActive()

        while (System.nanoTime() < deadlineNs) {
            if (isSuperseded(generation)) break
            if (PixelSystemProbes.isDeviceSecurelyLocked(this)) break

            lastTile = findHotspotTileAcrossRoots()
            lastIface = PixelSystemProbes.isHotspotInterfaceActive()

            val confirmed = if (desiredOn) {
                lastIface || lastTile?.detectedOn == true
            } else {
                !lastIface && lastTile?.detectedOn == false
            }
            if (confirmed) {
                return PostTapVerification(lastTile, lastIface)
            }

            withTimeoutOrNull(140L) {
                systemUiEventChannel.receive()
            }
        }
        return PostTapVerification(lastTile, lastIface)
    }

    private suspend fun waitForHotspotTile(timeoutMs: Long, generation: Long): MatchedTileInfo? {
        if (timeoutMs <= 0L) return findHotspotTileAcrossRoots()
        val startNs = System.nanoTime()
        val deadlineNs = startNs + timeoutMs * 1_000_000L
        var qsSeenWithoutMatchSinceNs: Long? = null

        while (System.nanoTime() < deadlineNs) {
            if (isSuperseded(generation)) return null
            val roots = collectSystemUiRoots()
            val found = findHotspotTileInRoots(roots)
            if (found != null) return found

            // Once Quick Settings tiles have rendered for >= 450ms without Hotspot on this page,
            // exit early so we can check Page 2 promptly instead of burning the entire timeout.
            if (HotspotTileMatcher.treeContainsQuickSettings(roots, AccessibilityNodeAdapter)) {
                val now = System.nanoTime()
                val firstSeen = qsSeenWithoutMatchSinceNs ?: now.also { qsSeenWithoutMatchSinceNs = it }
                if (now - firstSeen >= 450L * 1_000_000L) {
                    return null
                }
            }

            withTimeoutOrNull(120L) {
                systemUiEventChannel.receive()
            }
        }
        return findHotspotTileAcrossRoots()
    }

    private fun findHotspotTileAcrossRoots(): MatchedTileInfo? {
        return findHotspotTileInRoots(collectSystemUiRoots())
    }

    private fun findHotspotTileInRoots(roots: List<AccessibilityNodeInfo>): MatchedTileInfo? {
        if (roots.isEmpty()) return null
        val match = HotspotTileMatcher.findBestTile(roots, AccessibilityNodeAdapter) ?: return null
        return MatchedTileInfo(
            node = match.clickableNode,
            label = match.label,
            debugStateSummary = match.debugStateSummary,
            detectedOn = match.detectedOn,
            isUnavailable = match.isUnavailable
        )
    }

    private fun collectSystemUiRoots(): List<AccessibilityNodeInfo> {
        val result = mutableListOf<AccessibilityNodeInfo>()
        try {
            rootInActiveWindow?.let { activeRoot ->
                if (safePackageName(activeRoot) == SYSTEM_UI_PACKAGE) {
                    result.add(activeRoot)
                }
            }
        } catch (_: Exception) {
        }
        try {
            windows?.forEach { window ->
                val root = try {
                    window?.root
                } catch (_: Exception) {
                    null
                } ?: return@forEach
                if (safePackageName(root) == SYSTEM_UI_PACKAGE && result.none { it == root }) {
                    result.add(root)
                }
            }
        } catch (_: Exception) {
        }
        return result
    }

    private fun tryScrollQuickSettingsForward(): Boolean {
        val roots = collectSystemUiRoots()
        for (root in roots) {
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            var visited = 0
            while (queue.isNotEmpty() && visited < 280) {
                val node = queue.removeFirst()
                visited++
                val viewId = safeViewId(node)
                val className = safeClassName(node)
                if (HotspotTileMatcher.isExcludedContainer(viewId, className)) continue

                val isScrollable = try {
                    node.isScrollable
                } catch (_: Exception) {
                    false
                }
                if (HotspotTileMatcher.isScrollableQuickSettingsPager(viewId, className, isScrollable)) {
                    if (safePerformAction(node, AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) {
                        return true
                    }
                }
                val count = safeChildCount(node)
                for (i in 0 until count) {
                    safeGetChild(node, i)?.let { queue.add(it) }
                }
            }
        }
        return false
    }

    private fun isQuickSettingsOrShadeExpanded(): Boolean {
        val roots = collectSystemUiRoots()
        if (roots.isEmpty()) return false
        return HotspotTileMatcher.treeContainsQuickSettings(roots, AccessibilityNodeAdapter)
    }

    private fun isActiveWindowSystemUiShade(): Boolean {
        val activeRoot = try {
            rootInActiveWindow
        } catch (_: Exception) {
            null
        } ?: return false
        if (safePackageName(activeRoot) != SYSTEM_UI_PACKAGE) return false
        return HotspotTileMatcher.treeContainsQuickSettings(listOf(activeRoot), AccessibilityNodeAdapter)
    }

    private fun dismissQuickSettingsCleanly() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (isQuickSettingsOrShadeExpanded()) {
                try {
                    performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
                } catch (_: Exception) {
                }
            }
            // Never fall back to GLOBAL_ACTION_BACK on API 31+ so we never hit Back inside a user's app.
            return
        }
        // On API 24-30, ONLY issue BACK when positively confirmed unlocked & inside SystemUI shade.
        if (!PixelSystemProbes.isDeviceLocked(this) && isActiveWindowSystemUiShade()) {
            try {
                performGlobalAction(GLOBAL_ACTION_BACK)
            } catch (_: Exception) {
            }
        }
    }

    private fun safePerformClick(node: AccessibilityNodeInfo): Boolean {
        try {
            node.refresh()
        } catch (_: Exception) {
        }
        return safePerformAction(node, AccessibilityNodeInfo.ACTION_CLICK)
    }

    private fun safePerformAction(node: AccessibilityNodeInfo, action: Int): Boolean {
        return try {
            node.performAction(action)
        } catch (_: Exception) {
            false
        }
    }

    private fun safePackageName(node: AccessibilityNodeInfo?): String? {
        return try {
            node?.packageName?.toString()
        } catch (_: Exception) {
            null
        }
    }

    private fun safeViewId(node: AccessibilityNodeInfo): String? {
        return try {
            node.viewIdResourceName
        } catch (_: Exception) {
            null
        }
    }

    private fun safeClassName(node: AccessibilityNodeInfo): String? {
        return try {
            node.className?.toString()
        } catch (_: Exception) {
            null
        }
    }

    private fun safeChildCount(node: AccessibilityNodeInfo): Int {
        return try {
            node.childCount.coerceAtLeast(0)
        } catch (_: Exception) {
            0
        }
    }

    private fun safeGetChild(node: AccessibilityNodeInfo, index: Int): AccessibilityNodeInfo? {
        return try {
            node.getChild(index)
        } catch (_: Exception) {
            null
        }
    }

    private object AccessibilityNodeAdapter : HotspotTileMatcher.NodeAdapter<AccessibilityNodeInfo> {
        override fun viewId(node: AccessibilityNodeInfo): String? = try {
            node.viewIdResourceName
        } catch (_: Exception) {
            null
        }

        override fun className(node: AccessibilityNodeInfo): String? = try {
            node.className?.toString()
        } catch (_: Exception) {
            null
        }

        override fun text(node: AccessibilityNodeInfo): CharSequence? = try {
            node.text
        } catch (_: Exception) {
            null
        }

        override fun contentDescription(node: AccessibilityNodeInfo): CharSequence? = try {
            node.contentDescription
        } catch (_: Exception) {
            null
        }

        override fun stateDescription(node: AccessibilityNodeInfo): CharSequence? =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                try {
                    node.stateDescription
                } catch (_: Exception) {
                    null
                }
            } else {
                null
            }

        override fun isClickable(node: AccessibilityNodeInfo): Boolean = try {
            node.isClickable
        } catch (_: Exception) {
            false
        }

        override fun isScrollable(node: AccessibilityNodeInfo): Boolean = try {
            node.isScrollable
        } catch (_: Exception) {
            false
        }

        override fun isChecked(node: AccessibilityNodeInfo): Boolean = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
                node.checked == AccessibilityNodeInfo.CHECKED_STATE_TRUE
            } else {
                @Suppress("DEPRECATION")
                node.isChecked
            }
        } catch (_: Exception) {
            false
        }

        override fun isSelected(node: AccessibilityNodeInfo): Boolean = try {
            node.isSelected
        } catch (_: Exception) {
            false
        }

        override fun childCount(node: AccessibilityNodeInfo): Int = try {
            node.childCount.coerceAtLeast(0)
        } catch (_: Exception) {
            0
        }

        override fun getChild(node: AccessibilityNodeInfo, index: Int): AccessibilityNodeInfo? = try {
            node.getChild(index)
        } catch (_: Exception) {
            null
        }
    }

    private data class InFlightToggle(
        val desiredOn: Boolean,
        val generation: Long,
        val deferred: CompletableDeferred<ToggleResult>
    )

    companion object {
        private const val SYSTEM_UI_PACKAGE = "com.android.systemui"
        private const val PAGE_1_WAIT_TIMEOUT_MS = 1600L
        private const val PAGED_WAIT_TIMEOUT_MS = 1000L
        private const val POST_SCROLL_SETTLE_MS = 320L
        private const val POST_TAP_VERIFY_TIMEOUT_MS = 1600L
        private const val TOTAL_TOGGLE_TIMEOUT_MS = 8500L
        private const val MAX_QS_SCROLL_PAGES = 2

        private val coordinatorMutex = Mutex()
        private val toggleMutex = Mutex()

        @Volatile
        private var latestGeneration: Long = 0L

        @Volatile
        private var activeWaiters: Int = 0

        private var activeInFlight: InFlightToggle? = null

        @Volatile
        private var instanceRef: WeakReference<HotspotAccessibilityService?> = WeakReference(null)

        fun isBound(): Boolean = instanceRef.get() != null

        private fun isSuperseded(generation: Long): Boolean = latestGeneration != generation

        private fun hasPendingWaiter(): Boolean = activeWaiters > 1

        suspend fun requestHotspotToggle(desiredOn: Boolean, reason: String): ToggleResult {
            val service = instanceRef.get()
            if (service == null) {
                val msg = "Accessibility engine is not enabled — enable AutoSpot in Accessibility Settings"
                LiveAutomationBus.appendTrace(msg, isError = true)
                return ToggleResult.FallbackRequired(msg)
            }

            while (true) {
                // Coalesce overlapping requests for the same desired state; supersede older queued requests.
                var existingToJoin: InFlightToggle? = null
                var myEntry: InFlightToggle? = null
                var myGeneration = 0L

                coordinatorMutex.withLock {
                    val current = activeInFlight
                    if (current != null && !current.deferred.isCompleted && current.desiredOn == desiredOn) {
                        existingToJoin = current
                    } else {
                        myGeneration = ++latestGeneration
                        activeWaiters++
                        val created = InFlightToggle(
                            desiredOn = desiredOn,
                            generation = myGeneration,
                            deferred = CompletableDeferred()
                        )
                        activeInFlight = created
                        myEntry = created
                    }
                }

                val shared = existingToJoin
                if (shared != null) {
                    val joined = try {
                        withTimeoutOrNull(TOTAL_TOGGLE_TIMEOUT_MS) {
                            shared.deferred.await()
                        }
                    } catch (_: Throwable) {
                        // If OUR caller cancelled, rethrow CancellationException;
                        // if only the original request's caller cancelled, retry as our own request.
                        currentCoroutineContext().ensureActive()
                        null
                    }
                    if (joined != null) return joined
                    continue
                }

                val entry = myEntry ?: continue
                return try {
                    val result = toggleMutex.withLock {
                        if (isSuperseded(myGeneration)) {
                            ToggleResult.FallbackRequired("Superseded by newer hotspot toggle request")
                        } else {
                            withTimeoutOrNull(TOTAL_TOGGLE_TIMEOUT_MS) {
                                service.executeToggle(
                                    desiredOn = desiredOn,
                                    reason = reason,
                                    generation = myGeneration
                                )
                            } ?: run {
                                withContext(NonCancellable) {
                                    service.dismissQuickSettingsCleanly()
                                }
                                ToggleResult.FallbackRequired("Hotspot Quick Settings toggle timed out")
                            }
                        }
                    }
                    entry.deferred.complete(result)
                    result
                } catch (t: Throwable) {
                    entry.deferred.completeExceptionally(t)
                    throw t
                } finally {
                    withContext(NonCancellable) {
                        coordinatorMutex.withLock {
                            activeWaiters = (activeWaiters - 1).coerceAtLeast(0)
                            if (activeInFlight === entry) {
                                activeInFlight = null
                            }
                        }
                    }
                }
            }
        }
    }
}
