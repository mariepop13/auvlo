package io.github.mariepop13.auvlo

import android.Manifest
import android.animation.ValueAnimator
import android.app.AlertDialog
import android.app.NotificationManager
import android.app.StatusBarManager
import android.content.*
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.Icon
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.*
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.animation.DecelerateInterpolator
import android.widget.*
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.browser.auth.AuthTabIntent
import io.github.mariepop13.auvlo.SessionStartRequests.Source
import io.github.mariepop13.auvlo.SessionStartRequests.Step
import androidx.browser.customtabs.CustomTabsClient
import io.github.mariepop13.auvlo.art.*
import io.github.mariepop13.auvlo.skydive.DiscreetCursorIdle
import io.github.mariepop13.auvlo.skydive.ENTER_TO_SEND
import io.github.mariepop13.auvlo.skydive.ScreenshotPrivacy
import io.github.mariepop13.auvlo.skydive.SessionDuration
import androidx.core.content.edit
import io.github.mariepop13.auvlo.skydive.MemoryAvailability
import io.github.mariepop13.auvlo.skydive.MemoryProbeResume
import io.github.mariepop13.auvlo.skydive.TaskMemoryAccess
import io.github.mariepop13.auvlo.skydive.MultiNoteContextSelector
import io.github.mariepop13.auvlo.skydive.SelectedMemoryBroker
import io.github.mariepop13.auvlo.skydive.AutomaticMemoryBroker
import io.github.mariepop13.auvlo.skydive.MultiNoteStore
import io.github.mariepop13.auvlo.skydive.MultiNoteStore.Shortcut
import io.github.mariepop13.auvlo.skydive.SkydiveForeground
import io.github.mariepop13.auvlo.skydive.SkydiveWindows
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import java.net.UnknownHostException

