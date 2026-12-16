package com.example.service

import android.accessibilityservice.AccessibilityService
import android.os.Build
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.example.system.PixelSystemProbes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
 * Pure matching logic for Pixel / AOSP Quick Settings Hotspot tiles.
 * Kept isolated so unit tests can verify tile label and state parsing across Android versions.
 */
object HotspotTileMatcher {
    private val exactHotspotLabels = setOf(
        "hotspot",
        "wi-fi hotspot",
        "wifi hotspot",
        "mobile hotspot",
        "personal hotspot",
        "tethering",
        "wi-fi tethering"
    )

    private val excludedKeywords = listOf(
        "hotspot on",
        "autospot",
        "instant hotspot",
        "hotspot settings",
        "turning hotspot",
        "turn off",
        "paused",
        "enabling",
        "queued"
    )

    fun matchesHotspotLabel(text: CharSequence?, contentDescription: CharSequence?): Boolean {
        val rawInputs = listOfNotNull(
            text?.toString()?.trim()?.takeIf { it.isNotEmpty() },
            contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        )
        if (rawInputs.isEmpty()) return false

        val combined = rawInputs.joinToString(" ").lowercase()
        if (excludedKeywords.any { combined.contains(it) }) return false

        // Match only exact Quick Settings tile titles or comma/newline-delimited tile descriptions
        // (e.g. "Hotspot", "Hotspot, Off", "Wi-Fi hotspot, 0 devices") — never full notification sentences.
        val segments = rawInputs
            .flatMap { it.lowercase().split(',', '\n', '.', '•', '|') }
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        return segments.any { it in exactHotspotLabels }
    }

    private val deviceCountRegex = Regex("""\b(\d+|no)\s+devices?\b""")

    fun parseTileActiveState(
        isChecked: Boolean,
        isSelected: Boolean,
        stateDescription: CharSequence?,
        text: CharSequence?,
        contentDescription: CharSequence?,
        secondaryTexts: List<String> = emptyList()
    ): Pair<Boolean?, Boolean> {
        val rawSegments = buildList {
            stateDescription?.toString()?.takeIf { it.isNotBlank() }?.let { add(it) }
            contentDescription?.toString()?.takeIf { it.isNotBlank() }?.let { add(it) }
            text?.toString()?.takeIf { it.isNotBlank() }?.let { add(it) }
            secondaryTexts.forEach { entry ->
                if (entry.isNotBlank()) add(entry)
            }
        }
        val normalizedSegments = rawSegments.map { it.trim().lowercase() }
        val splitTokens = normalizedSegments
            .flatMap { it.split(',', '\n', '•', '|') }
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        val allText = normalizedSegments.joinToString(" ")

        if (allText.contains("unavailable") || allText.contains("disabled by")) {
            return null to true
        }

        val stateDesc = stateDescription?.toString()?.trim()?.lowercase().orEmpty()

        val explicitOff = stateDesc == "off" ||
            stateDesc.startsWith("off,") ||
            splitTokens.any { it == "off" || it == "disabled" || it == "not active" || it == "inactive" } ||
            allText.contains(", off") ||
            allText.endsWith(" off")

        // Pixel Quick Settings Hotspot tile displays "0 devices", "No devices", "1 device", etc.
        // ONLY when the hotspot is actively ON.
        val hasDeviceCountSubtitle = deviceCountRegex.containsMatchIn(allText)

        val explicitOn = stateDesc == "on" ||
            stateDesc.startsWith("on,") ||
            stateDesc.contains("active") ||
            stateDesc.contains("connected") ||
            splitTokens.any {
                it == "on" || it == "active" || it == "enabled" ||
                    it == "turning on" || it == "sharing"
            } ||
            allText.contains(", on") ||
            allText.endsWith(" on") ||
            allText.contains("devices connected") ||
            hasDeviceCountSubtitle

        val active: Boolean? = when {
            explicitOn && !explicitOff -> true
            explicitOff && !explicitOn -> false
            isChecked || isSelected -> true
            else -> null
        }
        return active to false
    }
}

