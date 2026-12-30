package io.github.mariepop13.auvlo.skydive

import android.accessibilityservice.AccessibilityService
import android.app.*
import android.content.*
import android.content.pm.ActivityInfo
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Rect
import android.graphics.drawable.Icon
import android.hardware.display.DisplayManager
import android.os.*
import android.util.Log
import android.view.Display
import android.view.WindowManager
import android.widget.Toast
import io.github.mariepop13.auvlo.MainActivity
import io.github.mariepop13.auvlo.DeviceControls
import io.github.mariepop13.auvlo.ChatLogin
import io.github.mariepop13.auvlo.R
import io.github.mariepop13.auvlo.StartWidget
import io.github.mariepop13.auvlo.SessionStartRequests
import io.github.mariepop13.auvlo.sessionStartRequests
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

class SkydiveForeground : android.app.Service() {
    companion object {
        internal const val EXTRA_RETURN_TO_CALLER = "auvlo.return_to_caller"
        internal const val EXTRA_TEXT_MODE = "auvlo.text_mode"
        private val current = MutableStateFlow<SkydiveForeground?>(null)
        val session = current.asStateFlow()
        val active get() = current.value
        private const val SESSION_NOTIFICATION = 1
        internal const val SESSION_NOTIFICATION_CHANNEL = "session"
        private const val DISPLAY_SETTLE_TIMEOUT_MS = 5000L
        private const val DISPLAY_CONFIGURATION = ActivityInfo.CONFIG_SCREEN_SIZE or
            ActivityInfo.CONFIG_SMALLEST_SCREEN_SIZE or ActivityInfo.CONFIG_ORIENTATION or ActivityInfo.CONFIG_DENSITY
    }
    private val main = Handler(Looper.getMainLooper())
    private var startRequestId: String? = null
    private val timing by lazy { JSONObject(assets.open("skydive/timing.json").bufferedReader()
        .use { it.readText() }) }
    private val transport get() = timing.getJSONObject("transport")
    val handshake get() = transport.getInt("skydiveHandshakeMs")
    private val deadline = Runnable { end("Connection timed out") }
    private val start = SystemClock.elapsedRealtime()
    private lateinit var ax: SkydiveWindows
    private lateinit var screen: Rect
    private var controls: SkydiveOverlays? = null
    private var textOverlay: TextOverlay? = null
    private var navigation = SessionNavigation.HOME
    private var textMode = false
    private var initialText = ""
    private var composing = false
    private var dictating = false

    internal fun onTextFrame() {
        if (!composing && active === this && !selectedMemoryPending && !memoryProbePending)
            textOverlay?.freshFrame()
    }

    internal fun onTypedReceipt(received: Boolean) {
        if (active !== this) return
        val message = textOverlay?.pendingMessage()
        textOverlay?.receipt(received)
        if (received && message != null && automaticCapture?.mayResume == true) {
            investigationMarker(message)?.let { captureAutomaticAnnotation(it, generation) }
        }
    }

    private fun recoverDraft(consume: Boolean): String? {
        val capture = automaticCapture?.takeIf { it.mayResume } ?: return null
        if (active !== this || !sessionReady || !textMode) return null
        val scope = capture.request.scope
        var draft: String? = null
        MultiNoteStore.withAuthorizedProbe(this, scope.account, scope.space) { store ->
            draft = store.recoverDraft(capture.version, System.currentTimeMillis(), consume)
            true
        }
        return draft
    }

    private fun preserveDraft() {
        val capture = automaticCapture?.takeIf { it.mayResume } ?: return
        val text = textOverlay?.unsentDraft()?.takeIf { it.isNotBlank() } ?: return
        val scope = capture.request.scope
        MultiNoteStore.withAuthorizedProbe(this, scope.account, scope.space) { store ->
            store.keepDraft(capture.version, text, System.currentTimeMillis())
        }
    }

    private fun showTextControls() {
        val overlay = TextOverlay(ax, block = { blocked ->
            composing = blocked
            if (active === this) {
                observe()
                interruptInput()
            }
        }, listening = {
            dictating = it
            if (active === this) publishIndicators()
        }, submit = { text ->
            active === this && sessionReady && !displayTransition.pending && screenAvailable() &&
                !selectedMemoryPending && !memoryProbePending &&
                peer?.sendTyped(text) == true
        }, recover = ::recoverDraft, stop = { end() })
        textOverlay = overlay
        try {
            overlay.show(initialText)
        } catch (_: RuntimeException) {
            end(getString(R.string.text_failed_ui))
        } finally {
            initialText = ""
        }
    }