open class MainActivity : ComponentActivity() {
    // Only the state-checked loopback request can authenticate the user.
    private val authTab = AuthTabIntent.registerActivityResultLauncher(this) { result ->
        if (result.resultCode == AuthTabIntent.RESULT_CANCELED) cancelCallback?.invoke()
    }
    private val notificationsPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ -> refresh() }
    private enum class Page { WELCOME, SIGN_IN, ACCESS, HOME, SETTINGS, DEVELOPER_OPTIONS }
    private val login by lazy { ChatLogin(applicationContext) }
    private val setup by lazy { getSharedPreferences("setup", MODE_PRIVATE) }
    private val live get() = SkydiveForeground.active != null
    private val connected get() = SkydiveWindows.instance != null
    private val controls by lazy { ComponentName(this, SkydiveWindows::class.java) }
    private val accessGuide = AccessGuide.current()
    // A service can still be enabled while Android is rebinding it after an update.
    private val controlsEnabled get() = connected || isServiceEnabled(contentResolver, controls)
    private val controlsWait = ControlsWait()
    private val main = Handler(Looper.getMainLooper())
    private val reconnectTimeout = Runnable { refresh() }
    private val back = OnBackInvokedCallback { goBack() }
    private lateinit var container: ScrollView
    private lateinit var pages: FrameLayout
    private val current get() = pages.getChildAt(pages.childCount - 1)
    private lateinit var page: Page
    private var unwrapped = false
    private var awaitingLogin = false
    private enum class AccessStep { INTRO, GUIDE, RETRY }
    private var accessStep = AccessStep.INTRO
    private var accessDenied = false
    private var widgetStart = false
    private var launchSource = Source.HOME
    private val isTileActivity get() = this is TileStartActivity
    private var offerWidget = false
    private var memoryUi: MemoryLibraryUi? = null
    private data class ReviewedMemoryStart(val memory: MemoryStart?, val deviceControls: Boolean,
        val account: String?, val policy: DeviceControls, val returnToCaller: Boolean)
    private var pendingText = false
    private var startRequest: SessionStartRequests.Request? = null
    private var microphoneRequest: ActivityResultLauncher<String>? = null
    private var projectionRequest: ActivityResultLauncher<Intent>? = null
    private val startExpired = Runnable {
        if (startRequest != null) {
            pendingStart = false
            message = getString(R.string.session_start_again)
            dialog?.dismiss()
            if (isTileActivity) {
                Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                finishTile()
            } else refresh()
        }
    }
    private val dictationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) Toast.makeText(this, R.string.text_permission, Toast.LENGTH_SHORT).show()
    }
    private var pendingMemoryStart: ReviewedMemoryStart? = null
    private var pendingStart = false
        set(value) {
            field = value
            if (!value) {
                sessionStartRequests.cancel(startRequest?.id)
                startRequest = null
                main.removeCallbacks(startExpired)
                main.removeCallbacks(reconnectTimeout)
                controlsWait.deadline = 0L
                val microphone = microphoneRequest
                val projection = projectionRequest
                microphoneRequest = null
                projectionRequest = null
                if (microphone != null || projection != null) main.post {
                    // AndroidX removes a completed launch after returning from its callback.
                    microphone?.unregister()
                    projection?.unregister()
                }
                pendingMemoryStart = null
                pendingText = false
            }
        }
    private var popup: PopupMenu? = null
    private var dialog: AlertDialog? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        container = ScrollView(this).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            setOnApplyWindowInsetsListener { v, insets ->
                val safe = insets.getInsets(WindowInsets.Type.systemBars() or
                    WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                v.applyPageInsets(windowManager.currentWindowMetrics.bounds.width(), safe,
                    limitWidth = !::page.isInitialized || page != Page.HOME)
                insets
            }
        }
        pages = FrameLayout(this)
        container.addView(pages, MATCH_PARENT, MATCH_PARENT)
        setContentView(container)
        unwrapped = state?.getBoolean("unwrapped") == true
        awaitingLogin = state?.getBoolean("awaitingLogin") ?: signing
        accessStep = state?.getString("accessStep")?.let(AccessStep::valueOf) ?: AccessStep.INTRO
        if (state?.getBoolean("startInterrupted") == true) message = getString(R.string.session_start_again)
        accessDenied = state?.getBoolean("accessDenied") == true
        widgetStart = state == null && isShortcutStart(intent)
        val saved = state?.getString("page")?.let(Page::valueOf)
        show(when {
            live -> Page.HOME
            saved != null -> saved
            !setup.getBoolean("welcomed", false) -> Page.WELCOME
            !login.signedIn -> Page.SIGN_IN
            !setup.getBoolean("finished", false) -> Page.ACCESS
            else -> Page.HOME
        })
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putString("page", page.name)
        out.putBoolean("unwrapped", (current as? WelcomeView)?.unwrapped ?: unwrapped)
        out.putBoolean("awaitingLogin", awaitingLogin)
        out.putString("accessStep", accessStep.name)
        out.putBoolean("accessDenied", accessDenied)
        // A recreated activity cannot reuse an outstanding permission result.
        out.putBoolean("startInterrupted", startRequest != null)
    }

    private fun show(next: Page, rebuild: Boolean = false) {
        if (next == Page.DEVELOPER_OPTIONS && !MemoryProbeResume.eligible(this)) return show(Page.SETTINGS)
        if (::page.isInitialized && page == next && !rebuild) return
        offerWidget = false
        page = next
        container.setBackgroundColor(if (next == Page.HOME) getColor(R.color.auvlo_home_background) else Color.BLACK)
        container.requestApplyInsets()
        val intro = (current as? WelcomeView)?.takeIf {
            next == Page.SIGN_IN && it.width > 0 && ValueAnimator.areAnimatorsEnabled()
        }
        if (intro == null) pages.removeAllViews()
        val screen = when (next) {
            Page.WELCOME -> WelcomeView(this, unwrapped) {
                unwrapped = true
                setup.edit().putBoolean("welcomed", true).apply()
                show(Page.SIGN_IN)
            }
            Page.SIGN_IN -> SetupView(this, false, ::goBack, ::signIn, {},
                localImage = if (localImageEnabled()) ::openLocalImage else null)
            Page.ACCESS -> SetupView(this, true, ::goBack, ::enableAccess, ::skip)
            Page.HOME -> HomeView(this, {
                if (live) SkydiveForeground.active?.end() else startVoiceFromHome()
            }, ::options,
                openMemory = if (MemoryAvailability.supported(this)) ::openMemoryLibrary else null,
                openSettings = if (MemoryAvailability.supported(this)) ::openSettings else null)
            Page.SETTINGS, Page.DEVELOPER_OPTIONS -> settingsPage(next)
        }
        pages.addView(screen, MATCH_PARENT, MATCH_PARENT)
        if (intro != null) {
            // Cover the greeting in place. Auvie stays at the final pose until the new page passes.
            intro.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            screen.setBackgroundColor(Color.BLACK)
            screen.translationX = intro.width.toFloat()
            screen.animate().translationX(0f).setDuration(300).setInterpolator(DecelerateInterpolator())
                .withEndAction { pages.removeView(intro) }.start()
        }
        container.scrollTo(0, 0)
        onBackInvokedDispatcher.unregisterOnBackInvokedCallback(back)
        if (next == Page.SIGN_IN || next == Page.ACCESS || next.isSettingsPage())
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, back)
        refresh()
    }

    private fun goBack() {
        when (page) {
            Page.SETTINGS -> show(Page.HOME)
            Page.DEVELOPER_OPTIONS -> show(Page.SETTINGS)
            Page.SIGN_IN -> { unwrapped = true; show(Page.WELCOME) }
            Page.ACCESS -> {
                if (accessStep != AccessStep.INTRO && controlsEnabled) return finishSetup()
                when (accessStep) {
                    AccessStep.RETRY -> showAccessGuide()
                    AccessStep.GUIDE -> {
                        accessStep = AccessStep.INTRO
                        show(Page.ACCESS, rebuild = true)
                    }
                    AccessStep.INTRO -> if (pendingStart) skip() else show(Page.SIGN_IN)
                }
            }
            else -> Unit
        }
    }

    private fun refresh() {
        if (page.isSettingsPage() && !canUseMemoryNavigation()) return show(Page.HOME)
        if (page == Page.HOME && denialPending && !live) {
            denialPending = false
            accessDenied = true
            widgetStart = false
            pendingStart = false
            controlsWait.deadline = 0L
            awaitingLogin = false
            signInError = null
            offerWidget = false
        }
        if (page == Page.SIGN_IN && awaitingLogin && login.signedIn) {
            awaitingLogin = false
            return show(Page.ACCESS)
        }
        if ((page == Page.ACCESS || page == Page.HOME) && !login.signedIn && !live) {
            pendingStart = false
            controlsWait.deadline = 0L
            return show(Page.SIGN_IN)
        }
        if (page == Page.ACCESS && (accessStep != AccessStep.INTRO || pendingStart) && controlsEnabled) return finishSetup()
        when (val view = current) {
            is SetupView -> if (page == Page.SIGN_IN) {
                val title = "I'm powered by ChatGPT"
                if (finishingLogin) view.show(title, getString(R.string.sharing_notice), "Finishing sign-in…", busy = true)
                else if (signing) view.show(title, "Finish sign-in in your browser, then return here.",
                    if (browserUrl == null) "Opening sign-in…" else "Continue sign-in", busy = browserUrl == null)
                else view.show(title,
                    signInError ?: getString(R.string.sharing_notice),
                    if (login.signedIn) "Continue" else "Sign in with ChatGPT")
            } else {
                val title = "I can use any app you ask me to"
                val controls = getString(R.string.controls_name)
                if (controlsEnabled) view.show(title, "You can turn off $controls in Accessibility at any time.", "Continue")
                else if (accessStep != AccessStep.INTRO)
                    view.showAccessHelp(accessStep == AccessStep.RETRY, ::openAppInfo, ::showAccessGuide, accessGuide)
                else view.show(title, getString(R.string.enable_controls, controls),
                    "Enable app access", canSkip = true)
            }
            is HomeView -> {
                if ((accessDenied || awaitingLogin) && !live) {
                    if (signing || (accessDenied && (!awaitingLogin || signInError != null))) {
                        return view.showAccount(signing, finishingLogin, browserUrl != null, signInError, ::signIn)
                    }
                    message = signInError.orEmpty()
                    awaitingLogin = false
                    accessDenied = false
                }
                if (controlsWait.deadline != 0L && visible.value === this) {
                    main.removeCallbacks(reconnectTimeout)
                    when (controlsWait.advance(SystemClock.uptimeMillis(), connected, controlsEnabled)) {
                        ControlsWait.Result.ENABLE -> return show(Page.ACCESS)
                        ControlsWait.Result.WAIT -> main.postAtTime(reconnectTimeout, controlsWait.deadline)
                        ControlsWait.Result.READY -> requestVoicePermissions()
                        ControlsWait.Result.TIMEOUT -> {
                            pendingStart = false
                            message = getString(R.string.controls_timeout, getString(R.string.controls_name))
                        }
                        ControlsWait.Result.IDLE -> Unit
                    }
                }
                if (!widgetStart && !live && !pendingStart && message.isEmpty() && visible.value === this) {
                    offerWidget = offerWidget || StartWidget.takeOffer(this, setup)
                }
                val status = if (controlsWait.deadline != 0L) {
                    getString(R.string.controls_wait, getString(R.string.controls_name))
                } else message
                view.show(live, pendingStart, status, if (offerWidget) ::addWidget else null,
                    showNavigation = canUseMemoryNavigation())
            }
        }
    }

    private fun openSignIn(uri: Uri): Boolean {
        val browser = CustomTabsClient.getPackageName(this, null)
        if (browser != null && CustomTabsClient.isAuthTabSupported(this, browser)) {
            val tab = AuthTabIntent.Builder().build()
            tab.intent.setPackage(browser)
            try {
                tab.launch(authTab, uri, ChatLogin.RETURN_SCHEME)
                return true
            } catch (_: ActivityNotFoundException) {
                // The browser may have changed since the capability check.
            }
        }
        startActivity(Intent(Intent.ACTION_VIEW, uri))
        return false
    }

    private fun signIn() {
        val switching = page == Page.HOME
        if (!switching && login.signedIn) return show(Page.ACCESS)
        awaitingLogin = true
        if (signing) {
            try {
                browserUrl?.let { openSignIn(it) }
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(this, "A web browser is required.", Toast.LENGTH_LONG).show()
            }
            return
        }
        // Consent is local to the current sign-in; never carry it into a new login.
        if (MemoryAvailability.supported(this) && !eraseLocalMemoryForAccountChange()) {
            awaitingLogin = false
            Toast.makeText(this, R.string.memory_library_wipe_error, Toast.LENGTH_LONG).show()
            return
        }
        signing = true
        signInError = null
        refresh()
        val auth = login
        val app = applicationContext
        val service = Intent(app, SignInService::class.java)
        fun finishCallback() {
            if (cancelCallback == null) return
            cancelCallback = null
            browserUrl = null
            app.stopService(service)
        }
        loginScope.launch {
            val failure = runCatching {
                auth.login(switching = switching, openBrowser = { uri, cancel ->
                    withContext(Dispatchers.Main) {
                        val activity = awaitActivity()
                        activity.startForegroundService(service)
                        cancelCallback = cancel
                        browserUrl = uri
                        activity.openSignIn(uri)
                    }
                }, awaitReturn = {
                    withContext(Dispatchers.Main) {
                        finishCallback()
                        finishingLogin = true
                        visible.value?.refresh()
                        awaitActivity()
                        Unit
                    }
                })
            }.exceptionOrNull()
            withContext(Dispatchers.Main) {
                finishCallback()
                signing = false
                finishingLogin = false
                signInError = when (failure) {
                    null -> null
                    is ActivityNotFoundException -> "A web browser is required."
                    is ChatLogin.Denied -> "Sign-in didn’t complete. Try again."
                    is UnknownHostException -> "Couldn’t reach OpenAI. Check your connection and try again."
                    is TimeoutCancellationException, is java.net.SocketTimeoutException -> "Sign-in timed out. Try again."
                    is ChatLogin.ExchangeFailed -> "OpenAI couldn’t complete sign-in (HTTP ${failure.status}). Try again."
                    else -> "Sign-in didn’t finish. Check your browser and try again."
                }
                if (failure != null) android.util.Log.w("Auvlo", "Sign-in failed: " + failure.javaClass.simpleName)
                visible.value?.refresh()
            }
        }
    }

    private fun showAccessGuide() {
        accessStep = AccessStep.GUIDE
        refresh()
    }

    private fun openAppInfo() {
        try {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
            accessStep = AccessStep.RETRY
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, getString(R.string.app_info_hint, getString(R.string.app_name)), Toast.LENGTH_LONG).show()
        }
    }

    private fun enableAccess() {
        if (controlsEnabled) return finishSetup()
        try {
            // Stock Settings scrolls to and highlights this preference. Other Settings apps can ignore it.
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                .putExtra(":settings:fragment_args_key", controls.flattenToString()))
            accessStep = AccessStep.GUIDE
            val hint = if (accessGuide == AccessGuide.ANDROID) R.string.controls_hint else R.string.galaxy_hint
            Toast.makeText(this, getString(hint, getString(R.string.controls_name), getString(R.string.app_name)),
                Toast.LENGTH_LONG).show()
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, "Open Accessibility in Android Settings.", Toast.LENGTH_LONG).show()
        }
    }

    private fun skip() {
        pendingStart = false
        finishSetup()
    }

    private fun finishSetup() {
        accessStep = AccessStep.INTRO
        setup.edit().putBoolean("finished", true).apply()
        val interrupted = startRequest != null
        pendingStart = false
        if (interrupted) message = getString(R.string.session_start_again)
        show(Page.HOME)
    }

    private fun addWidget() {
        offerWidget = false
        refresh()
        if (!StartWidget.requestPin(this, setup)) {
            val instructions = getString(R.string.manual_widget, getString(R.string.app_name), getString(R.string.widget_name))
            dialog = AlertDialog.Builder(this).setTitle(R.string.add_widget).setMessage(instructions)
                .setPositiveButton(android.R.string.ok, null).show()
        }
    }

    private fun addTile() {
        val appName = getString(R.string.app_name)
        val manager = getSystemService(StatusBarManager::class.java)
        if (manager == null) {
            Toast.makeText(this, getString(R.string.manual_tile, appName), Toast.LENGTH_LONG).show()
            return
        }
        manager.requestAddTileService(
            ComponentName(this, StartTile::class.java),
            appName,
            Icon.createWithResource(this, R.drawable.notification_cursor),
            mainExecutor
        ) { result ->
            when (result) {
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED,
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED -> Unit
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED ->
                    Toast.makeText(this, getString(R.string.tile_already_added, appName), Toast.LENGTH_SHORT).show()
                else -> Toast.makeText(this, getString(R.string.manual_tile, appName), Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun sessionNotificationsAvailable(): Boolean {
        val manager = getSystemService(NotificationManager::class.java) ?: return false
        return manager.areNotificationsEnabled() &&
            manager.getNotificationChannel(SkydiveForeground.SESSION_NOTIFICATION_CHANNEL)?.importance !=
                NotificationManager.IMPORTANCE_NONE
    }

    private fun enableSessionNotifications() {
        val allowed = checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        val asked = setup.getBoolean("session_notifications_asked", false)
        if (!allowed && (!asked || shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS))) {
            setup.edit().putBoolean("session_notifications_asked", true).apply()
            notificationsPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
        }
    }

    private fun addMemoryProbeResumeOption(options: PopupMenu) {
        addMemoryProbeActions { label, run ->
            options.menu.add(label).setOnMenuItemClickListener { run(); true }
        }
    }

    private fun addMemoryProbeActions(
        canUse: () -> Boolean = { true },
        afterChange: () -> Unit = {},
        add: (Int, () -> Unit) -> Unit,
    ) {
        if (!MemoryProbeResume.eligible(this)) return
        val enabled = MemoryProbeResume.enabled(this)
        fun change(value: Boolean, writing: Boolean) {
            if (!canUse()) return
            val saved = if (writing) MemoryProbeResume.setWriting(this, value)
                else MemoryProbeResume.setEnabled(this, value)
            val resultMessage = if (!saved) R.string.memory_probe_storage_error
                else if (writing) {
                    if (value) R.string.memory_probe_write_enabled else R.string.memory_probe_write_disabled
                } else if (value) R.string.memory_probe_auto_enabled else R.string.memory_probe_auto_disabled
            Toast.makeText(this, resultMessage, Toast.LENGTH_LONG).show()
            if (saved) afterChange()
        }
        fun action(current: Boolean, enable: Int, disable: Int, consent: Int, writing: Boolean) {
            add(if (current) disable else enable) {
                if (!canUse()) return@add
                if (current) change(false, writing)
                else AlertDialog.Builder(this).setTitle(enable).setMessage(consent)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(enable) { _, _ -> change(true, writing) }.show()
            }
        }
        action(enabled, R.string.memory_probe_auto_enable, R.string.memory_probe_auto_disable,
            R.string.memory_probe_auto_consent, false)
        if (enabled) action(MemoryProbeResume.writingEnabled(this),
            R.string.memory_probe_write_enable, R.string.memory_probe_write_disable,
            R.string.memory_probe_write_consent, true)
    }

    private fun addTaskMemoryOptions(options: PopupMenu, session: SkydiveForeground?) {
        if (!MemoryAvailability.supported(this)) return
        val handle = TaskMemoryAccess.handle(this)
        if (handle == null) {
            if (session == null) options.menu.add(R.string.task_card_scope_missing).isEnabled = false
            return
        }
        if (handle.store.state() == null && session?.taskMemorySessionEnabled != true) {
            addMemoryProbeResumeOption(options)
        }
        TaskCardUi.addActions(this, handle.store, session != null,
            onInvalidate = { SkydiveForeground.active?.revokeTaskCardCapture() },
            beforeEnable = ::eraseMemoryFixtureIfAvailable,
            canUse = { SkydiveForeground.active === session && TaskMemoryAccess.handle(this)?.scope == handle.scope },
        ) { label, run ->
            options.menu.add(label).setOnMenuItemClickListener { run(); true }
        }
        if (session?.canUnlockTaskControls == true) {
            options.menu.add(R.string.task_card_unlock).apply {
                isEnabled = session.canUnlockTaskControls
                setOnMenuItemClickListener {
                    AlertDialog.Builder(this@MainActivity).setTitle(R.string.task_card_unlock)
                        .setMessage(R.string.task_card_unlock_message)
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(R.string.task_card_unlock) { _, _ -> session.unlockTaskControls() }
                        .show()
                    true
                }
            }
        }
    }

    private fun localImageEnabled() = MemoryAvailability.devBuild(this) && android.os.Process.is64Bit()

    private fun openLocalImage() {
        startActivity(Intent().setClassName(this, "io.github.mariepop13.auvlo.localimage.LocalImageActivity"))
    }

    private fun replaySetup() {
        unwrapped = false
        show(Page.WELCOME)
    }

    private fun options(anchor: View) {
        if (pendingStart || signing || popup != null) return
        val options = PopupMenu(this, anchor, Gravity.END, 0, R.style.InstantPopupMenu)
        val session = SkydiveForeground.active
        if (session != null) {
            val current = session.muted
            if (current == null && !MemoryAvailability.supported(this)) return
            if (current != null) {
                options.menu.add(if (current) R.string.unmute_microphone else R.string.mute_microphone).setOnMenuItemClickListener {
                    if (SkydiveForeground.active === session) session.setMicrophoneMuted(!current)
                    true
                }
            }
            if (session.canSendMemoryProbe) {
                options.menu.add(R.string.memory_probe_send).setOnMenuItemClickListener {
                    AlertDialog.Builder(this).setTitle(R.string.memory_probe_send)
                        .setMessage(R.string.memory_probe_confirmation)
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(R.string.memory_probe_send) { _, _ -> session.sendMemoryProbe() }
                        .show()
                    true
                }
            }
            addTaskMemoryOptions(options, session)
            options.setOnDismissListener { popup = null }
            popup = options
            return options.show()
        }
        if (localImageEnabled()) options.menu.add(R.string.local_image_title).setOnMenuItemClickListener {
            openLocalImage()
            true
        }
        addTaskMemoryOptions(options, null)
        if (!MemoryAvailability.supported(this)) options.menu.add(R.string.discreet_cursor).apply {
            isCheckable = true
            isChecked = setup.getBoolean(DiscreetCursorIdle.PREF_KEY, false)
            setOnMenuItemClickListener {
                it.isChecked = !it.isChecked
                setup.edit().putBoolean(DiscreetCursorIdle.PREF_KEY, it.isChecked).apply()
                true
            }
        }
        if (!sessionNotificationsAvailable()) {
            options.menu.add(R.string.enable_session_notifications).setOnMenuItemClickListener {
                enableSessionNotifications()
                true
            }
        }
        options.menu.add(R.string.add_widget).setOnMenuItemClickListener {
            addWidget()
            true
        }
        options.menu.add(R.string.add_tile).setOnMenuItemClickListener {
            addTile()
            true
        }
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            options.menu.add(R.string.replay_setup).setOnMenuItemClickListener {
                replaySetup()
                true
            }
        }
        if (!accessDenied) options.menu.add(R.string.switch_account).setOnMenuItemClickListener {
            if (MemoryAvailability.supported(this)) confirmMemoryAccountSwitch(Page.HOME) else signIn()
            true
        }
        options.menu.add(R.string.sign_out).setOnMenuItemClickListener {
            signOutFromHome()
            true
        }
        options.setOnDismissListener { popup = null }
        popup = options
        options.show()
    }

    private fun signOutFromHome() {
        if (MemoryAvailability.supported(this) && !eraseLocalMemoryForAccountChange()) {
            Toast.makeText(this, R.string.memory_library_wipe_error, Toast.LENGTH_LONG).show()
            return
        }
        accessDenied = false
        awaitingLogin = false
        login.signOut()
        setup.edit().remove("finished").apply()
        message = ""
        show(Page.SIGN_IN)
    }

    private fun canUseMemoryNavigation(): Boolean =
        MemoryAvailability.supported(this) && login.signedIn && !accessDenied && !awaitingLogin &&
            !live && !pendingStart && !signing

    private fun openMemoryLibrary() {
        launchSource = Source.HOME
        openMemoryFlow(start = false)
    }

    private fun openMemoryFlow(start: Boolean, allowVoiceFallback: Boolean = true, returnToCaller: Boolean = false) {
        if (!canUseMemoryLibrary()) return
        if (MultiNoteStore.forProbe(this, MultiNoteStore.GENERAL) == null) {
            if (start && allowVoiceFallback) startVoice(returnToCaller = returnToCaller)
            else Toast.makeText(this, R.string.task_card_scope_missing, Toast.LENGTH_LONG).show()
            return
        }
        memoryUi?.dismiss()
        val ui = MemoryLibraryUi(this, ::canUseMemoryLibrary,
            textStart = { choice ->
                if (canUseMemoryLibrary()) beginSession(choice, textMode = true, returnToCaller = returnToCaller)
            },
            allowDictation = { dictationPermission.launch(Manifest.permission.RECORD_AUDIO) },
            launch = { choice ->
                if (canUseMemoryLibrary()) startVoice(choice, returnToCaller = returnToCaller)
            })
        memoryUi = ui
        if (start) ui.showStart() else ui.show()
    }

    private fun addLibrarySessionMemory(add: (Int, () -> Unit) -> Unit, afterChange: () -> Unit) {
        if (page != Page.SETTINGS || !canUseMemoryNavigation()) return
        val task = TaskMemoryAccess.handle(this) ?: return
        val originalScope = task.scope
        TaskCardUi.addActions(this, task.store, active = false,
            onInvalidate = { SkydiveForeground.active?.revokeTaskCardCapture() },
            beforeEnable = ::eraseMemoryFixtureIfAvailable,
            canUse = { page == Page.SETTINGS && canUseMemoryNavigation() && TaskMemoryAccess.handle(this)?.scope == originalScope },
            afterChange = afterChange, add = add)
    }

    private fun confirmMemoryAccountSwitch(source: Page) {
        fun allowed() = page == source && when (source) {
            Page.SETTINGS -> canUseMemoryNavigation()
            Page.HOME -> MemoryAvailability.supported(this) && login.signedIn && !accessDenied &&
                !awaitingLogin && !live && !pendingStart && !signing
            else -> false
        }
        if (!allowed()) return
        val scope = login.taskMemoryScope()
        AlertDialog.Builder(this).setTitle(R.string.switch_account)
            .setMessage(R.string.memory_nav_switch_warning)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.memory_nav_switch_confirm) { _, _ ->
                if (allowed() && login.taskMemoryScope() == scope) {
                    show(Page.HOME)
                    if (page == Page.HOME) signIn()
                }
            }.show().getButton(AlertDialog.BUTTON_POSITIVE).filterTouchesWhenObscured = true
    }

    private var quickAccessExpanded = false

    private fun openSettings() {
        if (page == Page.HOME && canUseMemoryNavigation()) show(Page.SETTINGS)
    }

    private fun Page.isSettingsPage() = this == Page.SETTINGS || this == Page.DEVELOPER_OPTIONS

    private fun settingsPage(destination: Page) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        val developer = destination == Page.DEVELOPER_OPTIONS
        val base = 0xff11161c.toInt()
        val ink = 0xfff2f5f7.toInt()
        val secondary = 0xffaab6c1.toInt()
        val accent = 0xff62dbeb.toInt()
        val outline = 0xff2a343e.toInt()
        val danger = 0xfff6aba5.toInt()
        val canUse = { page == destination && canUseMemoryNavigation() }
        setBackgroundColor(base)
        val body = this@MainActivity.settingsBody()
        fun ripple() = android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(0x2662dbeb),
            android.graphics.drawable.StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused),
                    android.graphics.drawable.ColorDrawable(0xff182029.toInt()))
                addState(intArrayOf(), android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
            },
            android.graphics.drawable.ColorDrawable(Color.WHITE),
        )
        fun glyph(id: Int, tint: Int = secondary) = getDrawable(id)?.mutate()?.apply {
            setTint(tint)
            setBounds(0, 0, dp(20), dp(20))
        }
        fun caption(label: Int) {
            body.addView(TextView(this@MainActivity).apply {
                setText(label)
                textSize = 13f
                setTextColor(secondary)
                isAccessibilityHeading = true
                typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, 500, false)
                setPadding(dp(4), dp(12), dp(4), dp(2))
            }, MATCH_PARENT, WRAP_CONTENT)
        }
        fun note(label: Int, parent: LinearLayout = body): TextView {
            val detail = TextView(this@MainActivity).apply {
                setText(label)
                textSize = 13f
                setTextColor(secondary)
                setPadding(dp(4), 0, dp(4), dp(4))
            }
            parent.addView(detail, MATCH_PARENT, WRAP_CONTENT)
            return detail
        }
        fun row(label: Int, icon: Int, navigates: Boolean = false, destructive: Boolean = false,
            parent: LinearLayout = body, action: () -> Unit) {
            parent.addView(Button(this@MainActivity).apply {
                setText(label)
                textSize = 16f
                typeface = android.graphics.Typeface.DEFAULT
                isAllCaps = false
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                setTextColor(if (destructive) danger else ink)
                setPadding(dp(4), dp(5), dp(4), dp(5))
                minHeight = dp(48)
                minimumHeight = dp(48)
                stateListAnimator = null
                background = ripple()
                compoundDrawablePadding = dp(12)
                setCompoundDrawablesRelative(glyph(icon, if (destructive) danger else secondary), null,
                    if (navigates) glyph(R.drawable.ic_preview_settings_next) else null, null)
                filterTouchesWhenObscured = true
                setOnClickListener { if (canUse()) action() }
            }, MATCH_PARENT, WRAP_CONTENT)
        }
        addView(LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56)
            setPadding(dp(4), 0, dp(8), 0)
            addView(ImageButton(this@MainActivity).apply {
                setImageResource(R.drawable.ic_memory_library_back)
                setColorFilter(ink)
                background = ripple()
                contentDescription = getString(if (developer) R.string.memory_nav_back_to_settings
                    else R.string.memory_nav_home)
                filterTouchesWhenObscured = true
                setOnClickListener { if (canUse()) goBack() }
            }, LinearLayout.LayoutParams(dp(48), dp(48)))
            addView(TextView(this@MainActivity).apply {
                setText(if (developer) R.string.memory_nav_developer else R.string.memory_nav_settings)
                textSize = 22f
                typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, 600, false)
                setTextColor(ink)
                isAccessibilityHeading = true
                setPadding(dp(4), dp(4), 0, dp(4))
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        }, MATCH_PARENT, WRAP_CONTENT)
        addView(View(this@MainActivity).apply { setBackgroundColor(outline) }, MATCH_PARENT, dp(1))
        addView(body, MATCH_PARENT, WRAP_CONTENT)

        if (developer) {
            val task = TaskMemoryAccess.handle(this@MainActivity)
            val sameScope = {
                canUse() && task != null && TaskMemoryAccess.handle(this@MainActivity)?.scope == task.scope
            }
            fun refreshRows() {
                if (!canUse()) return
                val scrollY = container.scrollY
                show(destination, rebuild = true)
                container.post { if (canUse()) container.scrollTo(0, scrollY) }
            }
            if (task != null && task.store.state() == null) {
                caption(R.string.memory_nav_experiments)
                addMemoryProbeActions(canUse = sameScope, afterChange = ::refreshRows) { label, run ->
                    row(label, R.drawable.ic_preview_settings_developer) { run() }
                }
            }
            caption(R.string.memory_nav_setup)
            row(R.string.replay_setup, R.drawable.ic_preview_settings_replay, navigates = true, action = ::replaySetup)
        } else {
            caption(R.string.memory_nav_session)
            fun addToggle(title: Int, icon: Int, key: String, default: Boolean) {
                val toggle = this@MainActivity.sessionSwitch(secondary, title, icon).apply {
                    setTextColor(ink)
                    val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
                    thumbTintList = android.content.res.ColorStateList(states, intArrayOf(accent, secondary))
                    trackTintList = android.content.res.ColorStateList(states,
                        intArrayOf(0xff267781.toInt(), outline))
                    background = ripple()
                    isChecked = setup.getBoolean(key, default)
                    setOnCheckedChangeListener { _, checked ->
                        if (canUse()) setup.edit { putBoolean(key, checked) }
                    }
                }
                body.addView(toggle, MATCH_PARENT, WRAP_CONTENT)
            }
            addToggle(R.string.discreet_cursor, R.drawable.ic_preview_settings_cursor, DiscreetCursorIdle.PREF_KEY, false)
            addToggle(R.string.enter_to_send, R.drawable.ic_text_send, ENTER_TO_SEND, true)
            row(R.string.controls_title, R.drawable.ic_preview_settings_cursor, navigates = true) {
                chooseDeviceControls()
            }
            note(DeviceControls.read(this@MainActivity, login.taskMemoryScope()).label)
            val minutes = SessionDuration.normalize(setup.getInt(SessionDuration.KEY, 10))
            val durations = SessionDuration.options.map { getString(R.string.duration_minutes, it) }
            row(R.string.duration_title, R.drawable.ic_preview_settings_tile, navigates = true) {
                dialog = AlertDialog.Builder(this@MainActivity).setTitle(R.string.duration_title)
                    .setSingleChoiceItems(durations.toTypedArray(), SessionDuration.options.indexOf(minutes)) { picker, index ->
                        picker.dismiss()
                        if (canUse()) {
                            setup.edit { putInt(SessionDuration.KEY, SessionDuration.options[index]) }
                            show(Page.SETTINGS, rebuild = true)
                        }
                    }.setNegativeButton(android.R.string.cancel, null).show().apply {
                        listView.filterTouchesWhenObscured = true
                    }
            }
            note(R.string.duration_help).text = getString(R.string.duration_help, minutes)
            row(R.string.screenshot_privacy_title, R.drawable.ic_memory_settings, navigates = true) {
                chooseScreenshotPrivacy()
            }
            note(ScreenshotPrivacy.read(setup).label())
            note(R.string.screenshot_privacy_scope)
            fun shortcutLabel() = when (shortcutState()?.shortcut) {
                Shortcut.MEMORY_ONLY, Shortcut.MEMORY_AND_CONTROLS -> R.string.shortcut_memory
                Shortcut.REVIEW -> R.string.shortcut_review
                else -> R.string.shortcut_default
            }
            var shortcutSummary: TextView? = null
            body.addSettingsSection(R.string.memory_library_settings) { panel ->
                val memory = MemoryLibraryUi(this@MainActivity,
                    canUse = { canUse() && panel.isAttachedToWindow && panel.isShown },
                    sessionActions = ::addLibrarySessionMemory, launch = {})
                memory.renderSettings(panel) { shortcutSummary?.setText(shortcutLabel()) }
            }
            body.addSettingsSection(R.string.memory_nav_quick_access, initiallyOpen = quickAccessExpanded, onToggle = { expanded ->
                quickAccessExpanded = expanded
                if (!expanded) shortcutSummary = null
            }) { panel ->
                row(R.string.shortcut_mode, R.drawable.ic_preview_settings_tile, navigates = true, parent = panel) {
                    chooseShortcutMode()
                }
                note(shortcutMode(true).label, panel)
                row(R.string.shortcut_title, R.drawable.ic_preview_settings_tile, navigates = true, parent = panel) {
                    chooseShortcut()
                }
                shortcutSummary = note(shortcutLabel(), panel)
                row(R.string.memory_nav_add_widget, R.drawable.ic_preview_settings_widget, parent = panel) { addWidget() }
                row(R.string.memory_nav_add_tile, R.drawable.ic_preview_settings_tile, parent = panel) { addTile() }
            }
            caption(R.string.memory_nav_notifications)
            row(R.string.memory_nav_notification_settings, R.drawable.ic_preview_settings_bell,
                navigates = true) { enableSessionNotifications() }
            caption(R.string.memory_nav_account)
            row(R.string.switch_account, R.drawable.ic_preview_settings_account, navigates = true) {
                confirmMemoryAccountSwitch(Page.SETTINGS)
            }
            if (MemoryProbeResume.eligible(this@MainActivity)) {
                caption(R.string.memory_nav_advanced)
                row(R.string.memory_nav_developer, R.drawable.ic_preview_settings_developer, navigates = true) {
                    show(Page.DEVELOPER_OPTIONS)
                }
            }
            if (MemoryAvailability.devBuild(this@MainActivity)) {
                caption(R.string.memory_nav_advanced)
                if (localImageEnabled()) {
                    row(R.string.local_image_title, R.drawable.ic_memory_settings, navigates = true,
                        action = ::openLocalImage)
                }
                row(R.string.replay_setup, R.drawable.ic_preview_settings_replay, navigates = true,
                    action = ::replaySetup)
            }
            caption(R.string.memory_nav_sign_out_category)
            row(R.string.sign_out, R.drawable.ic_preview_settings_exit, destructive = true) {
                AlertDialog.Builder(this@MainActivity).setTitle(R.string.sign_out)
                    .setMessage(R.string.memory_nav_sign_out_warning)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.sign_out) { _, _ ->
                        if (canUse()) signOutFromHome()
                    }.show()
            }
            note(R.string.memory_nav_sign_out_warning)
        }
    }

    private fun eraseMemoryFixtureIfAvailable(): Boolean =
        !MemoryProbeResume.eligible(this) || MemoryProbeResume.setEnabled(this, false)

    private fun eraseLocalMemoryForAccountChange(): Boolean {
        memoryUi?.dismiss()
        memoryUi = null
        pendingStart = false
        return MultiNoteStore.erasePreviewOnAccountChange(this) {
            val cardErased = TaskMemoryAccess.erase(this)
            val fixtureErased = eraseMemoryFixtureIfAvailable()
            cardErased && fixtureErased
        }
    }

    private fun canUseMemoryLibrary(): Boolean =
        page == Page.HOME && canUseMemoryNavigation()

    private fun shortcutState() =
        (MultiNoteStore.forProbe(this, MultiNoteStore.GENERAL)?.read() as? MultiNoteStore.Read.Loaded)?.state

    private fun ScreenshotPrivacy.label(): Int = when (this) {
        ScreenshotPrivacy.PRIVATE_PANELS -> R.string.screenshot_privacy_private_panels
        ScreenshotPrivacy.ALWAYS -> R.string.screenshot_privacy_always
        ScreenshotPrivacy.ALLOW -> R.string.screenshot_privacy_allow
    }

    private fun chooseScreenshotPrivacy() {
        val current = ScreenshotPrivacy.read(setup)
        fun canChange() = page == Page.SETTINGS && canUseMemoryNavigation() && visible.value === this

        val modes = ScreenshotPrivacy.entries
        val labels = modes.map { getString(it.label()) }.toTypedArray()
        dialog = AlertDialog.Builder(this).setTitle(R.string.screenshot_privacy_title)
            .setSingleChoiceItems(labels, modes.indexOf(current)) { picker, index ->
                picker.dismiss()
                val mode = modes[index]
                if (mode == current || !canChange()) return@setSingleChoiceItems
                if (ScreenshotPrivacy.select(setup, mode)) {
                    show(Page.SETTINGS, rebuild = true)
                } else {
                    dialog = AlertDialog.Builder(this).setTitle(R.string.screenshot_privacy_allow)
                        .setMessage(R.string.screenshot_privacy_warning)
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(R.string.screenshot_privacy_allow) { _, _ ->
                            if (canChange() && ScreenshotPrivacy.select(setup, mode, confirmed = true)) {
                                show(Page.SETTINGS, rebuild = true)
                            }
                        }.show().apply {
                            getButton(AlertDialog.BUTTON_POSITIVE).filterTouchesWhenObscured = true
                        }
                }
            }.setNegativeButton(android.R.string.cancel, null).show().apply {
                listView.filterTouchesWhenObscured = true
            }
    }

    private fun chooseDeviceControls() {
        val account = login.taskMemoryScope() ?: return
        val current = DeviceControls.read(this, account)
        fun save(mode: DeviceControls) {
            if (page != Page.SETTINGS || !canUseMemoryNavigation() ||
                visible.value !== this || account != login.taskMemoryScope()) return
            mode.save(this, account)
            show(Page.SETTINGS, rebuild = true)
        }
        val modes = DeviceControls.entries
        dialog = AlertDialog.Builder(this).setTitle(R.string.controls_title)
            .setSingleChoiceItems(modes.map { getString(it.label) }.toTypedArray(), modes.indexOf(current)) { picker, i ->
                picker.dismiss()
                val mode = modes[i]
                if (mode == current) return@setSingleChoiceItems
                if (mode != DeviceControls.ALWAYS) save(mode)
                else dialog = AlertDialog.Builder(this).setTitle(R.string.controls_always_title)
                    .setMessage(R.string.controls_disclosure)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.controls_always) { _, _ -> save(mode) }
                    .show().apply { getButton(AlertDialog.BUTTON_POSITIVE).filterTouchesWhenObscured = true }
            }.setNegativeButton(android.R.string.cancel, null).show().apply {
                listView.filterTouchesWhenObscured = true
            }
    }

    private fun chooseShortcut() {
        val account = login.taskMemoryScope() ?: return
        val state = shortcutState()
        val eligible = state?.mode == MultiNoteStore.Mode.ENABLED && state.automaticMemory
        if (state == null || (!eligible && state.shortcut == Shortcut.WITHOUT_MEMORY)) {
            dialog = AlertDialog.Builder(this).setTitle(R.string.shortcut_title)
                .setMessage(R.string.shortcut_setup).setPositiveButton(android.R.string.ok, null).show()
            return
        }
        val choices = mutableListOf(Shortcut.WITHOUT_MEMORY to R.string.shortcut_default)
        if (eligible) {
            choices.add(Shortcut.MEMORY_ONLY to R.string.shortcut_memory)
        }
        val selected = if (state.shortcut == Shortcut.MEMORY_AND_CONTROLS) Shortcut.MEMORY_ONLY else state.shortcut
        fun save(choice: Shortcut) {
            if (page != Page.SETTINGS || !canUseMemoryNavigation() || login.taskMemoryScope() != account ||
                MultiNoteStore.forProbe(this, MultiNoteStore.GENERAL)?.setShortcut(state.version, choice) != true) {
                Toast.makeText(this, R.string.memory_context_expired, Toast.LENGTH_LONG).show()
            }
            if (page == Page.SETTINGS) {
                quickAccessExpanded = true
                show(Page.SETTINGS, rebuild = true)
            }
        }
        dialog = AlertDialog.Builder(this).setTitle(R.string.shortcut_title)
            .setSingleChoiceItems(choices.map { getString(it.second) }.toTypedArray(),
                choices.indexOfFirst { it.first == selected }) { picker, index ->
                picker.dismiss()
                val (choice, label) = choices[index]
                if (choice == selected) return@setSingleChoiceItems
                val details = when (choice) {
                    Shortcut.WITHOUT_MEMORY -> R.string.shortcut_default_help
                    else -> R.string.shortcut_memory_help
                }
                val explanation = if (choice == Shortcut.WITHOUT_MEMORY) getString(details)
                    else getString(R.string.shortcut_disclosure, getString(details))
                dialog = AlertDialog.Builder(this).setTitle(label).setMessage(explanation)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.shortcut_save) { _, _ -> save(choice) }.show().apply {
                        getButton(AlertDialog.BUTTON_POSITIVE).filterTouchesWhenObscured = true
                    }
            }.setNegativeButton(android.R.string.cancel, null).show().apply {
                listView.filterTouchesWhenObscured = true
            }
    }

    private fun shortcutMode(tile: Boolean) =
        ShortcutMode.resolve(tile, setup.getString(ShortcutMode.KEY, null))

    private fun chooseShortcutMode() {
        val modes = ShortcutMode.entries
        dialog = AlertDialog.Builder(this).setTitle(R.string.shortcut_picker)
            .setSingleChoiceItems(modes.map { getString(it.label) }.toTypedArray(),
                modes.indexOf(shortcutMode(true))) { picker, index ->
                picker.dismiss()
                if (page == Page.SETTINGS && canUseMemoryNavigation()) {
                    setup.edit { putString(ShortcutMode.KEY, modes[index].name) }
                    quickAccessExpanded = true
                    show(Page.SETTINGS, rebuild = true)
                }
            }.setNegativeButton(android.R.string.cancel, null).show().apply {
                listView.filterTouchesWhenObscured = true
            }
    }

    private fun askShortcutMode() {
        val modes = listOf(ShortcutMode.VOICE, ShortcutMode.TEXT)
        dialog = AlertDialog.Builder(this).setTitle(R.string.shortcut_prompt)
            .setItems(modes.map { getString(it.label) }.toTypedArray()) { picker, index ->
                picker.dismiss()
                if (visible.value === this && canUseMemoryLibrary()) startShortcut(modes[index])
            }.setNegativeButton(android.R.string.cancel) { _, _ -> finishTile() }
            .setOnCancelListener { finishTile() }.show().apply {
                listView.filterTouchesWhenObscured = true
            }
    }

    private fun startShortcut(mode: ShortcutMode) {
        if (mode == ShortcutMode.ASK) return
        val text = mode == ShortcutMode.TEXT
        fun launch(memory: MemoryStart) = beginSession(memory, textMode = text, returnToCaller = isTileActivity)
        fun review() {
            openMemoryFlow(start = true, allowVoiceFallback = !text, returnToCaller = isTileActivity)
        }
        if (!MemoryAvailability.supported(this)) {
            if (!text) startVoice(returnToCaller = isTileActivity)
            else {
                Toast.makeText(this, R.string.memory_start_interrupted, Toast.LENGTH_LONG).show()
                finishTile()
            }
            return
        }
        if (!canUseMemoryLibrary()) return
        val account = login.taskMemoryScope() ?: return review()
        val store = MultiNoteStore.forProbe(this, MultiNoteStore.GENERAL) ?: return review()
        val stored = store.read()
        if (stored == MultiNoteStore.Read.Missing) return launch(MemoryStart.Suppress)
        val state = (stored as? MultiNoteStore.Read.Loaded)?.state ?: return review()
        when (state.shortcut) {
            Shortcut.WITHOUT_MEMORY -> launch(MemoryStart.Suppress)
            Shortcut.REVIEW -> review()
            Shortcut.MEMORY_ONLY, Shortcut.MEMORY_AND_CONTROLS -> {
                val scope = MultiNoteContextSelector.Scope(account, MultiNoteStore.GENERAL)
                val selection = MultiNoteContextSelector.automaticSelection(store, scope)
                    ?.takeIf { it.version == state.version } ?: return review()
                launch(MemoryStart.Automatic(scope, selection))
            }
        }
    }

    private fun startVoiceFromHome() {
        launchSource = Source.HOME
        if (MemoryAvailability.supported(this) && login.signedIn) openMemoryFlow(start = true)
        else startVoice()
    }

    private fun startVoice(memory: MemoryStart? = null, returnToCaller: Boolean = false) =
        beginSession(memory, textMode = false, returnToCaller = returnToCaller)

    private fun beginSession(memory: MemoryStart?, textMode: Boolean, returnToCaller: Boolean = false) {
        if (page != Page.HOME || accessDenied || signing || live || pendingStart) return
        if (!login.signedIn) return show(Page.SIGN_IN)
        val account = login.taskMemoryScope()
        val policy = DeviceControls.read(this, account)
        val request = sessionStartRequests.begin(launchSource) ?: run {
            if (isTileActivity && startRequest == null) finishTile()
            return
        }
        startRequest = request
        main.postDelayed(startExpired, (request.expiresAt - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
        fun proceed(approved: Boolean) {
            if (startRequest != request || !sessionStartRequests.isAt(request.id, Step.REVIEW)) return
            if (page != Page.HOME || visible.value !== this || accessDenied || signing || live || pendingStart ||
                !login.signedIn || account != login.taskMemoryScope() ||
                policy != DeviceControls.read(this, account)) {
                pendingStart = false
                return
            }
            if (sessionStartRequests.advance(request.id, Step.REVIEW, Step.CONTROLS)) {
                startReviewedSession(ReviewedMemoryStart(memory, approved, account, policy, returnToCaller), textMode)
            }
        }
        if (memory is MemoryStart.Original && !memory.canRequestDeviceControls()) return proceed(false)
        when (policy) {
            DeviceControls.NEVER -> proceed(false)
            DeviceControls.ALWAYS -> proceed(true)
            DeviceControls.ASK -> dialog = AlertDialog.Builder(this).setTitle(R.string.controls_once_title)
                .setMessage(R.string.controls_once_help)
                .setNegativeButton(R.string.controls_without) { _, _ -> proceed(false) }
                .setPositiveButton(R.string.controls_once) { _, _ ->
                    if (visible.value === this) proceed(true)
                }
                .setNeutralButton(android.R.string.cancel) { _, _ -> if (returnToCaller) finishTile() }
                .setOnCancelListener { if (returnToCaller) finishTile() }
                .show().apply {
                    getButton(AlertDialog.BUTTON_POSITIVE).filterTouchesWhenObscured = true
                    setOnDismissListener {
                        if (startRequest == request && sessionStartRequests.isAt(request.id, Step.REVIEW)) {
                            pendingStart = false
                        }
                    }
                }
        }
    }

    private fun startReviewedSession(review: ReviewedMemoryStart, textMode: Boolean) {
        offerWidget = false
        message = ""
        pendingText = textMode
        pendingMemoryStart = review
        pendingStart = true
        controlsWait.begin(SystemClock.uptimeMillis())
        refresh()
    }

    private fun requestVoicePermissions() {
        val id = startRequest?.id ?: return
        if (pendingText || checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            share(id, Step.CONTROLS)
            return
        }
        if (!sessionStartRequests.advance(id, Step.CONTROLS, Step.MICROPHONE)) return
        microphoneRequest = activityResultRegistry.register("voice-$id", ActivityResultContracts.RequestPermission()) { granted ->
            if (startRequest?.id != id || !sessionStartRequests.isAt(id, Step.MICROPHONE)) return@register
            if (granted) share(id, Step.MICROPHONE)
            else rejectStart("Allow microphone access to start a voice session.")
        }
        try {
            microphoneRequest?.launch(Manifest.permission.RECORD_AUDIO)
        } catch (_: IllegalStateException) {
            rejectStart(getString(R.string.session_start_again))
        }
    }

    private fun share(id: String, from: Step) {
        if (!sessionStartRequests.advance(id, from, Step.PROJECTION)) return
        val manager = getSystemService(MediaProjectionManager::class.java)!!
        val prompt = if (Build.VERSION.SDK_INT >= 34) {
            manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        } else {
            manager.createScreenCaptureIntent()
        }
        projectionRequest = activityResultRegistry.register("projection-$id", ActivityResultContracts.StartActivityForResult()) { result ->
            handleProjectionResult(id, result.resultCode, result.data)
        }
        try {
            projectionRequest?.launch(prompt)
        } catch (_: IllegalStateException) {
            rejectStart(getString(R.string.session_start_again))
        } catch (_: ActivityNotFoundException) {
            rejectStart(getString(R.string.session_start_again))
        }
    }

    internal fun handleProjectionResult(id: String, result: Int, data: Intent?) {
        if (startRequest?.id != id || !sessionStartRequests.isAt(id, Step.PROJECTION)) return
        completeProjection(id, result, data)
        if (isTileActivity) {
            if (message.isNotEmpty()) Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            finishTile()
        } else refresh()
    }

    private fun rejectStart(reason: String) {
        pendingStart = false
        message = reason
        if (isTileActivity) {
            Toast.makeText(this, reason, Toast.LENGTH_LONG).show()
            finishTile()
        } else refresh()
    }

    private fun finishTile() {
        // Let Android resume the task behind the shortcut without launching a third-party activity.
        if (isTileActivity) finishAndRemoveTask()
    }

    private fun completeProjection(id: String, result: Int, data: Intent?) {
        val reviewed = pendingMemoryStart
        val textMode = pendingText
        val account = login.taskMemoryScope()
        if (result != RESULT_OK || data == null || live || reviewed == null || !login.signedIn ||
            reviewed.account != account || reviewed.policy != DeviceControls.read(this, account)) {
            pendingStart = false
            return
        }
        if (!connected) {
            pendingStart = false
            message = getString(R.string.controls_timeout, getString(R.string.controls_name))
            return
        }

        val launch = Intent(this, SkydiveForeground::class.java)
            .putExtra("projection", data).putExtra("task", "")
            .putExtra(SessionStartRequests.EXTRA_REQUEST, id)
            .putExtra(SkydiveForeground.EXTRA_TEXT_MODE, textMode)
            .putExtra(SkydiveForeground.EXTRA_RETURN_TO_CALLER, reviewed.returnToCaller)
            .putExtra(DeviceControls.EXTRA_SCOPE, reviewed.account)
            .putExtra(DeviceControls.EXTRA_POLICY, reviewed.policy.name)
            .putExtra(TaskMemoryAccess.EXTRA_DEVICE_CONTROLS, reviewed.deviceControls)
        when (val selection = reviewed.memory) {
            null -> launchMemorySession(id, launch) {}
            is MemoryStart.Manual -> {
                val nonce = selection.request.takeIf {
                    MultiNoteStore.forProbe(this, MultiNoteStore.GENERAL)?.let { store ->
                        selection.current(this, store)
                    } == true
                }?.let(SelectedMemoryBroker::arm)
                if (nonce == null) {
                    pendingStart = false
                    message = getString(R.string.memory_context_expired)
                } else {
                    launch.putExtra(SelectedMemoryBroker.EXTRA_REQUIRED, true)
                        .putExtra(SelectedMemoryBroker.EXTRA_NONCE, nonce)
                    launchMemorySession(id, launch) { SelectedMemoryBroker.discard(nonce) }
                }
            }
            is MemoryStart.Automatic -> {
                val review = MultiNoteStore.forProbe(this, MultiNoteStore.GENERAL)?.let {
                    MultiNoteContextSelector.automaticSelection(it, selection.scope)
                }?.takeIf { it == selection.reviewed }
                val nonce = review?.let { AutomaticMemoryBroker.arm(selection.scope, it) }
                if (nonce == null) {
                    pendingStart = false
                    message = getString(R.string.memory_start_interrupted)
                } else {
                    launch.putExtra(AutomaticMemoryBroker.EXTRA_REQUIRED, true)
                        .putExtra(AutomaticMemoryBroker.EXTRA_NONCE, nonce)
                    launchMemorySession(id, launch) { AutomaticMemoryBroker.discard(nonce) }
                }
            }
            is MemoryStart.Original -> {
                if (MemoryStart.original(this, selection.account) == selection) {
                    launch.putExtra(TaskMemoryAccess.EXTRA_REVIEWED_ORIGINAL, true)
                    launchMemorySession(id, launch) {}
                } else {
                    pendingStart = false
                    message = getString(R.string.memory_start_interrupted)
                }
            }
            MemoryStart.Suppress -> {
                launch.putExtra(AutomaticMemoryBroker.EXTRA_SUPPRESS_ALL, true)
                launchMemorySession(id, launch) {}
            }
        }
    }

    private fun launchMemorySession(id: String, intent: Intent, discard: () -> Unit) {
        if (!sessionStartRequests.advance(id, Step.PROJECTION, Step.HANDOFF)) {
            discard()
            pendingStart = false
            message = getString(R.string.session_start_again)
            return
        }
        startRequest = null
        pendingStart = false
        try {
            startForegroundService(intent)
        } catch (_: IllegalStateException) {
            sessionStartRequests.cancel(id)
            discard()
            message = getString(R.string.session_start_again)
        } catch (_: SecurityException) {
            sessionStartRequests.cancel(id)
            discard()
            message = getString(R.string.session_start_again)
        }
    }

    // Only the private shortcut components may request Start.
    private fun isShortcutStart(source: Intent): Boolean {
        val shortcut = if (isTileActivity) TileStartActivity::class.java.name else "$packageName.WidgetStart"
        return source.component?.className == shortcut &&
            source.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        widgetStart = isShortcutStart(intent)
    }

    override fun onResume() {
        super.onResume()
        visible.value = this
        if (startRequest?.let { SystemClock.elapsedRealtime() >= it.expiresAt } == true) {
            startExpired.run()
            if (isTileActivity) return
        }
        refresh()
        if (widgetStart) {
            widgetStart = false
            launchSource = if (isTileActivity) Source.TILE else Source.WIDGET
            if (page.isSettingsPage()) show(Page.HOME)
            if (page == Page.HOME && !live && !pendingStart && startRequest == null) {
                dialog?.dismiss()
                memoryUi?.dismiss()
                val mode = shortcutMode(isTileActivity)
                if (mode == ShortcutMode.ASK) askShortcutMode() else startShortcut(mode)
            }
        }
    }

    override fun onPause() {
        main.removeCallbacks(reconnectTimeout)
        popup?.dismiss()
        offerWidget = false
        visible.compareAndSet(this, null)
        super.onPause()
    }

    override fun onDestroy() {
        memoryUi?.dismiss()
        memoryUi = null
        pendingStart = false
        dialog?.dismiss()
        super.onDestroy()
    }

    companion object {
        internal fun isServiceEnabled(resolver: ContentResolver, service: ComponentName): Boolean {
            val enabled = Settings.Secure.getString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            return enabled?.split(':')?.any { ComponentName.unflattenFromString(it) == service } == true
        }

        private val visible = MutableStateFlow<MainActivity?>(null)
        private val loginScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineName("ChatGPT sign-in"))
        private const val RETURN_TIMEOUT_MS = 180_000L
        private suspend fun awaitActivity() = withTimeout(RETURN_TIMEOUT_MS) { visible.filterNotNull().first() }

        private var finishingLogin = false
        private var signing = false
        private var browserUrl: Uri? = null
        private var cancelCallback: (() -> Unit)? = null
        private var signInError: String? = null
        private var message = ""
        private var denialPending = false

        internal fun skydiveDenied() {
            denialPending = true
            update("")
        }

        fun update(text: String? = null) {
            if (text != null) message = text
            visible.value?.refresh()
        }
    }
}