class HotspotAccessibilityService : AccessibilityService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onServiceConnected() {
        super.onServiceConnected()
        instanceRef = WeakReference(this)
        LiveAutomationBus.update { it.copy(isAccessibilityBound = true) }
        LiveAutomationBus.appendTrace("Hotspot Accessibility Engine connected (SystemUI scoped)")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Event-driven on demand during toggle requests; we never inspect non-SystemUI apps
        // and we never capture or store text from user screens.
    }

    override fun onInterrupt() {
        LiveAutomationBus.appendTrace("Accessibility engine interrupted by system", isError = true)
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        instanceRef = WeakReference(null)
        LiveAutomationBus.update { it.copy(isAccessibilityBound = false) }
        LiveAutomationBus.appendTrace("Hotspot Accessibility Engine disconnected")
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instanceRef = WeakReference(null)
        LiveAutomationBus.update { it.copy(isAccessibilityBound = false) }
        serviceScope.cancel()
        super.onDestroy()
    }

    private suspend fun executeToggle(desiredOn: Boolean, reason: String): ToggleResult {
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
        LiveAutomationBus.appendTrace("Expanded Pixel Quick Settings shade")

        // Give SystemUI time to render Quick Settings tiles, then search node tree
        var matched = waitForHotspotTile(timeoutMs = 2000L)

        // If not on Page 1, try scrolling the Quick Settings pager once to Page 2
        if (matched == null) {
            LiveAutomationBus.appendTrace("Tile not on Page 1 — checking Page 2")
            val scrolled = tryScrollQuickSettingsForward()
            if (scrolled) {
                delay(400L)
                matched = waitForHotspotTile(timeoutMs = 1200L)
            }
        }

        if (matched == null) {
            dismissQuickSettingsCleanly()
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
        if (!desiredOn && currentTileOn == null && !ifaceActive && !LiveAutomationBus.state.value.isHotspotActive && !isManualTest) {
            dismissQuickSettingsCleanly()
            LiveAutomationBus.appendTrace("Hotspot appears inactive — skipped OFF tap")
            return ToggleResult.AlreadyInDesiredState(isOn = false)
        }

        val clickableTarget = findClickableAncestor(matched.node) ?: matched.node
        val clicked = clickableTarget.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        if (!clicked) {
            dismissQuickSettingsCleanly()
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
        delay(650L)

        // If tapping on lock screen triggered a keyguard unlock prompt, queue retry on unlock
        if (PixelSystemProbes.isDeviceSecurelyLocked(this)) {
            val msg = "Pixel requested unlock for Hotspot — will retry automatically after unlock"
            LiveAutomationBus.appendTrace(msg)
            return ToggleResult.WaitingForUnlock(msg)
        }

        // Re-check tile state while Quick Settings is still open to verify the toggle took effect
        val postTapTile = waitForHotspotTile(timeoutMs = 500L)
        val verifiedInterface = PixelSystemProbes.isHotspotInterfaceActive()
        val observedAfterTap = postTapTile?.detectedOn ?: if (desiredOn) true else verifiedInterface
        LiveAutomationBus.appendTrace(
            "Post-tap check → ${if (observedAfterTap) "ON" else "OFF"}" +
                (postTapTile?.let { " [${it.debugStateSummary}]" } ?: "")
        )

        LiveAutomationBus.update {
            it.copy(
                isHotspotActive = observedAfterTap,
                hotspotObservedByTile = observedAfterTap
            )
        }

        dismissQuickSettingsCleanly()
        LiveAutomationBus.appendTrace("Dismissed Quick Settings shade cleanly")
        return ToggleResult.Toggled(nowOn = observedAfterTap)
    }

    private suspend fun waitForHotspotTile(timeoutMs: Long): MatchedTileInfo? {
        val start = System.currentTimeMillis()
        while (System.currentTimeMillis() - start < timeoutMs) {
            val roots = collectSystemUiRoots()
            for (root in roots) {
                val found = findHotspotTileInTree(root)
                if (found != null) return found
            }
            delay(130L)
        }
        return null
    }

    private fun collectSystemUiRoots(): List<AccessibilityNodeInfo> {
        val result = mutableListOf<AccessibilityNodeInfo>()
        try {
            windows?.forEach { window ->
                val root = window.root ?: return@forEach
                val pkg = root.packageName?.toString()
                if (pkg == SYSTEM_UI_PACKAGE) {
                    result.add(root)
                }
            }
        } catch (_: Exception) {
            // Fall through to rootInActiveWindow
        }
        rootInActiveWindow?.let { activeRoot ->
            if (activeRoot.packageName?.toString() == SYSTEM_UI_PACKAGE &&
                result.none { it == activeRoot }
            ) {
                result.add(activeRoot)
            }
        }
        return result
    }

    private fun findHotspotTileInTree(root: AccessibilityNodeInfo): MatchedTileInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < 700) {
            val node = queue.removeFirst()
            visited++

            // Prune SystemUI notification shade subtrees so ongoing notifications
            // (e.g. "Turning Hotspot OFF in 1s..." or "Hotspot Settings") are never matched.
            if (isNotificationContainer(node)) continue

            if (HotspotTileMatcher.matchesHotspotLabel(node.text, node.contentDescription)) {
                val clickable = findClickableAncestor(node)
                if (clickable != null && !isInsideNotificationTree(clickable)) {
                    val signals = collectTileSubtreeSignals(clickable)
                    val primaryStateDesc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        clickable.stateDescription ?: node.stateDescription ?: signals.stateDescriptions.firstOrNull()
                    } else {
                        null
                    }
                    val (detectedOn, unavailable) = HotspotTileMatcher.parseTileActiveState(
                        isChecked = clickable.isChecked || node.isChecked || signals.anyChecked,
                        isSelected = clickable.isSelected || node.isSelected || signals.anySelected,
                        stateDescription = primaryStateDesc,
                        text = clickable.text ?: node.text,
                        contentDescription = clickable.contentDescription ?: node.contentDescription,
                        secondaryTexts = signals.allTexts + signals.stateDescriptions
                    )
                    val label = (node.text ?: node.contentDescription ?: "Hotspot").toString()
                    val debugSummary = buildList {
                        signals.allTexts.distinct().forEach { add(it) }
                        signals.stateDescriptions.distinct().forEach { if (!contains(it)) add("state=$it") }
                        if (clickable.isChecked || node.isChecked || signals.anyChecked) add("checked")
                        if (clickable.isSelected || node.isSelected || signals.anySelected) add("selected")
                    }.joinToString(" | ").ifBlank { "no-subtext" }

                    return MatchedTileInfo(
                        node = clickable,
                        label = label,
                        debugStateSummary = debugSummary,
                        detectedOn = detectedOn,
                        isUnavailable = unavailable
                    )
                }
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return null
    }

    private fun isNotificationContainer(node: AccessibilityNodeInfo): Boolean {
        val viewId = node.viewIdResourceName?.lowercase().orEmpty()
        if (viewId.isEmpty()) return false
        return viewId.contains("notification_stack") ||
            viewId.contains("expandable_notification") ||
            viewId.contains("notification_container") ||
            viewId.contains("status_bar_latest_event") ||
            viewId.contains("notification_main_column") ||
            viewId.contains("actions_container")
    }

    private fun isInsideNotificationTree(node: AccessibilityNodeInfo): Boolean {
        var current: AccessibilityNodeInfo? = node
        var depth = 0
        while (current != null && depth < 10) {
            if (isNotificationContainer(current)) return true
            val viewId = current.viewIdResourceName?.lowercase().orEmpty()
            if (viewId.contains("notification") && !viewId.contains("qs")) return true
            current = current.parent
            depth++
        }
        return false
    }

    private data class TileSubtreeSignals(
        val anyChecked: Boolean,
        val anySelected: Boolean,
        val allTexts: List<String>,
        val stateDescriptions: List<String>
    )

    private fun collectTileSubtreeSignals(tileRoot: AccessibilityNodeInfo): TileSubtreeSignals {
        var anyChecked = false
        var anySelected = false
        val texts = mutableListOf<String>()
        val stateDescs = mutableListOf<String>()

        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(tileRoot)
        var visited = 0
        while (queue.isNotEmpty() && visited < 24) {
            val current = queue.removeFirst()
            visited++
            if (current.isChecked) anyChecked = true
            if (current.isSelected) anySelected = true
            current.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { texts.add(it) }
            current.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { texts.add(it) }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                current.stateDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { stateDescs.add(it) }
            }
            for (i in 0 until current.childCount) {
                current.getChild(i)?.let { queue.add(it) }
            }
        }
        return TileSubtreeSignals(
            anyChecked = anyChecked,
            anySelected = anySelected,
            allTexts = texts,
            stateDescriptions = stateDescs
        )
    }

    private fun findClickableAncestor(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var current: AccessibilityNodeInfo? = node
        var depth = 0
        while (current != null && depth < 5) {
            if (current.isClickable) return current
            current = current.parent
            depth++
        }
        return null
    }

    private fun tryScrollQuickSettingsForward(): Boolean {
        val roots = collectSystemUiRoots()
        for (root in roots) {
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            var visited = 0
            while (queue.isNotEmpty() && visited < 250) {
                val node = queue.removeFirst()
                visited++
                val viewId = node.viewIdResourceName.orEmpty().lowercase()
                if (node.isScrollable && (viewId.contains("pager") || viewId.contains("qs"))) {
                    if (node.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) {
                        return true
                    }
                }
                for (i in 0 until node.childCount) {
                    node.getChild(i)?.let { queue.add(it) }
                }
            }
        }
        return false
    }

    private fun dismissQuickSettingsCleanly() {
        val dismissed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
        } else {
            false
        }
        if (!dismissed) {
            performGlobalAction(GLOBAL_ACTION_BACK)
        }
    }

    companion object {
        private const val SYSTEM_UI_PACKAGE = "com.android.systemui"
        private val toggleMutex = Mutex()

        @Volatile
        private var instanceRef: WeakReference<HotspotAccessibilityService?> = WeakReference(null)

        fun isBound(): Boolean = instanceRef.get() != null

        suspend fun requestHotspotToggle(desiredOn: Boolean, reason: String): ToggleResult {
            val service = instanceRef.get()
            if (service == null) {
                val msg = "Accessibility engine is not enabled — enable AutoSpot in Accessibility Settings"
                LiveAutomationBus.appendTrace(msg, isError = true)
                return ToggleResult.FallbackRequired(msg)
            }
            return toggleMutex.withLock {
                service.executeToggle(desiredOn = desiredOn, reason = reason)
            }
        }
    }
}