    private var gesture: SkydiveGesture? = null
    private var peer: SkydivePeer? = null
    private var microphone: SessionMicrophone? = null
    private var sessionReady = false
    private var lastIndicators: String? = null
    internal val muted get() = microphone?.muted
    internal val supportsMemory get() = MemoryAvailability.supported(this)
    internal val isMemoryProbePackage get() = MemoryProbeResume.eligible(this)
    private var memoryProbeAttempt = MemoryProbeAttempt()
    private var memoryProbeCapture = MemoryProbeCapture()
    private var memoryProbePending = false
    internal var selectedMemoryRequired = false
        private set
    @Volatile private var selectedMemory: SelectedMemoryTransport<MultiNoteContextSelector.Request>? = null
    internal var automaticMemoryRequired = false
        private set
    internal val expandedAutomaticMemory get() = automaticCapture?.request?.reviewed?.expanded == true
    internal val automaticTaskManagement get() = automaticCapture?.request?.reviewed?.manageTasks == true
    internal val taskRefs get() = automaticCapture?.taskRefs.orEmpty()
    internal val readOnlyTaskIndices get() = automaticCapture?.request?.reviewed?.readOnlyTaskIndices.orEmpty()
    internal var suppressMemory = false
        private set
    @Volatile private var automaticMemory: SelectedMemoryTransport<AutomaticMemoryBroker.Request>? = null
    private var automaticCapture: AutomaticMemoryCapture? = null

    private fun withAutomatic(request: AutomaticMemoryBroker.Request, action: () -> Boolean): Boolean =
        runCatching {
            request.scope.space == MultiNoteStore.GENERAL &&
                MultiNoteStore.withAuthorizedProbe(this, request.scope.account, MultiNoteStore.GENERAL) { store ->
                    MultiNoteContextSelector.withAutomaticCurrent(store, request.scope, request.reviewed) { action() }
                }
        }.getOrDefault(false)

    private var selectedMemoryStarted = false
    private var selectedMemoryPending = false

    @Volatile private var reviewedSelection: MultiNoteContextSelector.Context? = null

    private fun resolveSelected(request: MultiNoteContextSelector.Request): MultiNoteContextSelector.Context? =
        runCatching {
            if (request.scope.space != MultiNoteStore.GENERAL) null
            else MultiNoteStore.forProbe(this, MultiNoteStore.GENERAL)?.let {
                MultiNoteContextSelector.fromStore(it, request)
            }
        }.getOrNull()

    internal fun consumeSelectedMemory(nonce: String): String? =
        automaticMemory?.consume(nonce) { request ->
            if (withAutomatic(request) { true }) request.reviewed.context?.serialized ?: "{}" else null
        } ?: selectedMemory?.consume(nonce) { request ->
            resolveSelected(request)?.also { reviewedSelection = it }?.serialized
        }

    internal fun sendSelectedMemoryOnce(nonce: String, enqueue: () -> Boolean): Boolean =
        if (automaticMemoryRequired) automaticMemory?.send(nonce) { withAutomatic(it, enqueue) } == true
        else selectedMemory?.send(nonce) { request ->
            val reviewed = reviewedSelection
            reviewedSelection = null
            runCatching {
                reviewed != null && request.scope.space == MultiNoteStore.GENERAL &&
                    MultiNoteStore.withAuthorizedProbe(this, request.scope.account, MultiNoteStore.GENERAL) { store ->
                        MultiNoteContextSelector.withCurrent(store, request, reviewed) { enqueue() }
                    }
            }.getOrDefault(false)
        } == true

    private fun memoryDeliveryFailure() =
        if (taskControlsLocked) R.string.memory_controls_unconfirmed else R.string.memory_probe_unconfirmed

    internal fun onSelectedMemoryResult(nonce: String, received: Boolean) {
        if (active !== this || !selectedMemoryPending ||
            (selectedMemory?.nonce != nonce && automaticMemory?.nonce != nonce)) return
        selectedMemoryPending = false
        automaticCapture?.acknowledge(received)
        if (received && automaticMemoryRequired) {
            val suggestion = when {
                textMode && recoverDraft(false) != null -> R.string.draft_available
                !automaticCapture?.request?.reviewed?.context?.tasks.isNullOrEmpty() -> R.string.continue_task
                else -> null
            }
            if (suggestion != null) Toast.makeText(this, suggestion, Toast.LENGTH_LONG).show()
        }
        if (taskMemorySession.acknowledge(received)) unlockTaskControls()
        // Automatic readiness is routine; a valid receipt still gates memory and controls.
        if (showMemoryStartupReceipt(automaticMemoryRequired, received)) {
            Toast.makeText(this, if (received) R.string.memory_probe_received else memoryDeliveryFailure(),
                Toast.LENGTH_LONG).show()
        }
    }

