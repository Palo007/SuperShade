package com.supershade.shizuku

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.os.IBinder
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuRemoteProcess
import java.util.concurrent.TimeUnit

class StatusBarGovernor(
    private val context: Context,
    private val connector: ShizukuPlusConnector,
) {

    @Volatile private var commander: IShadeCommander? = null
    /**
     * The wish: SuperShade wants the system shade blocked. Callers set it before taking [flagLock];
     * every write reads it inside the lock, so whichever write runs last applies the latest wish.
     */
    @Volatile private var shouldDisableExpansion = false

    private val _isCommanderConnected = kotlinx.coroutines.flow.MutableStateFlow(false)
    val isCommanderConnected: kotlinx.coroutines.flow.StateFlow<Boolean> = _isCommanderConnected
    val canRunPrivileged: Boolean get() = _isCommanderConnected.value || connector.hasPermission()

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // Status bar block state (see "System status bar block" below). Declared before the connection
    // callbacks and the init block, which use it.

    private sealed interface Applied {
        data class Helper(val what1: Int, val what2: Int) : Applied
        data class Cmd(val blocked: Boolean) : Applied
    }

    /** One lock for every status bar flag write: ShadeService, the a11y service, StrictBlock, the app and the tile all write. */
    private val flagLock = Mutex()
    /** What is in effect, to skip identical writes. Null: unknown, so the next write goes through. */
    @Volatile private var applied: Applied? = null
    /** HomeSwipe's own helper flags (what1 to what2), kept apart from the block. */
    @Volatile private var homeFlags = NO_FLAGS
    /** Set during [pressTileViaControlCenter]: every block is lifted until the press is done. */
    @Volatile private var pressingControlCenter = false
    /** Set while Control Center is open by [openSystemControlCenter]; every block waits until [releaseSystemPanel]. */
    @Volatile private var holdingSystemPanel = false
    /** When [holdingSystemPanel] was set: a hold expires after [HOLD_MAX_MS] even if no close event came. */
    @Volatile private var holdingSince = 0L
    private val controlCenterLock = Mutex()

    private val serviceArgs: Shizuku.UserServiceArgs get() {
        val ver = try {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode.toInt()
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(context.packageName, 0).versionCode
            }
        } catch (e: Exception) { 1 }
        // daemon(false): Shizuku stops the helper when SuperShade's process dies, and the system then
        // drops the helper's status bar flags. The block relies on that (see "System status bar block").
        return Shizuku.UserServiceArgs(
            ComponentName(context.packageName, ShadeCommanderService::class.java.name)
        ).daemon(false).processNameSuffix("commander").debuggable(false).version(ver)
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            android.util.Log.i("StatusBarGovernor", "ShadeCommanderService bound successfully via Shizuku!")
            commander = IShadeCommander.Stub.asInterface(service)
            rebindJob?.cancel()
            rebindJob = null
            // A new helper holds no flags yet: whatever was applied before doesn't count.
            applied = null
            _isCommanderConnected.value = true
            // Always: moves the block (and HomeSwipe's flags) onto the helper, and its one `none`
            // clears a cmd block from the fallback or from a run that crashed, even while SuperShade is off.
            reapplyInBackground()
        }
        override fun onServiceDisconnected(name: ComponentName?) {
            android.util.Log.w("StatusBarGovernor", "ShadeCommanderService disconnected")
            commander = null
            // The helper's flags died with it.
            applied = null
            _isCommanderConnected.value = false
            // Keep the shade blocked meanwhile, with the cmd fallback...
            if (shouldDisableExpansion) reapplyInBackground()
            // ...but only for a short while: a cmd block outlives a crash, the helper's doesn't.
            if (wantBound) scheduleRebind()
        }
    }

    /** Whether SuperShade wants the helper; false after [unbindService], which stops the rebinding. */
    @Volatile private var wantBound = false
    @Volatile private var rebindJob: Job? = null
    /** When [unbindService] last removed the helper (elapsedRealtime), see [bindService]. */
    @Volatile private var removedAt = 0L

    /** Binds the helper again after it went away by itself: after 1 s, 5 s, 30 s, then every 5 minutes. */
    private fun scheduleRebind() {
        rebindJob?.cancel()
        rebindJob = serviceScope.launch {
            var attempt = 0
            while (wantBound && commander == null) {
                delay(REBIND_DELAYS_MS[minOf(attempt, REBIND_DELAYS_MS.lastIndex)])
                attempt++
                if (wantBound && commander == null) withContext(Dispatchers.Main) { bindService() }
            }
        }
    }

    init {
        // On every Shizuku connect, write the current state once (not only while blocking): if
        // SuperShade started before Shizuku did, this is what clears a cmd block left by a crashed run.
        connector.isConnected
            .onEach { connected ->
                if (!connected) {
                    applied = null
                } else if (connector.hasPermission()) {
                    bindService()
                    reapplyInBackground()
                }
            }
            .launchIn(CoroutineScope(SupervisorJob() + Dispatchers.Main))

        connector.hasPermissionFlow
            .onEach { granted ->
                if (granted && connector.isConnected.value) {
                    bindService()
                    reapplyInBackground()
                }
            }
            .launchIn(CoroutineScope(SupervisorJob() + Dispatchers.Main))
    }

    fun bindService() {
        wantBound = true
        if (!connector.hasPermission()) {
            android.util.Log.d("StatusBarGovernor", "bindService skipped: Shizuku permission not granted")
            return
        }
        if (_isCommanderConnected.value && commander != null) return
        // Just after unbindService() the removed helper may still be exiting, and Shizuku would hand
        // back that dying one: bind a moment later instead.
        val sinceRemoval = SystemClock.elapsedRealtime() - removedAt
        if (sinceRemoval < REMOVE_SETTLE_MS) {
            serviceScope.launch {
                delay(REMOVE_SETTLE_MS - sinceRemoval)
                if (wantBound && commander == null) withContext(Dispatchers.Main) { bindService() }
            }
            return
        }
        try {
            android.util.Log.i("StatusBarGovernor", "Binding Shizuku UserService...")
            Shizuku.bindUserService(serviceArgs, serviceConnection)
        } catch (e: Exception) {
            android.util.Log.e("StatusBarGovernor", "bindUserService failed", e)
        }
    }

    /**
     * Stops the helper. Its flags and watches are lifted first rather than left to its death, and
     * it is removed (not just unbound), so no helper process is left behind.
     */
    fun unbindService() {
        wantBound = false
        rebindJob?.cancel()
        rebindJob = null
        val c = commander
        commander = null
        applied = null
        homeFlags = NO_FLAGS
        _isCommanderConnected.value = false
        if (c != null) {
            runCatching { c.setStatusBarDisabled(0, 0) }
            runCatching { c.stopHomeSwipe() }
            runCatching { c.stopKeyWatch() }
        }
        if (!runCatching { Shizuku.pingBinder() }.getOrDefault(false)) return
        removedAt = SystemClock.elapsedRealtime()
        // remove = true makes Shizuku stop the helper process now. In API 13.1.5 that call skips the
        // library's own connection bookkeeping, so the second call clears it; otherwise a later
        // "died" callback of this old helper could null the commander of the next one.
        runCatching { Shizuku.unbindUserService(serviceArgs, serviceConnection, true) }
        runCatching { Shizuku.unbindUserService(serviceArgs, serviceConnection, false) }
    }

    private fun executeShizukuProcess(cmd: Array<String>): java.lang.Process? {
        return try {
            val method = Shizuku::class.java.getDeclaredMethod(
                "newProcess",
                Array<String>::class.java,
                Array<String>::class.java,
                String::class.java,
            ).apply { isAccessible = true }
            method.invoke(null, cmd, null, null) as? java.lang.Process
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Runs [cmd] with Shizuku's own process API (the fallback when the helper isn't there).
     * Returns the exit code (null if it couldn't run or didn't end within [PROCESS_TIMEOUT_S]) and,
     * with [wantOutput], what it printed. The process is always closed and destroyed: a leaked one
     * keeps its pipes and a process in Shizuku's server alive.
     */
    private fun runShizukuProcess(cmd: Array<String>, wantOutput: Boolean): Pair<Int?, String> {
        val proc = executeShizukuProcess(cmd) ?: return null to ""
        val out = StringBuilder()
        try {
            runCatching { proc.outputStream.close() }
            // Read on a side thread, so a command that never closes its output can't block past the timeout.
            val drain = if (wantOutput) Thread({
                runCatching {
                    proc.inputStream.bufferedReader().use { r ->
                        val buf = CharArray(4096)
                        while (true) {
                            val n = r.read(buf)
                            if (n < 0) break
                            synchronized(out) { if (out.length < MAX_OUTPUT_CHARS) out.append(buf, 0, n) }
                        }
                    }
                }
            }, "SuperShade-shizuku-out").apply { isDaemon = true; start() } else null
            val done = try {
                if (proc is ShizukuRemoteProcess) proc.waitForTimeout(PROCESS_TIMEOUT_S, TimeUnit.SECONDS)
                else proc.waitFor(PROCESS_TIMEOUT_S, TimeUnit.SECONDS)
            } catch (e: InterruptedException) {
                throw e
            } catch (e: Exception) {
                // A Shizuku server without the timed wait: wait plainly, as before.
                proc.waitFor()
                true
            }
            if (!done) {
                runCatching { proc.destroyForcibly() }
                return null to ""
            }
            drain?.join(1000)
            return proc.exitValue() to synchronized(out) { out.toString() }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            return null to ""
        } catch (e: Exception) {
            return null to ""
        } finally {
            runCatching { proc.inputStream.close() }
            runCatching { proc.errorStream.close() }
            runCatching { proc.outputStream.close() }
            runCatching { proc.destroy() }
        }
    }

    /** The helper's answer, or null if there's no helper or it failed (then Shizuku runs it instead). */
    private fun helperExec(cmd: Array<String>): Boolean? =
        try { commander?.exec(cmd) } catch (e: Exception) { null }

    suspend fun runShell(vararg args: String): Boolean = withContext(Dispatchers.IO) {
        runShellBlocking(*args)
    }

    suspend fun runShellOutput(vararg args: String): String = withContext(Dispatchers.IO) {
        try {
            if (!connector.hasPermission()) return@withContext ""
            val cmd = Array(args.size) { args[it] }
            // The helper runs as the same shell user as a Shizuku process, so its answer (even an
            // empty one) stands; running the command a second time would only double the wait.
            val c = commander
            if (c != null) {
                val direct = try { c.execForOutput(cmd) } catch (e: Exception) { null }
                if (direct != null) return@withContext direct
            }
            runShizukuProcess(cmd, wantOutput = true).second.trim()
        } catch (e: Exception) { "" }
    }

    /**
     * The app on screen (the top resumed activity's package), or null without Shizuku.
     * Used so the media pop-up doesn't announce a song in the very app you're looking at.
     */
    suspend fun foregroundPackage(): String? {
        val out = runShellOutput("sh", "-c", "dumpsys activity activities | grep -m2 -E 'topResumedActivity|mResumedActivity'")
        return Regex("""\su\d+\s+([a-zA-Z0-9._]+)/""").find(out)?.groupValues?.get(1)
    }

    /** A place [pkg]'s media can play: phone speaker, earbuds, a cast device. */
    data class AudioOutput(val id: String, val name: String, val type: Int, val selected: Boolean) {
        val isBluetooth get() = type == TYPE_BLUETOOTH_A2DP || type == TYPE_BLE_HEADSET || type == TYPE_HEARING_AID
        val isSpeaker get() = type == TYPE_BUILTIN_SPEAKER

        companion object {
            // MediaRoute2Info.TYPE_* values (API 34 constants, kept here for older SDK stubs).
            const val TYPE_BUILTIN_SPEAKER = 2
            const val TYPE_WIRED_HEADSET = 3
            const val TYPE_WIRED_HEADPHONES = 4
            const val TYPE_BLUETOOTH_A2DP = 8
            const val TYPE_HEARING_AID = 23
            const val TYPE_BLE_HEADSET = 26
        }
    }

    /** Outputs for the app playing [pkg], or null when the Shizuku helper isn't available. */
    suspend fun listAudioOutputs(pkg: String): List<AudioOutput>? = withContext(Dispatchers.IO) {
        val c = commander ?: run { bindService(); return@withContext null }
        try {
            val arr = org.json.JSONArray(c.listAudioOutputs(pkg))
            List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                AudioOutput(o.getString("id"), o.getString("name"), o.getInt("type"), o.getBoolean("selected"))
            }
        } catch (e: Exception) {
            android.util.Log.w("StatusBarGovernor", "listAudioOutputs failed", e)
            null
        }
    }

    suspend fun selectAudioOutput(pkg: String, routeId: String): Boolean = withContext(Dispatchers.IO) {
        try { commander?.selectAudioOutput(pkg, routeId) == true } catch (_: Exception) { false }
    }

    // --- System status bar block ---
    //
    // Two ways to keep the system shade from opening:
    // - The helper (preferred): it sets StatusBarManager disable flags on its own binder token. The
    //   helper is a non-daemon Shizuku user service, so it is stopped when SuperShade's process dies,
    //   and the system drops a dead process's flags by itself: the block can't outlive SuperShade.
    // - `cmd statusbar send-disable-flag` (fallback, only without the helper): system_server holds it
    //   on a token of its own that never dies, so only an explicit `none` lifts it. After a
    //   force-stop, crash or uninstall it would stay until reboot.
    // The helper has a single token, so HomeSwipe's own flags and the block are combined into one
    // write. All writes go through [flagLock] and [applyLocked].

    /**
     * Whether writes still honour the Control Center hold. It expires after [HOLD_MAX_MS] without a
     * timer of its own: a timed re-block would collapse a panel the user is still using. Expired,
     * the next ordinary write (a toggle, StrictBlock's re-check, HomeSwipe) blocks again.
     */
    private fun holding(): Boolean =
        holdingSystemPanel && SystemClock.elapsedRealtime() - holdingSince < HOLD_MAX_MS

    /** The block bit and HomeSwipe's flags as they should be on the helper right now. */
    private fun helperTarget(): Applied.Helper {
        val lifted = pressingControlCenter || holding()
        val block = shouldDisableExpansion && !lifted
        val home = if (lifted) NO_FLAGS else homeFlags
        return Applied.Helper(home.first or (if (block) DISABLE_EXPAND else 0), home.second)
    }

    /**
     * Writes the current wishes (block, HomeSwipe's flags, a Control Center lift) to the system.
     * Call only inside [flagLock]. [force] writes even if nothing changed; [clearCmd] also sends
     * `cmd ... none` on the helper path, to clear a cmd block left by anyone before.
     */
    private suspend fun applyLocked(force: Boolean, clearCmd: Boolean = false): Boolean {
        val block = shouldDisableExpansion && !pressingControlCenter && !holding()
        val before = applied
        val c = commander
        if (c != null) {
            val target = helperTarget()
            if (!force && !clearCmd && before == target) return true
            // Unknown until the write is done: a write cut short must not leave a wrong cache behind.
            applied = null
            val ok = try { c.setStatusBarDisabled(target.what1, target.what2) } catch (e: Exception) { false }
            if (ok) {
                // The helper holds the block now. A block sent with cmd before (by the fallback, or a
                // run that crashed) would never lift by itself: clear it once, after the helper's
                // flags are set, so the shade is never unblocked in between.
                if (clearCmd || before !is Applied.Helper) runShell("cmd", "statusbar", "send-disable-flag", "none")
                applied = target
                return true
            }
            android.util.Log.w("StatusBarGovernor", "Helper status bar flags failed; using cmd")
        }
        val target = Applied.Cmd(block)
        if (!force && !clearCmd && before == target) return true
        applied = null
        val ok = if (block) {
            runShell("cmd", "statusbar", "send-disable-flag", "statusbar-expansion") ||
                runShell("/system/bin/cmd", "statusbar", "send-disable-flag", "statusbar-expansion") ||
                runShell("sh", "-c", "cmd statusbar send-disable-flag statusbar-expansion")
        } else {
            runShell("cmd", "statusbar", "send-disable-flag", "none")
        }
        if (ok) applied = target
        return ok
    }

    /**
     * Runs [write] inside [flagLock] on the IO threads. It isn't cancellable once it has the lock:
     * a write cut in half is worse than one that finishes.
     */
    private suspend fun locked(write: suspend () -> Boolean): Boolean = withContext(Dispatchers.IO) {
        flagLock.withLock { withContext(NonCancellable) { write() } }
    }

    /**
     * [locked] for callers that can't suspend. Waits at most [LOCK_WAIT_MS] for the lock (another
     * write may be running a shell command). If it doesn't get it, the write runs in the background
     * instead and this returns false: the write isn't lost and the caller isn't stuck.
     */
    private fun lockedBlocking(write: suspend () -> Boolean): Boolean = runBlocking {
        val got = withTimeoutOrNull(LOCK_WAIT_MS) { flagLock.lock(); true } == true
        if (!got) {
            serviceScope.launch { locked(write) }
            return@runBlocking false
        }
        try { write() } finally { flagLock.unlock() }
    }

    private fun reapplyInBackground() {
        serviceScope.launch { locked { applyLocked(force = true) } }
    }

    suspend fun disableExpansion(): Boolean {
        shouldDisableExpansion = true
        return locked { applyLocked(force = false) }
    }

    suspend fun enableExpansion(): Boolean {
        shouldDisableExpansion = false
        return locked { applyLocked(force = false) }
    }

    fun enableExpansionBlocking(): Boolean {
        shouldDisableExpansion = false
        return lockedBlocking { applyLocked(force = false) }
    }

    /**
     * Writes the block again even if it looks applied (something else may have lifted it), but only
     * while SuperShade wants it: this never turns the block on by itself. For StrictBlock's re-checks.
     */
    suspend fun reassertBlock(): Boolean {
        if (!shouldDisableExpansion) return false
        return locked { if (shouldDisableExpansion) applyLocked(force = true) else false }
    }

    /**
     * Lifts SuperShade's block and Control Center hold, and clears any `cmd` block left over (from a
     * crash, for instance). HomeSwipe's own flags stay, HomeSwipe lifts those itself. This doesn't
     * close a system panel the user has open; call [collapse] for that.
     */
    suspend fun restoreSystemStatusBar(): Boolean {
        shouldDisableExpansion = false
        holdingSystemPanel = false
        return locked { applyLocked(force = true, clearCmd = true) }
    }

    fun restoreSystemStatusBarBlocking(): Boolean {
        shouldDisableExpansion = false
        holdingSystemPanel = false
        return lockedBlocking { applyLocked(force = true, clearCmd = true) }
    }

    /**
     * SuperShade is shutting down: lift everything it set (block, HomeSwipe's flags, any cmd block),
     * without closing panels. Runs on its own thread and returns after at most [timeoutMs], so it is
     * safe from the main thread in onDestroy.
     */
    fun restoreOnShutdownBlocking(timeoutMs: Long = 1500L) {
        shouldDisableExpansion = false
        holdingSystemPanel = false
        homeFlags = NO_FLAGS
        val worker = Thread({
            try {
                runBlocking {
                    // Let a write in progress finish first, so it can't put the block back after this.
                    // If it takes too long, restore anyway: lifting matters more than the order here.
                    val got = withTimeoutOrNull(timeoutMs / 3) { flagLock.lock(); true } == true
                    try {
                        applied = null
                        try { commander?.setStatusBarDisabled(0, 0) } catch (_: Exception) {}
                        runShell("cmd", "statusbar", "send-disable-flag", "none")
                    } finally {
                        if (got) flagLock.unlock()
                    }
                    // Without the lock, a write already under way (that read the old wish) may land
                    // after this one: queue one more write, which reads the wish now off.
                    if (!got) serviceScope.launch { locked { applyLocked(force = true, clearCmd = true) } }
                }
            } catch (e: Exception) {
                android.util.Log.w("StatusBarGovernor", "Shutdown restore failed", e)
            }
        }, "SuperShade-restore")
        worker.isDaemon = true
        worker.start()
        try { worker.join(timeoutMs) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
    }

    /**
     * HomeSwipe's helper flags. They are combined with the block (the helper has one token) and,
     * unlike `cmd statusbar`, dropped by the system when the helper dies, so they can't outlive SuperShade.
     */
    fun setHelperDisableFlags(what1: Int, what2: Int): Boolean {
        homeFlags = what1 to what2
        if (flagLock.tryLock()) {
            return try { runBlocking { applyLocked(force = false) } } finally { flagLock.unlock() }
        }
        // Another write holds the lock (maybe running a shell command). HomeSwipe's lift on a finger
        // down must beat the launcher's handoff (~35 ms), so don't wait: write the helper directly,
        // then let a locked write correct the cache (and anything the other write changed).
        applied = null
        val c = commander
        val ok = if (c != null) {
            val t = helperTarget()
            try { c.setStatusBarDisabled(t.what1, t.what2) } catch (e: Exception) { false }
        } else false
        reapplyInBackground()
        return ok
    }

    /**
     * Presses another app's Quick Settings tile the only way HyperOS allows: through its own
     * Control Center. SystemUI binds a tile's service only while the panel is open, and drops
     * `click-tile` for unbound tiles ("CustomTileExt ... isBound: false"), so: lift SuperShade's
     * panel block, open Control Center, wait for the tiles to bind, press, close, block again.
     * Control Center shows for about half a second. Returns false without Shizuku.
     */
    suspend fun pressTileViaControlCenter(component: String): Boolean = withContext(Dispatchers.IO) {
        if (!connector.hasPermission()) return@withContext false
        controlCenterLock.withLock {
            pressingControlCenter = true
            try {
                locked { applyLocked(force = true) }
                if (!runShell("cmd", "statusbar", "expand-settings")) return@withLock false
                delay(CONTROL_CENTER_BIND_MS)
                runShell("cmd", "statusbar", "click-tile", component)
            } finally {
                // Must run even if the tap's coroutine was cancelled, or Control Center stays open
                // with the block lifted.
                withContext(NonCancellable) {
                    delay(CONTROL_CENTER_AFTER_CLICK_MS)
                    runShell("cmd", "statusbar", "collapse")
                    pressingControlCenter = false
                    // The live wishes, not the ones from before the press: SuperShade may have been
                    // switched off (or HomeSwipe's flags changed) meanwhile.
                    locked { applyLocked(force = false) }
                }
            }
        }
    }

    /**
     * Opens HyperOS's own Control Center for the user (SuperShade's swipe left). SuperShade's
     * blocks are lifted and stay lifted, so the panel can be used, until [releaseSystemPanel]
     * is called once it has closed (after [HOLD_MAX_MS], the next write blocks again). Returns false without Shizuku or if
     * it couldn't be opened.
     */
    suspend fun openSystemControlCenter(): Boolean = withContext(Dispatchers.IO) {
        if (!connector.hasPermission()) return@withContext false
        controlCenterLock.withLock {
            holdingSince = SystemClock.elapsedRealtime()
            holdingSystemPanel = true
            locked { applyLocked(force = true) }
            val opened = runShell("cmd", "statusbar", "expand-settings")
            if (!opened) withContext(NonCancellable) { reblockLocked() }
            opened
        }
    }

    /** Control Center opened by [openSystemControlCenter] has closed (or never came): block again. */
    suspend fun releaseSystemPanel() = withContext(Dispatchers.IO) {
        if (!holdingSystemPanel) return@withContext
        controlCenterLock.withLock {
            if (holdingSystemPanel) withContext(NonCancellable) { reblockLocked() }
        }
    }

    /**
     * The raw hold, even past [HOLD_MAX_MS]: the a11y service still treats the panel as the user's
     * (no auto-collapse) and still calls [releaseSystemPanel] when it closes.
     */
    val isHoldingSystemPanel: Boolean get() = holdingSystemPanel

    /** Whether [openSystemControlCenter] can run (it needs Shizuku's permission, not just the helper). */
    val canOpenControlCenter: Boolean get() = connector.hasPermission()

    private suspend fun reblockLocked() {
        holdingSystemPanel = false
        // The live wishes: SuperShade may have been switched off or HomeSwipe's flags changed meanwhile.
        locked { applyLocked(force = false) }
    }

    /** Starts the helper's home screen swipe watch; "maxX maxY" of the touchscreen, "" without one, null without the helper. */
    fun startHomeSwipe(listener: IHomeSwipeListener): String? {
        val c = commander ?: return null
        // When the watch ends by itself the helper lifts all of its flags, the block included, and
        // tells only the listener. This relay also puts the block back.
        val relay = object : IHomeSwipeListener.Stub() {
            override fun onTouch(action: Int, x: Int, y: Int, pointers: Int, timeUs: Long) =
                listener.onTouch(action, x, y, pointers, timeUs)

            override fun onLauncherHandoff(controlCenter: Boolean) = listener.onLauncherHandoff(controlCenter)

            override fun onWatchEnded() {
                homeFlags = NO_FLAGS
                applied = null
                // Always, not only while blocking: it also corrects the cache if a write was under way.
                reapplyInBackground()
                listener.onWatchEnded()
            }
        }
        return try { c.startHomeSwipe(relay) } catch (e: Exception) {
            android.util.Log.w("StatusBarGovernor", "startHomeSwipe failed", e)
            null
        }
    }

    fun stopHomeSwipe() {
        try { commander?.stopHomeSwipe() } catch (_: Exception) {}
    }

    /** Starts the helper's raw volume key reader; false if it isn't connected or found no keys. */
    fun startKeyWatch(listener: IKeyWatchListener): Boolean =
        try { commander?.startKeyWatch(listener) ?: false } catch (e: Exception) {
            android.util.Log.w("StatusBarGovernor", "startKeyWatch failed", e)
            false
        }

    fun stopKeyWatch() {
        try { commander?.stopKeyWatch() } catch (_: Exception) {}
    }

    fun runShellBlocking(vararg args: String): Boolean {
        return try {
            if (!connector.hasPermission()) return false
            val cmd = Array(args.size) { args[it] }
            helperExec(cmd) ?: (runShizukuProcess(cmd, wantOutput = false).first == 0)
        } catch (e: Exception) { false }
    }

    /**
     * Turns the system's own pop-up (heads-up) notifications back on. Only used to undo older
     * builds, which turned them off for the whole phone: with them off, SystemUI also drops the
     * full-screen intent of an incoming call while the phone is unlocked, so the call screen
     * never comes up. SuperShade no longer turns them off.
     */
    suspend fun restoreSystemHeadsUp(): Boolean =
        runShell("settings", "put", "global", "heads_up_notifications_enabled", "1")

    fun restoreSystemHeadsUpBlocking(): Boolean =
        runShellBlocking("settings", "put", "global", "heads_up_notifications_enabled", "1")

    suspend fun clickTile(component: String): Boolean =
        runShell("cmd", "statusbar", "click-tile", component)

    suspend fun getCurrentTiles(): String =
        runShellOutput("settings", "get", "secure", "sysui_qs_tiles")

    suspend fun collapse(): Boolean =
        runShell("cmd", "statusbar", "collapse") ||
        runShell("/system/bin/cmd", "statusbar", "collapse") ||
        runShell("sh", "-c", "cmd statusbar collapse")

    suspend fun expandSettings(): Boolean =
        runShell("cmd", "statusbar", "expand-settings")

    // --- Direct Settings Control via Shizuku ---

    suspend fun putSetting(table: String, key: String, value: String): Boolean =
        runShell("settings", "put", table, key, value)

    suspend fun getSetting(table: String, key: String): String =
        runShellOutput("settings", "get", table, key)

    // --- Privileged Hardware & System Toggles ---

    suspend fun setWifi(enabled: Boolean): Boolean =
        runShell("svc", "wifi", if (enabled) "enable" else "disable")

    suspend fun setData(enabled: Boolean): Boolean =
        runShell("svc", "data", if (enabled) "enable" else "disable")

    suspend fun setBluetooth(enabled: Boolean): Boolean =
        runShell("svc", "bluetooth", if (enabled) "enable" else "disable")

    suspend fun setNfc(enabled: Boolean): Boolean =
        runShell("svc", "nfc", if (enabled) "enable" else "disable")

    suspend fun setAirplaneMode(enabled: Boolean): Boolean =
        runShell("cmd", "connectivity", "airplane-mode", if (enabled) "enable" else "disable")

    suspend fun setLocationEnabled(enabled: Boolean): Boolean =
        runShell("cmd", "location", "set-location-enabled", if (enabled) "true" else "false")

    suspend fun setUiModeNight(night: Boolean): Boolean =
        runShell("cmd", "uimode", "night", if (night) "yes" else "no")

    suspend fun setDnd(enabled: Boolean): Boolean =
        runShell("cmd", "notification", "set_dnd", if (enabled) "on" else "off")

    suspend fun setBatterySaver(enabled: Boolean): Boolean =
        runShell("cmd", "power", "set-mode", if (enabled) "1" else "0")

    suspend fun setHotspot(enabled: Boolean): Boolean =
        runShell("cmd", "connectivity", "tether", if (enabled) "start-tethering" else "stop-tethering")

    suspend fun setAutoRotate(enabled: Boolean): Boolean =
        putSetting("system", "accelerometer_rotation", if (enabled) "1" else "0")

    suspend fun setExtraDim(enabled: Boolean): Boolean =
        putSetting("secure", "reduce_bright_colors_activated", if (enabled) "1" else "0")

    suspend fun setAlwaysOnDisplay(enabled: Boolean): Boolean {
        val s1 = putSetting("secure", "aod_mode", if (enabled) "1" else "0")
        val s2 = putSetting("secure", "doze_always_on", if (enabled) "1" else "0")
        return s1 || s2
    }

    // --- Privileged Power & System Actions ---

    suspend fun restartSystemUI(): Boolean =
        runShell("pkill", "-f", "com.android.systemui")

    suspend fun reboot(reason: String? = null): Boolean = withContext(Dispatchers.IO) {
        when (reason?.lowercase()) {
            "recovery" -> {
                runShell("cmd", "power", "reboot", "recovery") ||
                runShell("setprop", "sys.powerctl", "reboot,recovery")
            }
            "bootloader", "download" -> {
                runShell("cmd", "power", "reboot", "bootloader") ||
                runShell("reboot", "bootloader") ||
                runShell("reboot", "download")
            }
            "systemui", "soft" -> {
                restartSystemUI()
            }
            else -> {
                runShell("svc", "power", "reboot") ||
                runShell("cmd", "power", "reboot") ||
                runShell("reboot")
            }
        }
    }

    suspend fun shutdown(): Boolean = withContext(Dispatchers.IO) {
        runShell("svc", "power", "shutdown") ||
        runShell("cmd", "power", "shutdown") ||
        runShell("reboot", "-p")
    }

    suspend fun lockScreen(): Boolean =
        runShell("input", "keyevent", "26")

    suspend fun takeScreenshot(): Boolean =
        runShell("input", "keyevent", "120")

    private companion object {
        /** Control Center open long enough for SystemUI to bind its tiles' services. */
        const val CONTROL_CENTER_BIND_MS = 450L
        /** Lets the tile handle the click before the panel closes again. */
        const val CONTROL_CENTER_AFTER_CLICK_MS = 250L
        /** StatusBarManager.DISABLE_EXPAND: no system panel can be pulled down (what `statusbar-expansion` sets). */
        const val DISABLE_EXPAND = 0x00010000
        val NO_FLAGS = 0 to 0
        /** A Control Center hold ends by itself after this, in case its close event never comes. */
        const val HOLD_MAX_MS = 60_000L
        /** Waits before binding a helper that went away by itself again: 1 s, 5 s, 30 s, then every 5 minutes. */
        val REBIND_DELAYS_MS = longArrayOf(1_000L, 5_000L, 30_000L, 300_000L)
        /** A removed helper may still be exiting this long; binding sooner could attach to it. */
        const val REMOVE_SETTLE_MS = 1_000L
        /** How long a non-suspending flag write waits for the lock before handing the write to the background. */
        const val LOCK_WAIT_MS = 2_000L
        /** A Shizuku fallback process that hasn't ended by then is killed. */
        const val PROCESS_TIMEOUT_S = 5L
        const val MAX_OUTPUT_CHARS = 256 * 1024
    }
}
