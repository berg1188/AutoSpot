package com.example.service

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.Build
import android.os.PowerManager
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

class HotspotAccessibilityService : AccessibilityService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val systemUiEventChannel = Channel<Unit>(Channel.CONFLATED)

    override fun onServiceConnected() {
        super.onServiceConnected()
        instanceRef = WeakReference(this)
        LiveAutomationBus.update { it.copy(isAccessibilityBound = true) }
        LiveAutomationBus.appendTrace("Auto-toggle helper connected (SystemUI scoped)")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Strictly SystemUI-scoped signal only — never captures or stores text from any screen.
        if (event?.packageName?.toString() == SYSTEM_UI_PACKAGE) {
            systemUiEventChannel.trySend(Unit)
        }
    }

    override fun onInterrupt() {
        LiveAutomationBus.appendTrace("Auto-toggle helper interrupted by system", isError = true)
    }

    override fun onUnbind(intent: Intent?): Boolean {
        instanceRef = WeakReference(null)
        LiveAutomationBus.update { it.copy(isAccessibilityBound = false) }
        LiveAutomationBus.appendTrace("Auto-toggle helper disconnected")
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
        LiveAutomationBus.appendTrace("Hotspot $actionWord requested ($reason)")

        // Fast-path idempotent checks via active SoftAP network interface
        val ifaceActive = PixelSystemProbes.isHotspotInterfaceActive()
        if (ifaceActive) {
            hasObservedSoftApInterface = true
        }
        if (desiredOn && ifaceActive) {
            LiveAutomationBus.update { it.copy(isHotspotActive = true) }
            LiveAutomationBus.appendTrace("Hotspot is already active — skipped Quick Settings")
            return ToggleResult.AlreadyInDesiredState(isOn = true)
        }

        val isManualTest = reason.contains("Manual", ignoreCase = true)
        if (!desiredOn &&
            !ifaceActive &&
            !isManualTest &&
            (hasObservedSoftApInterface || !LiveAutomationBus.state.value.isHotspotActive)
        ) {
            LiveAutomationBus.update { it.copy(isHotspotActive = false) }
            LiveAutomationBus.appendTrace("Hotspot is already off — skipped Quick Settings")
            return ToggleResult.AlreadyInDesiredState(isOn = false)
        }

        // Never wake or expand Quick Settings when device is securely locked by PIN/biometrics
        if (PixelSystemProbes.isDeviceSecurelyLocked(this)) {
            val msg = if (desiredOn) {
                "Phone is locked — hotspot will start as soon as you unlock"
            } else {
                "Phone is locked — hotspot will turn off as soon as you unlock"
            }
            LiveAutomationBus.appendTrace(msg)
            return ToggleResult.WaitingForUnlock(msg)
        }

        var wakeLock: PowerManager.WakeLock? = null
        var shadeOpenedByUs = false
        var shadeDismissed = false
        try {
            // If screen is off but NOT securely locked (e.g., Extend Unlock / Trusted Device with car),
            // briefly wake the screen so Quick Settings can expand hands-free from a pocket or purse.
            if (!PixelSystemProbes.isScreenInteractive(this)) {
                wakeLock = PixelSystemProbes.wakeScreenBriefly(this, timeoutMs = 4500L)
                if (wakeLock != null) {
                    var waitedMs = 0L
                    while (!PixelSystemProbes.isScreenInteractive(this) && waitedMs < SCREEN_WAKE_POLL_TIMEOUT_MS) {
                        if (isSuperseded(generation)) {
                            return ToggleResult.FallbackRequired("Superseded by newer hotspot request")
                        }
                        delay(60L)
                        waitedMs += 60L
                    }
                }
                if (!PixelSystemProbes.isScreenInteractive(this) || PixelSystemProbes.isDeviceSecurelyLocked(this)) {
                    val msg = if (desiredOn) {
                        "Phone screen is asleep — hotspot will start when unlocked"
                    } else {
                        "Phone screen is asleep — hotspot will turn off when unlocked"
                    }
                    LiveAutomationBus.appendTrace(msg)
                    return ToggleResult.WaitingForUnlock(msg)
                }
                LiveAutomationBus.appendTrace("Woke screen briefly via Extend Unlock / Trusted Device")
            }

            if (isSuperseded(generation)) {
                return ToggleResult.FallbackRequired("Superseded by newer hotspot request")
            }

            // Drain stale SystemUI pulses before expanding Quick Settings
            while (systemUiEventChannel.tryReceive().isSuccess) {
                // drain
            }

            // Expand Quick Settings directly using standard AOSP global action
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
            LiveAutomationBus.appendTrace("Opened Quick Settings")

            var matched = waitForHotspotTile(timeoutMs = PAGE_1_WAIT_TIMEOUT_MS, generation = generation)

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
                return ToggleResult.FallbackRequired("Superseded by newer hotspot request")
            }

            if (matched == null) {
                dismissQuickSettingsCleanly()
                shadeDismissed = true
                if (PixelSystemProbes.isDeviceLocked(this)) {
                    val msg = "Phone is locked — hotspot will toggle once unlocked"
                    LiveAutomationBus.appendTrace(msg)
                    return ToggleResult.WaitingForUnlock(msg)
                }
                val hint = "Hotspot tile not found — place your Hotspot tile on Page 1 of Quick Settings"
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
                        hotspotObservedByTile = desiredOn,
                        qsTileVerified = true
                    )
                }
                LiveAutomationBus.appendTrace("Tile already $actionWord — closed Quick Settings")
                return ToggleResult.AlreadyInDesiredState(isOn = desiredOn)
            }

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

            val verification = awaitPostTapVerification(desiredOn = desiredOn, generation = generation)

            if (PixelSystemProbes.isDeviceSecurelyLocked(this)) {
                val msg = "Phone requested unlock for Hotspot — will retry automatically after unlock"
                LiveAutomationBus.appendTrace(msg)
                return ToggleResult.WaitingForUnlock(msg)
            }

            val postTile = verification.tile
            val verifiedInterface = verification.interfaceActive
            if (verifiedInterface) {
                hasObservedSoftApInterface = true
            }
            val tileState = postTile?.detectedOn

            if (desiredOn && tileState == false && !verifiedInterface) {
                dismissQuickSettingsCleanly()
                shadeDismissed = true
                if (PixelSystemProbes.isDeviceLocked(this)) {
                    val msg = "Unlock required to enable Hotspot — waiting for unlock"
                    LiveAutomationBus.appendTrace(msg)
                    return ToggleResult.WaitingForUnlock(msg)
                }
                val msg = "Hotspot tile stayed OFF — tap Settings to turn on manually"
                LiveAutomationBus.appendTrace(msg, isError = true)
                return ToggleResult.FallbackRequired(msg)
            }
            if (!desiredOn && tileState == true && verifiedInterface) {
                dismissQuickSettingsCleanly()
                shadeDismissed = true
                if (PixelSystemProbes.isDeviceLocked(this)) {
                    val msg = "Unlock required to turn off Hotspot — waiting for unlock"
                    LiveAutomationBus.appendTrace(msg)
                    return ToggleResult.WaitingForUnlock(msg)
                }
                val msg = "Hotspot stayed ON — tap Settings to turn off manually"
                LiveAutomationBus.appendTrace(msg, isError = true)
                return ToggleResult.FallbackRequired(msg)
            }
            if (desiredOn && postTile == null && !verifiedInterface) {
                dismissQuickSettingsCleanly()
                shadeDismissed = true
                if (PixelSystemProbes.isDeviceLocked(this)) {
                    val msg = "Unlock required to enable Hotspot — waiting for unlock"
                    LiveAutomationBus.appendTrace(msg)
                    return ToggleResult.WaitingForUnlock(msg)
                }
                val msg = "Could not confirm Hotspot turned on — tap Settings to check"
                LiveAutomationBus.appendTrace(msg, isError = true)
                return ToggleResult.FallbackRequired(msg)
            }

            val observedAfterTap = when {
                desiredOn -> tileState == true ||
                    verifiedInterface ||
                    (postTile != null && currentTileOn == false && tileState == null)
                else -> tileState == true || verifiedInterface
            }

            LiveAutomationBus.appendTrace(
                "Post-tap check → ${if (observedAfterTap) "ON" else "OFF"}" +
                    (postTile?.let { " [${it.debugStateSummary}]" } ?: "")
            )

            LiveAutomationBus.update {
                it.copy(
                    isHotspotActive = observedAfterTap,
                    hotspotObservedByTile = tileState ?: observedAfterTap,
                    qsTileVerified = it.qsTileVerified || (desiredOn && observedAfterTap) || (!desiredOn && !observedAfterTap)
                )
            }

            dismissQuickSettingsCleanly()
            shadeDismissed = true
            LiveAutomationBus.appendTrace("Closed Quick Settings")
            return ToggleResult.Toggled(nowOn = observedAfterTap)
        } finally {
            if (shadeOpenedByUs && !shadeDismissed && !hasPendingWaiter()) {
                withContext(NonCancellable) {
                    dismissQuickSettingsCleanly()
                }
            }
            runCatching {
                if (wakeLock?.isHeld == true) {
                    wakeLock.release()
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
            if (lastIface) hasObservedSoftApInterface = true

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
            return
        }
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
        private const val SCREEN_WAKE_POLL_TIMEOUT_MS = 600L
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

        @Volatile
        var hasObservedSoftApInterface: Boolean = false
            internal set

        private var activeInFlight: InFlightToggle? = null

        @Volatile
        private var instanceRef: WeakReference<HotspotAccessibilityService?> = WeakReference(null)

        fun isBound(): Boolean = instanceRef.get() != null

        private fun isSuperseded(generation: Long): Boolean = latestGeneration != generation

        private fun hasPendingWaiter(): Boolean = activeWaiters > 1

        suspend fun requestHotspotToggle(desiredOn: Boolean, reason: String): ToggleResult {
            val service = instanceRef.get()
            if (service == null) {
                val msg = "Auto-toggle helper is not enabled — enable AutoSpot in Accessibility Settings"
                LiveAutomationBus.appendTrace(msg, isError = true)
                return ToggleResult.FallbackRequired(msg)
            }

            while (true) {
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
                            ToggleResult.FallbackRequired("Superseded by newer hotspot request")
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
                                ToggleResult.FallbackRequired("Quick Settings hotspot toggle timed out")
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