    private var taskMemoryHandle: TaskMemoryAccess.Handle? = null
    private var taskMemoryConfigured = false
    private var readOriginalMemory = false
    internal var taskMemorySessionEnabled = false
        private set
    private var taskMemorySession = TaskMemorySession(false)
    internal val taskControlsLocked get() = taskMemorySession.controlsLocked
    internal val canUnlockTaskControls get() = active === this && sessionReady && taskMemorySession.canUnlock
    internal val canSendMemoryProbe get() =
        !taskMemoryConfigured && memoryProbeAttempt.canSend(isMemoryProbePackage, active === this, sessionReady, microphone != null)

    internal fun sendMemoryProbe(note: String = MemoryProbeNote.NOTE) {
        if (taskMemoryConfigured || !MemoryProbeNote.isSafe(note)) return
        val posted = memoryProbeAttempt.send(isMemoryProbePackage, active === this, sessionReady,
            microphone != null) { peer?.sendMemoryProbe(note) == true } ?: return
        memoryProbePending = posted
        if (!memoryProbePending) Toast.makeText(this, memoryDeliveryFailure(), Toast.LENGTH_LONG).show()
    }

    private fun sendTaskCard(card: TaskCard?) {
        val posted = memoryProbeAttempt.send(supportsMemory, active === this, sessionReady,
            microphone != null || textMode) { peer?.sendTaskCard(card) == true } ?: return
        memoryProbePending = posted
        if (!posted) Toast.makeText(this, memoryDeliveryFailure(), Toast.LENGTH_LONG).show()
    }

    internal fun revokeTaskCardCapture() {
        taskMemorySession.revokeCapture()
    }

    internal fun unlockTaskControls() {
        if (active === this && sessionReady && taskMemorySession.unlock()) {
            // Discard all earlier command generations and pictures before allowing new actions.
            interruptInput()
            publishIndicators()
        }
    }

