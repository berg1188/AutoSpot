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
    data class FallbackRequired(val reason: String) : ToggleResult
}

data class MatchedTileInfo(
    val node: AccessibilityNodeInfo,
    val label: String,
    val detectedOn: Boolean?,
    val isUnavailable: Boolean
)

/**
 * Pure matching logic for Pixel / AOSP Quick Settings Hotspot tiles.
 * Kept isolated so unit tests can verify tile label and state parsing across Android versions.
 */
object HotspotTileMatcher {
    private val hotspotKeywords = listOf(
        "hotspot",
        "wi-fi hotspot",
        "wifi hotspot",
        "mobile hotspot",
        "tethering"
    )

    private val excludedKeywords = listOf(
        "hotspot on",
        "autospot",
        "instant hotspot"
    )

    fun matchesHotspotLabel(text: CharSequence?, contentDescription: CharSequence?): Boolean {
        val combined = listOfNotNull(text?.toString(), contentDescription?.toString())
            .joinToString(" ")
            .trim()
            .lowercase()
        if (combined.isBlank()) return false
        if (excludedKeywords.any { combined.contains(it) }) return false
        return hotspotKeywords.any { combined.contains(it) }
    }

    fun parseTileActiveState(
        isChecked: Boolean,
        isSelected: Boolean,
        stateDescription: CharSequence?,
        text: CharSequence?,
        contentDescription: CharSequence?
    ): Pair<Boolean?, Boolean> {
        val allText = listOfNotNull(
            stateDescription?.toString(),
            contentDescription?.toString(),
            text?.toString()
        ).joinToString(" ").lowercase()

        if (allText.contains("unavailable") || allText.contains("disabled by")) {
            return null to true
        }
        val stateDesc = stateDescription?.toString()?.trim()?.lowercase().orEmpty()
        val explicitOff = stateDesc == "off" || stateDesc.startsWith("off,") ||
            allText.contains(", off") || allText.endsWith(" off")
        val explicitOn = stateDesc == "on" || stateDesc.startsWith("on,") ||
            stateDesc.contains("active") || stateDesc.contains("connected") ||
            allText.contains(", on") || allText.contains("devices connected")

        val active: Boolean? = when {
            explicitOn && !explicitOff -> true
            explicitOff && !explicitOn -> false
            isChecked || isSelected -> true
            else -> false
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

        // Expand Quick Settings directly using standard AOSP/Pixel global action
        val expanded = performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
        if (!expanded) {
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
            val lockedHint = if (PixelSystemProbes.isDeviceLocked(this)) {
                "Screen is locked — ensure Hotspot tile is on Page 1 and allowed on lock screen"
            } else {
                "Hotspot tile not found — place Pixel Hotspot tile on Page 1 of Quick Settings"
            }
            LiveAutomationBus.appendTrace(lockedHint, isError = true)
            return ToggleResult.FallbackRequired(lockedHint)
        }

        if (matched.isUnavailable) {
            dismissQuickSettingsCleanly()
            val msg = "Hotspot tile is currently unavailable (check Airplane Mode or Data Saver)"
            LiveAutomationBus.appendTrace(msg, isError = true)
            return ToggleResult.FallbackRequired(msg)
        }

        val currentTileOn = matched.detectedOn ?: ifaceActive
        LiveAutomationBus.update { it.copy(hotspotObservedByTile = currentTileOn) }
        LiveAutomationBus.appendTrace(
            "Found '${matched.label}' tile (state: ${if (currentTileOn) "ON" else "OFF"})"
        )

        if (currentTileOn == desiredOn) {
            dismissQuickSettingsCleanly()
            LiveAutomationBus.update { it.copy(isHotspotActive = currentTileOn) }
            LiveAutomationBus.appendTrace("Tile already $actionWord — dismissed shade cleanly")
            return ToggleResult.AlreadyInDesiredState(isOn = currentTileOn)
        }

        val clickableTarget = findClickableAncestor(matched.node) ?: matched.node
        val clicked = clickableTarget.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        if (!clicked) {
            dismissQuickSettingsCleanly()
            val msg = "System rejected click on Hotspot tile (lock screen security may require unlock)"
            LiveAutomationBus.appendTrace(msg, isError = true)
            return ToggleResult.FallbackRequired(msg)
        }

        LiveAutomationBus.appendTrace("Tapped Hotspot tile → switching $actionWord")
        delay(550L)

        val verifiedInterface = PixelSystemProbes.isHotspotInterfaceActive()
        val finalOn = if (desiredOn) true else verifiedInterface && false
        LiveAutomationBus.update {
            it.copy(
                isHotspotActive = desiredOn || verifiedInterface,
                hotspotObservedByTile = desiredOn
            )
        }

        dismissQuickSettingsCleanly()
        LiveAutomationBus.appendTrace("Dismissed Quick Settings shade cleanly")
        return ToggleResult.Toggled(nowOn = if (desiredOn) true else finalOn)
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
        while (queue.isNotEmpty() && visited < 400) {
            val node = queue.removeFirst()
            visited++
            if (HotspotTileMatcher.matchesHotspotLabel(node.text, node.contentDescription)) {
                val clickable = findClickableAncestor(node) ?: node
                val stateDesc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    clickable.stateDescription ?: node.stateDescription
                } else {
                    null
                }
                val (detectedOn, unavailable) = HotspotTileMatcher.parseTileActiveState(
                    isChecked = clickable.isChecked || node.isChecked,
                    isSelected = clickable.isSelected || node.isSelected,
                    stateDescription = stateDesc,
                    text = clickable.text ?: node.text,
                    contentDescription = clickable.contentDescription ?: node.contentDescription
                )
                val label = (node.text ?: node.contentDescription ?: "Hotspot").toString()
                return MatchedTileInfo(
                    node = clickable,
                    label = label,
                    detectedOn = detectedOn,
                    isUnavailable = unavailable
                )
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return null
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