    internal fun onMemoryProbeResult(received: Boolean) {
        if (active !== this || !memoryProbePending) return
        memoryProbePending = false
        if (taskMemorySessionEnabled && taskMemorySession.acknowledge(received)) unlockTaskControls()
        Toast.makeText(this, if (received) R.string.memory_probe_received else memoryDeliveryFailure(),
            Toast.LENGTH_LONG).show()
    }
    private var target: SkydiveWindows.Target? = null
    private val power by lazy { getSystemService(PowerManager::class.java)!! }
    private val keyguard by lazy { getSystemService(KeyguardManager::class.java)!! }
    private val displays by lazy { getSystemService(DisplayManager::class.java)!! }
    private var displayRotation: Int? = null
    private var displayConfiguration: Configuration? = null
    private val displayTransition = DisplayTransition()
    private var displayTransitionStartedAt = 0L
    private val settleDisplay = Runnable { finishDisplayTransition() }
    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY) observe()
        }
    }
    private var serial = 0L
    private var w = 0
    private var h = 0
    private var count = 0
    // Use the encoder clock. Main-thread delivery can batch several callbacks.
    private var secondStart = 0L
    private var inSecond = 0
    private var peak = 0
    @Volatile private var frameEpoch = SkydiveFrameEpoch()
    val generation get() = frameEpoch.generation

    internal fun generationForFrame(timestampNs: Long): Long = frameEpoch.forFrame(timestampNs)
    private val locked = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = end("Screen locked")
    }
    override fun onBind(intent: Intent?) = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "stop") { end(); stopSelf(); return START_NOT_STICKY }
        if (active != null) return START_NOT_STICKY
        val projection = intent?.getParcelableExtra("projection", Intent::class.java)
        val task = intent?.getStringExtra("task")
        val access = SkydiveWindows.instance
        val id = intent?.getStringExtra(SessionStartRequests.EXTRA_REQUEST)
        val login = ChatLogin(this)
        val account = login.taskMemoryScope()
        if (access == null || task == null || projection == null || !login.signedIn ||
            account != intent.getStringExtra(DeviceControls.EXTRA_SCOPE)) {
            sessionStartRequests.cancel(id)
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        val request = sessionStartRequests.claim(id)
        if (request == null) {
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        startRequestId = request.id
        if (MemoryAvailability.devBuild(this)) {
            Log.i("Auvlo", "Accepted a new session from " + request.source.name)
        }
        textMode = task.isEmpty() && intent.getBooleanExtra(EXTRA_TEXT_MODE, false)
        navigation = SessionNavigation.resolve(task, intent.getBooleanExtra(EXTRA_RETURN_TO_CALLER, false))
        initialText = task
        sessionReady = false
        memoryProbeAttempt = MemoryProbeAttempt()
        memoryProbeCapture = MemoryProbeCapture()
        memoryProbePending = false
        suppressMemory = task.isNotEmpty() || intent.getBooleanExtra(AutomaticMemoryBroker.EXTRA_SUPPRESS_ALL, false)
        val selectionNonce = intent.getStringExtra(SelectedMemoryBroker.EXTRA_NONCE)
        selectedMemoryRequired = !suppressMemory &&
            (intent.getBooleanExtra(SelectedMemoryBroker.EXTRA_REQUIRED, false) || selectionNonce != null)
        val automaticNonce = intent.getStringExtra(AutomaticMemoryBroker.EXTRA_NONCE)
        automaticMemoryRequired = !suppressMemory && !selectedMemoryRequired &&
            (intent.getBooleanExtra(AutomaticMemoryBroker.EXTRA_REQUIRED, false) || automaticNonce != null)
        val autoRequest = if (automaticMemoryRequired && task.isEmpty() && supportsMemory && automaticNonce != null)
            AutomaticMemoryBroker.claim(automaticNonce) else null
        automaticMemory = if (autoRequest != null && automaticNonce != null)
            SelectedMemoryTransport(automaticNonce, autoRequest) else null
        automaticCapture = autoRequest?.let(::AutomaticMemoryCapture)
        selectedMemory = if (selectedMemoryRequired && task.isEmpty() && supportsMemory && selectionNonce != null)
            SelectedMemoryBroker.claim(selectionNonce)?.let { SelectedMemoryTransport(selectionNonce, it) } else null
        reviewedSelection = null
        selectedMemoryStarted = false
        selectedMemoryPending = false
        readOriginalMemory = supportsMemory && TaskMemoryAccess.shouldReadOriginal(
            intent.getBooleanExtra(TaskMemoryAccess.EXTRA_REVIEWED_ORIGINAL, false), task.isEmpty(),
            suppressMemory, selectedMemoryRequired || automaticMemoryRequired)
        taskMemoryHandle = if (readOriginalMemory) TaskMemoryAccess.handle(this) else null
        val cardState = taskMemoryHandle?.store?.state()
        taskMemoryConfigured = selectedMemoryRequired || automaticMemoryRequired || suppressMemory || cardState != null
        taskMemorySessionEnabled = !suppressMemory && !automaticMemoryRequired && cardState?.mode == TaskCardMode.ENABLED
        val policy = DeviceControls.read(this, account)
        val allowed = policy.name == intent.getStringExtra(DeviceControls.EXTRA_POLICY) &&
            policy.permits(intent.getBooleanExtra(TaskMemoryAccess.EXTRA_DEVICE_CONTROLS, false),
                intent.getStringExtra(DeviceControls.EXTRA_SCOPE), account)
        taskMemorySession = TaskMemorySession(automaticMemoryControlsLocked(selectedMemoryRequired, automaticMemoryRequired,
            suppressMemory, taskMemorySessionEnabled),
            controlsRequested = allowed && (automaticMemory != null || selectedMemory != null || taskMemorySessionEnabled),
            controlsAllowed = allowed)
        if (selectedMemoryRequired || automaticMemoryRequired || suppressMemory) taskMemorySession.revokeCapture()
        ax = access
        ax.dismissEndAlert()
        val manager = getSystemService(NotificationManager::class.java)!!
        manager.createNotificationChannel(NotificationChannel(SESSION_NOTIFICATION_CHANNEL, getString(R.string.app_name), NotificationManager.IMPORTANCE_LOW))
        microphone = if (!textMode && task.isEmpty()) SessionMicrophone(
            record = { enabled, applied -> peer?.setRecording(enabled, applied) },
            status = {},
            indicatorsChanged = ::publishIndicators
        ) else null
        val audio = if (microphone != null || canDictate()) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
        val indicators = indicatorText()
        startForeground(SESSION_NOTIFICATION, sessionNotification(indicators),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or audio)
        lastIndicators = indicators
        current.value = this
        registerReceiver(locked, IntentFilter(Intent.ACTION_SCREEN_OFF), RECEIVER_NOT_EXPORTED)
        try {
            screen = displayBounds()
            check(!screen.isEmpty)
            displayConfiguration = Configuration(resources.configuration)
            displayRotation = displays.getDisplay(Display.DEFAULT_DISPLAY)?.rotation
            displays.registerDisplayListener(displayListener, main)
            val discreet = getSharedPreferences("setup", MODE_PRIVATE)
                .getBoolean(DiscreetCursorIdle.PREF_KEY, false)
            controls = SkydiveOverlays(ax, timing.getJSONObject("overlay").getLong("announcementMs"), discreet)
            gesture = SkydiveGesture(ax, screen, controls!!, timing.getJSONObject("input").getLong("skydiveHoldMs")) {
                x, y -> textOverlay?.hits(x, y) == true
            }
            MainActivity.update(indicators)
            StartWidget.refresh(this)
            navigation.onStart { ax.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME) }
            peer = SkydivePeer(this, task, textMode, projection, captureSize()).also { it.start() }
            main.postDelayed(deadline, handshake.toLong())
            val minutes = getSharedPreferences("setup", MODE_PRIVATE).getInt(SessionDuration.KEY,
                (transport.getLong("skydiveCallMs") / 60_000L).toInt())
            main.postDelayed({
                if (active === this) {
                    val warning = getString(R.string.duration_warning)
                    if (controls?.announce(warning) != true) Toast.makeText(this, warning, Toast.LENGTH_LONG).show()
                }
            }, SessionDuration.warningDelayMs(minutes))
            main.postDelayed({ end(getString(R.string.pill_timeout), timedOut = true) },
                SessionDuration.expiryDelayMs(minutes))
        } catch (_: Exception) { end("Could not start screen sharing. Check app control and try again.") }
        return START_NOT_STICKY
    }

    fun connected(voice: Boolean) {
        if (active !== this) return
        main.removeCallbacks(deadline)
        controls?.connected(voice)
        if (!sessionReady) Toast.makeText(this, R.string.new_session_started, Toast.LENGTH_SHORT).show()
        sessionReady = true
        if (!voice) {
            showTextControls()
            if (active !== this) return
        }
        if (voice) microphone?.connect()
        publishIndicators()
        // New user-started session only. Duplicate readiness or a missing receipt never retries.
        if (automaticMemoryRequired) {
            if ((voice || textMode) && !selectedMemoryStarted) {
                selectedMemoryStarted = true
                val automatic = automaticMemory
                selectedMemoryPending = automatic != null && automatic.enqueue { withAutomatic(it) { true } } &&
                    peer?.sendSelectedMemory(automatic.nonce) == true
                if (!selectedMemoryPending) {
                    automatic?.close()
                    Toast.makeText(this, memoryDeliveryFailure(), Toast.LENGTH_LONG).show()
                }
            }
        } else if (selectedMemoryRequired) {
            if ((voice || textMode) && !selectedMemoryStarted) {
                selectedMemoryStarted = true
                val selection = selectedMemory
                selectedMemoryPending = selection != null && selection.enqueue { resolveSelected(it) != null } &&
                    peer?.sendSelectedMemory(selection.nonce) == true
                if (!selectedMemoryPending) {
                    selection?.close()
                    Toast.makeText(this, memoryDeliveryFailure(), Toast.LENGTH_LONG).show()
                }
            }
        } else if ((voice || textMode) && taskMemorySessionEnabled) {
            val actual = TaskMemoryAccess.handle(this)
            val state = actual?.store?.state()
            if (actual != null && actual.scope == taskMemoryHandle?.scope && state?.mode == TaskCardMode.ENABLED) {
                sendTaskCard(state.card)
            } else {
                revokeTaskCardCapture()
                Toast.makeText(this, R.string.task_card_failed, Toast.LENGTH_LONG).show()
            }
        } else if (readOriginalMemory && !taskMemoryConfigured) MemoryProbeResume.savedNote(this)?.let { sendMemoryProbe(it) }
        observe()
        Log.i("Auvlo", "Connected in ${SystemClock.elapsedRealtime()-start} ms")
    }

    internal fun setMicrophoneMuted(value: Boolean) {
        if (active === this) microphone?.mute(value)
    }

    private fun indicatorText(): String {
        val connection = if (sessionReady) R.string.connection_ready else R.string.connection_starting
        val mic = when (microphone?.indicator) {
            null -> if (dictating) R.string.text_dictating else R.string.mic_not_used
            SessionMicrophone.Indicator.OFF -> R.string.mic_off
            SessionMicrophone.Indicator.STARTING -> R.string.mic_starting
            SessionMicrophone.Indicator.ACTIVE -> R.string.mic_on
            SessionMicrophone.Indicator.MUTING -> R.string.mic_muting
            SessionMicrophone.Indicator.MUTED -> R.string.microphone_muted
        }
        val status = getString(R.string.live_session_status, getString(connection), getString(mic))
        return if (taskControlsLocked) status + " · " + getString(R.string.task_card_locked) else status
    }

    private fun sessionNotification(status: String): Notification {
        val stop = PendingIntent.getService(this, 0, Intent(this, javaClass).setAction("stop"),
            PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)
        val stopAction = Notification.Action.Builder(
            Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel),
            getString(R.string.stop_session), stop).build()
        return Notification.Builder(this, SESSION_NOTIFICATION_CHANNEL).setSmallIcon(R.drawable.notification_cursor)
            .setContentTitle(getString(R.string.session_active)).setContentText(status)
            .setStyle(Notification.BigTextStyle().bigText(status))
            .setContentIntent(open).addAction(stopAction).setOnlyAlertOnce(true).setOngoing(true).build()
    }

    private fun publishIndicators() {
        if (active !== this) return
        val indicators = indicatorText()
        if (indicators == lastIndicators) return
        lastIndicators = indicators
        MainActivity.update(indicators)
        runCatching {
            getSystemService(NotificationManager::class.java)!!.notify(
                SESSION_NOTIFICATION, sessionNotification(indicators))
        }.onFailure { Log.w("Auvlo", "Could not refresh session notification", it) }
    }

    private fun captureSize() = SkydiveVideo.captureSize(screen.width(), screen.height())

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (active !== this || !::screen.isInitialized) return
        val changed = displayConfiguration?.diff(newConfig) ?: 0
        displayConfiguration = Configuration(newConfig)
        if (changed and DISPLAY_CONFIGURATION != 0) beginDisplayTransition()
        else observe()
    }

    internal fun keyboardChanged() { textOverlay?.keyboardChanged() }

    private fun screenAvailable(): Boolean = power.isInteractive && !keyguard.isKeyguardLocked

    private fun displayBounds(): Rect =
        ax.getSystemService(WindowManager::class.java)!!.maximumWindowMetrics.bounds

    private fun refreshDisplayGeometry(bounds: Rect): Boolean {
        if (bounds.isEmpty) return false
        val rotation = displays.getDisplay(Display.DEFAULT_DISPLAY)?.rotation
        if (bounds == screen && rotation == displayRotation) return false
        // The gesture mapper shares this Rect.
        screen.set(bounds)
        displayRotation = rotation
        return true
    }

    internal fun projectionResized() {
        if (active === this) beginDisplayTransition()
    }

    private fun beginDisplayTransition() {
        if (!screenAvailable()) return end("Screen locked")
        val now = SystemClock.elapsedRealtime()
        if (!displayTransition.pending) displayTransitionStartedAt = now
        displayTransition.begin(now)
        val bounds = displayBounds()
        refreshDisplayGeometry(bounds)
        interruptInput()
        controls?.targetChanged(false)
        if (!bounds.isEmpty) peer?.resize(captureSize())
        main.removeCallbacks(settleDisplay)
        main.postDelayed(settleDisplay, DisplayTransition.STABLE_MS)
    }

    private fun finishDisplayTransition() {
        if (active !== this || !displayTransition.pending) return
        if (!screenAvailable()) return end("Screen locked")
        val currentPeer = peer
        if (currentPeer?.projectionStopped == true) return end("Screen sharing stopped")
        val now = SystemClock.elapsedRealtime()
        if (sessionReady && now - displayTransitionStartedAt >= DISPLAY_SETTLE_TIMEOUT_MS)
            return end("Screen did not stabilize")
        val bounds = displayBounds()
        if (refreshDisplayGeometry(bounds)) return beginDisplayTransition()
        // Configuration can change while the initial projection or resize is being applied.
        if (bounds.isEmpty || currentPeer?.projectionReady(captureSize()) != true) {
            main.postDelayed(settleDisplay, DisplayTransition.STABLE_MS)
            return
        }
        when (displayTransition.check(now, power.isInteractive,
            keyguard.isKeyguardLocked, currentPeer.projectionActive)) {
            DisplayTransition.State.STOP -> end("Screen locked or sharing stopped")
            DisplayTransition.State.WAIT -> main.postDelayed(settleDisplay, DisplayTransition.STABLE_MS)
            DisplayTransition.State.READY -> {
                textOverlay?.layout()
                keyboardChanged()
                if (active !== this || displayTransition.pending) return
                target = runCatching { ax.target() }.getOrNull()
                controls?.targetChanged(target != null)
                interruptInput()
            }
        }
    }

    fun observe() {
        if (active !== this || !::screen.isInitialized) return
        if (!screenAvailable()) return end("Screen locked")
        val bounds = displayBounds()
        if (refreshDisplayGeometry(bounds) || (bounds.isEmpty && !displayTransition.pending)) return beginDisplayTransition()
        if (displayTransition.pending) return
        val next = runCatching { ax.target() }.getOrNull()
        if (target == next) return
        controls?.targetChanged(next != null)
        target = next
        interruptInput()
    }

    fun interruptInput() {
        w = 0
        h = 0
        // The input callback and WebRTC encoder can run on different threads.
        frameEpoch = if (composing || target == null || displayTransition.pending) SkydiveFrameEpoch()
            else SkydiveFrameEpoch(++serial, System.nanoTime())
        gesture?.cancel()
        peer?.interrupt()
    }

    fun frame(epoch: Long, stamp: Long, width: Int, height: Int): Boolean {
        if (active !== this || epoch != generation || epoch < 0 ||
            peer?.projectionActive != true) return false
        // The encoder can still have a picture from the previous orientation queued.
        if ((width > height) != (screen.width() > screen.height())) return false
        if (w != 0 && (w != width || h != height)) {
            end("Video resolution changed")
            return false
        }
        w = width
        h = height
        if (stamp - secondStart >= 1000) {
            secondStart = stamp
            inSecond = 0
        }
        peak = maxOf(peak, ++inSecond)
        if (++count == 1) Log.i("Auvlo", "First picture ${w}x$h in ${SystemClock.elapsedRealtime()-start} ms")
        return true
    }

    private fun captureProbeAnnotation(text: String, shown: Boolean) {
        if (!supportsMemory || !shown || !sessionReady || (microphone == null && !textMode)) return
        if (taskMemoryConfigured) {
            if (!taskMemorySessionEnabled || TaskCardStore.parseAnnotation(text) == null) return
            runCatching {
                val handle = taskMemoryHandle ?: return@runCatching
                val saved = taskMemorySession.capture(text, shown, handle.store.state(),
                    SystemClock.elapsedRealtime()) { handle.store.saveAnnotation(it) }
                if (saved != null) Toast.makeText(this,
                    if (saved) R.string.task_card_saved else R.string.task_card_failed, Toast.LENGTH_LONG).show()
            }
            return
        }
        if (textMode || !isMemoryProbePackage || !readOriginalMemory || MemoryProbeNote.fromLabel(text) == null) return
        runCatching {
            val saved = memoryProbeCapture.capture(true, active === this, sessionReady, true, shown,
                MemoryProbeResume.writingEnabled(this), text) { MemoryProbeResume.saveLabel(this, it) }
            if (saved != null) Toast.makeText(this,
                if (saved) R.string.memory_probe_write_saved else R.string.memory_probe_storage_error,
                Toast.LENGTH_LONG).show()
        }
    }

    private fun captureAutomaticAnnotation(label: String, inputGeneration: Long): Boolean {
        val capture = automaticCapture ?: return false
        val scope = capture.request.scope
        fun current() = active === this && sessionReady && (microphone != null || textMode) &&
            automaticCapture === capture && inputGeneration == generation
        return capture.capture(label, current(), SystemClock.elapsedRealtime(), onSaved = { candidate ->
            val message = if (candidate is MultiNoteStore.AutomaticCandidate.TaskMutation) when (candidate.operation) {
                MultiNoteStore.TaskOperation.UPDATE -> R.string.memory_automatic_task_updated
                MultiNoteStore.TaskOperation.COMPLETE -> R.string.memory_automatic_task_completed
                MultiNoteStore.TaskOperation.ARCHIVE -> R.string.memory_automatic_task_archived
                MultiNoteStore.TaskOperation.COMPLETE_ARCHIVE -> R.string.memory_automatic_task_completed_archived
            } else R.string.memory_automatic_entry_saved
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        }) { version, candidate ->
            var result = MultiNoteStore.AutomaticSave(MultiNoteStore.AutomaticStatus.REJECTED, null)
            MultiNoteStore.withAuthorizedProbe(this, scope.account, MultiNoteStore.GENERAL) { store ->
                result = store.applyAutomaticCandidate(scope.account, scope.space, version, candidate, ::current)
                true
            }
            result
        }
    }

    fun dispatch(method: String, p: JSONObject, done: (Boolean) -> Unit) {
        if (active !== this) return done(false)
        if (method == "drag" && p.optString("phase") == "cancel") {
            gesture?.cancel(p.optLong("gesture_id", -1))
            return done(true)
        }
        if (composing || !taskMemorySession.mayDispatch(method)) return done(false)
        observe()
        val window = target ?: return done(false)
        if (active !== this || displayTransition.pending || peer?.projectionActive != true ||
            p.optLong("input_window", -1) != generation || generation < 0 || w == 0) return done(false)
        // Shortcuts and typing can start an action without moving the pointer.
        if (method == "press_key" || method == "type_text") {
            controls?.dismissGreeting()
            controls?.wakeCursor()
        }
        try {
            if (supportsMemory) routeAutomaticMemoryAnnotation(method, p, w, h) { text ->
                captureAutomaticAnnotation(text, p.optLong("input_window", -1))
            }?.let { return done(it) }
            when (method) {
                "skydive_label" -> {
                    val label = p.getString("text")
                    val shown = controls?.announce(label) == true
                    if (shown) textOverlay?.note(label)
                    captureProbeAnnotation(label, shown)
                    done(shown)
                }
                "skydive_ink" -> {
                    val shown = controls?.draw(p, w, h) == true
                    // Only completed text annotations, never pen marks, clears, or keyboard input.
                    if (!p.optBoolean("clear")) (p.opt("text") as? String)?.let {
                        if (shown) textOverlay?.note(it)
                        captureProbeAnnotation(it, shown)
                    }
                    done(shown)
                }
                "type_text" -> done(SkydiveEditor.apply(ax, window, p, p.getString("text")))
                "press_key" -> done(when (p.getString("key").lowercase()) {
                    "back","esc","escape","browser_back","browserback","alt+left" ->
                        ax.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                    "spotlight" -> {
                        val home = packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)
                        val pkg = home?.activityInfo?.packageName ?: return done(false)
                        ax.startActivity(Intent(Intent.ACTION_ALL_APPS).setPackage(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        true
                    }
                    else -> SkydiveEditor.apply(ax, window, p, null)
                })
                else -> gesture!!.apply(method, p, w, h, done)
            }
        } catch (_: Exception) { done(false) }
    }

    fun end(reason: String? = null, timedOut: Boolean = false, accessDenied: Boolean = false) {
        if (active !== this) return
        if (!accessDenied && sessionReady && textMode) preserveDraft()
        automaticCapture?.close()
        automaticCapture = null
        automaticMemory?.close()
        automaticMemory = null
        selectedMemory?.close()
        selectedMemory = null
        reviewedSelection = null
        current.value = null
        textOverlay?.close()
        textOverlay = null
        initialText = ""
        composing = false
        if (selectedMemoryPending) {
            selectedMemoryPending = false
            Toast.makeText(this, memoryDeliveryFailure(), Toast.LENGTH_LONG).show()
        }
        if (memoryProbePending) {
            memoryProbePending = false
            Toast.makeText(this, memoryDeliveryFailure(), Toast.LENGTH_LONG).show()
        }
        ax.clearBinding()
        frameEpoch = SkydiveFrameEpoch()
        displays.unregisterDisplayListener(displayListener)
        main.removeCallbacksAndMessages(null)
        gesture?.cancel()
        unregisterReceiver(locked)
        peer?.close()
        val pillShown = try {
            timedOut && reason != null && controls?.showEndPill(reason) == true
        } catch (e: RuntimeException) {
            Log.w("Auvlo", "Could not show timeout message", e)
            false
        }
        if (!pillShown) controls?.close()
        StartWidget.refresh(this)
        if (reason == null && count > 0) StartWidget.sessionCompleted(this)
        if (accessDenied) {
            MainActivity.skydiveDenied()
            // Only switch back if this session sent the user home and they are still there.
            if (navigation == SessionNavigation.HOME) runCatching {
                val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                val launcher = packageManager.resolveActivity(home, 0)?.activityInfo?.packageName
                if (launcher != null && ax.target()?.app == launcher) {
                    ax.startActivity(Intent(ax, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }.onFailure { Log.w("Auvlo", "Could not return to Auvlo") }
        } else MainActivity.update(reason.orEmpty())
        val message = reason ?: "Session ended"
        if (reason != null && !pillShown && !accessDenied) Toast.makeText(this, reason, Toast.LENGTH_SHORT).show()
        Log.i("Auvlo", "$message · $count usable frames · peak $peak in one second")
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        sessionStartRequests.finish(startRequestId)
        startRequestId = null
    }

    override fun onDestroy() {
        try {
            end()
        } finally {
            sessionStartRequests.finish(startRequestId)
            super.onDestroy()
        }
    }
}
