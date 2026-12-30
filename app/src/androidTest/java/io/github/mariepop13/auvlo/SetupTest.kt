package io.github.mariepop13.auvlo

import android.Manifest
import android.app.NotificationManager
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Rect
import android.os.SystemClock
import android.service.quicksettings.TileService
import android.text.Spanned
import android.text.method.LinkMovementMethod
import android.text.style.CharacterStyle
import android.util.Base64
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import android.widget.VideoView
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import io.github.mariepop13.auvlo.art.HomeView
import io.github.mariepop13.auvlo.art.GalaxyGuideView
import io.github.mariepop13.auvlo.art.SetupView
import io.github.mariepop13.auvlo.art.WelcomeView
import io.github.mariepop13.auvlo.art.dp
import io.github.mariepop13.auvlo.skydive.MemoryAvailability
import io.github.mariepop13.auvlo.skydive.SkydiveForeground
import io.github.mariepop13.auvlo.skydive.SkydiveWindows
import java.security.Key
import java.util.Locale
import javax.crypto.Cipher
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Test

class SetupTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val setup = context.getSharedPreferences("setup", Context.MODE_PRIVATE)
    private val account = context.getSharedPreferences("account", Context.MODE_PRIVATE)

    // A scoped fixture uses an invented workspace. Neither fixture signs in or contacts a provider.
    private fun withSetup(
        welcomed: Boolean,
        signedIn: Boolean,
        finished: Boolean = false,
        scoped: Boolean = false,
        body: () -> Unit,
    ) {
        assumeFalse(account.contains("session"))
        val saved = setup.all
        val fixture = if (signedIn) {
            if (scoped) offlineScopedSession() else "test-only"
        } else null
        try {
            setup.edit().putBoolean("welcomed", welcomed).putBoolean("finished", finished).commit()
            if (fixture != null) account.edit().putString("session", fixture).commit()
            body()
        } finally {
            if (fixture != null && account.getString("session", null) == fixture) {
                account.edit().remove("session").commit()
            }
            val editor = setup.edit()
            for (key in listOf("welcomed", "finished", "widget_offer")) {
                editor.remove(key)
                (saved[key] as? Boolean)?.let { editor.putBoolean(key, it) }
            }
            editor.commit()
        }
    }

    private fun offlineScopedSession(): String {
        val keyMethod = ChatLogin::class.java.getDeclaredMethod("key").apply { isAccessible = true }
        val key = keyMethod.invoke(ChatLogin(context)) as Key
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key) }
        val auth = JSONObject().put("access_token", "instrumentation-only")
            .put("account_id", "auvlo-navigation-test").put("expires", Long.MAX_VALUE)
        return Base64.encodeToString(cipher.iv + cipher.doFinal(auth.toString().toByteArray()), Base64.NO_WRAP)
    }

    private fun View.descendants(): Sequence<View> = sequence {
        yield(this@descendants)
        if (this@descendants is ViewGroup) {
            for (i in 0 until childCount) yieldAll(getChildAt(i).descendants())
        }
    }

    private fun MainActivity.controls() = window.decorView.descendants().filter { it.isShown }
    private fun MainActivity.button(name: String) = controls().filterIsInstance<Button>().single { it.text == name }
    private fun ActivityScenario<MainActivity>.awaitText(text: String) {
        val deadline = SystemClock.uptimeMillis() + 4000
        while (SystemClock.uptimeMillis() < deadline) {
            var found = false
            onActivity { a -> found = a.controls().filterIsInstance<TextView>().any { it.text.toString() == text } }
            if (found) return
            SystemClock.sleep(40)
        }
        fail("Never saw $text")
    }

    @Test fun bottomButtonsAndCaptionBaselinesMatchAcrossPages() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val width = context.dp(412)
            val height = context.dp(860)
            fun ViewGroup.footer(label: String): Rect {
                measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                layout(0, 0, width, height)
                val view = descendants().filterIsInstance<TextView>().single { it.text.toString() == label }
                val lastBaseline = view.baseline + view.layout.getLineBaseline(view.lineCount - 1) -
                    view.layout.getLineBaseline(0)
                return Rect(0, lastBaseline, view.width, view.height).also { offsetDescendantRectToMyCoords(view, it) }
            }
            val welcome = WelcomeView(context, false) {}
            val signIn = SetupView(context, false, {}, {}, {}).apply { show("ChatGPT", "", "Sign in with ChatGPT") }
            val access = SetupView(context, true, {}, {}, {}).apply { show("Apps", "", "Enable app access", true) }
            val home = HomeView(context, {}, {})
            val next = welcome.footer("Next")
            assertEquals(height - context.dp(24), next.bottom)
            assertEquals(next, signIn.footer("Sign in with ChatGPT"))
            assertEquals(next, access.footer("Skip for now"))
            assertTrue(welcome.footer("Tap the bubble 3 times").top > 0)
            assertTrue(home.footer(context.getString(R.string.auvlo_disclaimer)).top > 0)
            assertTrue(home.descendants().any { it.contentDescription == "About Auvlo" })
        }
    }

    @Test fun homePlacesNavigationAndStartOnCompactAndWideAndroidLayouts() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            for ((widthDp, heightDp) in listOf(344 to 760, 720 to 790)) {
                val actions = mutableListOf<String>()
                val home = HomeView(context, { actions.add("session") }, { actions.add("options") },
                    openMemory = { actions.add("library") }, openSettings = { actions.add("settings") })
                home.show(live = false, pending = false, message = "")
                val width = context.dp(widthDp)
                val height = context.dp(heightDp)
                home.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                home.layout(0, 0, width, height)

                fun icon(label: Int) = home.descendants().single { it.contentDescription == context.getString(label) }
                fun text(words: String) = home.descendants().filterIsInstance<TextView>().single { it.text == words }
                fun bounds(view: View) = Rect(0, 0, view.width, view.height).apply {
                    home.offsetDescendantRectToMyCoords(view, this)
                }

                val library = icon(R.string.memory_library_title)
                val settings = icon(R.string.memory_nav_settings)
                val about = icon(R.string.auvlo_about)
                val title = text("Auvlo")
                val start = text("Start")
                val disclaimer = text(context.getString(R.string.auvlo_disclaimer))
                val left = bounds(library)
                val right = bounds(settings)
                val button = bounds(start)
                val footer = bounds(disclaimer)
                assertEquals(context.dp(12), left.left)
                assertEquals(width - context.dp(12), right.right)
                assertTrue(left.bottom < bounds(title).bottom)
                assertEquals(left.top, right.top)
                for (icon in listOf(library, settings, about)) {
                    assertEquals(View.VISIBLE, icon.visibility)
                    assertTrue(icon.width >= context.dp(48) && icon.height >= context.dp(48))
                }
                assertTrue(kotlin.math.abs(width / 2 - button.centerX()) <= 1)
                assertTrue(button.top > height / 2 && button.bottom < footer.top)
                assertEquals(1, title.lineCount)
                assertEquals(1, start.lineCount)
                assertEquals(1, disclaimer.lineCount)
                assertTrue(bounds(about).centerX() > footer.centerX())

                assertTrue(library.performClick())
                assertTrue(settings.performClick())
                assertTrue(start.performClick())
                assertEquals(listOf("library", "settings", "session"), actions)
                assertEquals(View.INVISIBLE, icon(R.string.more_options).visibility)
                assertFalse(start.isLongClickable)

                home.show(live = false, pending = true, message = "Connecting")
                assertFalse(start.isEnabled)
                assertEquals(View.GONE, library.visibility)
                assertEquals(View.GONE, settings.visibility)
                assertEquals(View.INVISIBLE, icon(R.string.more_options).visibility)

                home.show(live = true, pending = false, message = "")
                assertEquals(View.VISIBLE, icon(R.string.more_options).visibility)
                assertTrue(icon(R.string.more_options).performClick())
                assertTrue(text("Stop").performClick())
                assertEquals(listOf("library", "settings", "session", "options", "session"), actions)

                home.show(live = false, pending = false, message = "", showNavigation = false)
                assertEquals(View.VISIBLE, icon(R.string.more_options).visibility)
                assertTrue(start.isLongClickable)
                home.showAccount(signing = true, finishing = false, canResume = true, error = null) {}
                assertEquals(View.GONE, (start.parent as View).visibility)
                assertEquals(View.INVISIBLE, icon(R.string.more_options).visibility)
            }
        }
    }

    @Test fun compactHomeCanScrollToStartAndItsFullStatusAtLargeFontSize() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val large = context.createConfigurationContext(Configuration(context.resources.configuration).apply {
                fontScale = 2f
            })
            val message = "Auvlo Controls didn’t connect. Tap Start to try again."
            val home = HomeView(large, {}, {})
            home.show(live = false, pending = false, message = message)
            val scroll = ScrollView(large).apply {
                isFillViewport = true
                addView(home, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
            val width = large.dp(320)
            val height = large.dp(290)
            scroll.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            scroll.layout(0, 0, width, height)
            val start = home.descendants().filterIsInstance<Button>().single { it.text == "Start" }
            val status = home.descendants().filterIsInstance<TextView>().single { it.text == message }
            assertTrue(home.height > scroll.height)
            assertEquals(1, start.lineCount)
            assertTrue(start.height >= large.dp(56))
            assertTrue(status.lineCount > 1)
            assertEquals(message.length, status.layout.getLineEnd(status.lineCount - 1))
            val bounds = Rect(0, 0, start.width, start.height).also { scroll.offsetDescendantRectToMyCoords(start, it) }
            scroll.scrollTo(0, bounds.top)
            assertTrue(bounds.top >= scroll.scrollY && bounds.bottom <= scroll.scrollY + scroll.height)
        }
    }

    @Test fun galaxyGuideKeepsSettingsAndRetryActionsDistinct() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            for (profile in AccessGuide.entries.filter { it != AccessGuide.ANDROID }) {
                val config = Configuration(context.resources.configuration).apply { setLocale(Locale.KOREA) }
                val korean = context.createConfigurationContext(config)
                val taps = mutableListOf<String>()
                val view = SetupView(korean, true, {}, { taps.add("access") }, { taps.add("skip") })
                fun press(label: String) {
                    val button = view.descendants().filterIsInstance<Button>().single { it.text == label }
                    assertEquals(View.VISIBLE, button.visibility)
                    assertTrue(button.performClick())
                }
                fun help(retry: Boolean) = view.showAccessHelp(retry, { taps.add("info") }, { taps.add("guide") }, profile)
                view.show("I can use any app you ask me to", "", "Enable app access", canSkip = true)
                assertTrue(view.descendants().none { it is GalaxyGuideView || it is VideoView })
                press("Skip for now")
                press("Enable app access")
                help(false)
                val animation = view.descendants().filterIsInstance<GalaxyGuideView>().single()
                help(false)
                assertSame(animation, view.descendants().filterIsInstance<GalaxyGuideView>().single())
                assertTrue(view.descendants().none { it is VideoView })
                press("Open Accessibility")
                press("Open App info")
                help(true)
                assertTrue(view.descendants().none { it is GalaxyGuideView || it is VideoView })
                assertTrue(view.descendants().filterIsInstance<TextView>().any { "Scroll to Installed apps" in it.text })
                press("Open Accessibility")
                press("Still blocked?")
                help(false)
                press("Open App info")
                assertEquals(1, view.descendants().count { it is GalaxyGuideView })
                assertEquals(listOf("skip", "access", "access", "info", "access", "guide", "info"), taps)
            }
        }
    }

    @Test fun stockGuideStillUsesVideoOnlyForRestrictedSettings() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val view = SetupView(context, true, {}, {}, {})
            assertTrue(view.descendants().none { it is GalaxyGuideView || it is VideoView })
            view.showAccessHelp(false, {}, {})
            assertEquals(1, view.descendants().count { it is VideoView })
            view.showAccessHelp(true, {}, {})
            assertTrue(view.descendants().none { it is VideoView })
        }
    }

    @Test fun homeCreditKeepsOriginalAuthorAsPlainTextAndLinksOnlyAuvlo() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val opened = mutableListOf<Intent>()
            val host = object : ContextWrapper(context) {
                override fun startActivity(intent: Intent) { opened.add(intent) }
            }
            val credit = TextView(host).apply {
                text = host.getText(R.string.home_credit)
                movementMethod = LinkMovementMethod.getInstance()
            }
            val text = credit.text as Spanned
            assertTrue(text.toString().startsWith("Based on Joyride by fun.inc\n"))
            val expected = listOf(
                "mariepop13" to "https://github.com/mariepop13/auvlo",
            )
            val links = credit.urls.sortedBy(text::getSpanStart)
            assertEquals(expected, links.map {
                text.toString().substring(text.getSpanStart(it), text.getSpanEnd(it)) to it.url
            })
            assertTrue(credit.movementMethod is LinkMovementMethod)
            assertTrue(opened.isEmpty())
            // ContextWrapper intercepts the intent without opening another app.
            links.forEach { it.onClick(credit) }
            assertEquals(expected.map { Intent.ACTION_VIEW to it.second },
                opened.map { it.action to it.dataString })
        }
    }

    @Test fun openingTheBubbleSurvivesRecreationAndRequiresSignIn() = withSetup(false, false) {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { a ->
                val bubble = a.controls().single { it.contentDescription == "Tap the bubble 3 times to meet Auvie" }
                repeat(3) { assertTrue(bubble.performClick()) }
            }
            scenario.recreate()
            scenario.awaitText("Hi, I’m Auvie.")
            val sentence = "Tell me what you want to do on your phone. We’ll take it one step at a time."
            scenario.awaitText(sentence)
            scenario.onActivity { a ->
                val text = a.controls().filterIsInstance<TextView>().single { it.text.toString() == sentence }.text as Spanned
                val glow = text.getSpans(0, text.length, CharacterStyle::class.java).single()
                assertEquals(sentence.indexOf("We’ll"), text.getSpanStart(glow))
                assertEquals(sentence.length, text.getSpanEnd(glow))
                a.button("Next").performClick()
                // The sign-in page enters immediately instead of waiting for another GL animation.
                assertTrue(a.button("Sign in with ChatGPT").isShown)
            }
            scenario.awaitText("I'm powered by ChatGPT")
            scenario.awaitText("While in use, Auvlo shares microphone and screen input with ChatGPT.")
            scenario.awaitText("Sign in with ChatGPT")
            scenario.onActivity { a ->
                val signIn = a.controls().filterIsInstance<SetupView>().single()
                val buttons = signIn.descendants().filterIsInstance<Button>()
                    .filter { it.isShown }.map { it.text.toString() }.toList()
                val expected = buildList {
                    add("Sign in with ChatGPT")
                    if (MemoryAvailability.devBuild(a) && android.os.Process.is64Bit()) {
                        add(a.getString(R.string.local_image_title))
                    }
                }
                assertEquals(expected, buttons)
                a.controls().single { it.contentDescription == "Back" }.performClick()
                assertTrue(a.button("Next").isShown)
            }
        }
    }

    @Test fun deniedSessionReplacesStartOnHomeAcrossRotation() = withSetup(true, true, true) {
        // Session startup has already sent the activity to the background.
        InstrumentationRegistry.getInstrumentation().runOnMainSync { MainActivity.skydiveDenied() }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            fun checkHome() = scenario.onActivity { activity ->
                val home = activity.window.decorView.descendants().filterIsInstance<HomeView>().single()
                val texts = home.descendants().filterIsInstance<TextView>().map { it.text.toString() }.toList()
                assertTrue(context.getString(R.string.skydive_access_title) in texts)
                val eligibility = home.descendants().filterIsInstance<TextView>().single {
                    it.text.toString() == context.getString(R.string.skydive_access_detail)
                }
                assertTrue(eligibility.isShown)
                assertTrue(eligibility.movementMethod is LinkMovementMethod)
                assertEquals("https://openai.com/index/meet-skydive/", eligibility.urls.single().url)
                assertTrue(context.getString(R.string.switch_account) in texts)
                assertTrue("Not affiliated with OpenAI" in texts)
                assertFalse("Back to home" in texts)
                assertTrue(home.descendants().none { it is Button && it.text == "Start" && it.parent is View &&
                    (it.parent as View).visibility == View.VISIBLE })
            }
            checkHome()
            scenario.recreate()
            checkHome()
            assertEquals("test-only", account.getString("session", null))
        }
    }

    @Test fun skipPersistsAndStartCanRecoverAccess() = withSetup(true, true) {
        assumeFalse(SkydiveWindows.instance != null)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.awaitText("I can use any app you ask me to")
            scenario.awaitText(context.getString(R.string.enable_controls, context.getString(R.string.controls_name)))
            scenario.onActivity { a ->
                assertTrue(a.controls().none { it is GalaxyGuideView || it is VideoView })
                assertTrue(a.button("Enable app access").isEnabled)
                a.button("Skip for now").performClick()
            }
            scenario.awaitText("Start")
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { a ->
                assertTrue(setup.getBoolean("finished", false))
                assertEquals(1, a.controls().filterIsInstance<Button>().count())
                assertTrue(a.controls().none { it is EditText })
                val start = a.button("Start")
                assertEquals("Start Auvlo", start.contentDescription)
                assertEquals(!MemoryAvailability.supported(a), start.isLongClickable)
                start.performClick()
                assertTrue(a.button("Enable app access").isEnabled)
                a.button("Skip for now").performClick()
                assertTrue(a.button("Start").isEnabled)
            }
        }
    }

    @Test fun legacyHomeShortcutsOpenTheSameMenuBelowMoreOptions() = withSetup(true, true, true) {
        assumeFalse(MemoryAvailability.supported(context))
        for (longPress in listOf(false, true)) {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { a ->
                    val anchor = a.controls().single { it.contentDescription == "More options" }
                    if (longPress) assertTrue(a.button("Start").performLongClick())
                    else assertTrue(anchor.performClick())
                }
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                scenario.onActivity { a ->
                    val list = WindowInspector.getGlobalWindowViews().asSequence()
                        .flatMap { it.descendants() }.filterIsInstance<ListView>().single { it.isShown }
                    val labels = (0 until list.count).map { (list.getItemAtPosition(it) as MenuItem).title }
                    val notifications = a.getSystemService(NotificationManager::class.java)
                    val channel = notifications?.getNotificationChannel(SkydiveForeground.SESSION_NOTIFICATION_CHANNEL)
                    val expected = buildList {
                        if (!MemoryAvailability.supported(a)) add(R.string.discreet_cursor)
                        if (notifications?.areNotificationsEnabled() != true ||
                            channel?.importance == NotificationManager.IMPORTANCE_NONE) {
                            add(R.string.enable_session_notifications)
                        }
                        add(R.string.add_widget)
                        add(R.string.add_tile)
                        add(R.string.replay_setup)
                        add(R.string.switch_account)
                        add(R.string.sign_out)
                    }.map { a.getString(it) }
                    assertEquals(expected, labels)
                    val anchor = a.controls().single { it.contentDescription == "More options" }
                    val buttonPosition = IntArray(2).also(anchor::getLocationOnScreen)
                    val menuPosition = IntArray(2).also(list::getLocationOnScreen)
                    val gap = menuPosition[1] - buttonPosition[1] - anchor.height
                    assertTrue("Gap below the options button was $gap px", gap in 0..a.dp(16))
                    val replay = labels.indexOf(a.getString(R.string.replay_setup))
                    assertTrue(list.performItemClick(list.getChildAt(replay), replay, list.getItemIdAtPosition(replay)))
                    assertFalse("The popup should close immediately", list.isAttachedToWindow)
                }
                scenario.onActivity { a -> assertTrue(a.controls().any { it is WelcomeView }) }
            }
        }
    }

    @Test fun devHomeReachesLibrarySettingsAndTextWithoutGrantingPermissions() =
        withSetup(true, true, true, scoped = true) {
            assumeTrue(MemoryAvailability.devBuild(context))
            assumeFalse(SkydiveWindows.instance != null)
            val instrument = InstrumentationRegistry.getInstrumentation()
            val login = ChatLogin(context)
            val scope = checkNotNull(login.taskMemoryScope())
            val deniedMicrophone = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_DENIED
            assertEquals(DeviceControls.ASK, DeviceControls.read(context, scope))

            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                fun shown(): Sequence<View> = WindowInspector.getGlobalWindowViews().asReversed()
                    .asSequence().flatMap { it.descendants() }.filter { it.isShown }

                fun click(label: Int, description: Boolean = false) {
                    scenario.onActivity { a ->
                        val words = a.getString(label)
                        val control = shown().firstOrNull {
                            if (description) it.contentDescription == words && it.isClickable
                            else it is TextView && it.text == words && it.isClickable
                        }
                        assertNotNull("Missing clickable control: $words", control)
                        assertTrue(control!!.performClick())
                    }
                    instrument.waitForIdleSync()
                }

                fun see(vararg labels: Int) {
                    scenario.onActivity { a ->
                        val texts = shown().filterIsInstance<TextView>().map { it.text.toString() }.toList()
                        for (label in labels) {
                            val words = a.getString(label)
                            assertTrue("Missing visible label: $words", words in texts)
                        }
                    }
                }

                click(R.string.memory_library_title, description = true)
                see(R.string.memory_library_title, R.string.library_setup_hint)
                click(R.string.memory_nav_home, description = true)
                click(R.string.memory_nav_settings, description = true)
                see(R.string.memory_nav_settings, R.string.controls_title, R.string.enter_to_send,
                    R.string.duration_title, R.string.screenshot_privacy_title, R.string.replay_setup)
                if (android.os.Process.is64Bit()) see(R.string.local_image_title)
                click(R.string.memory_nav_quick_access)
                see(R.string.shortcut_mode, R.string.shortcut_title, R.string.memory_nav_add_widget,
                    R.string.memory_nav_add_tile)
                click(R.string.controls_title)
                see(R.string.controls_ask, R.string.controls_always, R.string.controls_never)
                click(android.R.string.cancel)
                click(R.string.memory_nav_home, description = true)
                click(R.string.start_voice, description = true)
                see(R.string.flow_title, R.string.flow_start, R.string.text_start)
                if (deniedMicrophone) {
                    see(R.string.text_allow_dictation)
                    if (InstrumentationRegistry.getArguments().getString("microphoneDeniedBySystem") == "true") {
                        // The emulator harness keeps RECORD_AUDIO denied with the user-fixed flag.
                        click(R.string.text_allow_dictation)
                    }
                    assertEquals(PackageManager.PERMISSION_DENIED,
                        context.checkSelfPermission(Manifest.permission.RECORD_AUDIO))
                    see(R.string.text_start)
                }
                click(R.string.text_start)
                see(R.string.controls_once_title, R.string.controls_without, R.string.controls_once)
                assertNull(sessionStartRequests.begin(SessionStartRequests.Source.TILE))
                click(android.R.string.cancel)
                val available = checkNotNull(sessionStartRequests.begin(SessionStartRequests.Source.WIDGET))
                sessionStartRequests.cancel(available.id)

                click(R.string.start_voice, description = true)
                click(R.string.text_start)
                see(R.string.controls_once_title)
                scenario.recreate()
                instrument.waitForIdleSync()
                val recreated = checkNotNull(sessionStartRequests.begin(SessionStartRequests.Source.HOME))
                sessionStartRequests.cancel(recreated.id)
                assertEquals(DeviceControls.ASK, DeviceControls.read(context, scope))
                assertFalse(SkydiveForeground.active != null)
            }
        }

    @Test fun setupInstructionsResolveTheInstalledAppAndControlsLabels() {
        val appName = context.getString(R.string.app_name)
        val controls = context.getString(R.string.controls_name)
        val widget = context.getString(R.string.widget_name)

        assertEquals("Connecting to $controls…", context.getString(R.string.controls_wait, controls))
        assertEquals("$controls didn’t connect. Tap Start to try again.",
            context.getString(R.string.controls_timeout, controls))
        assertEquals("Tap $controls.\nBlocked? Return to $appName.",
            context.getString(R.string.controls_hint, controls, appName))
        assertEquals("Installed apps → $controls\nBlocked? Return to $appName.",
            context.getString(R.string.galaxy_hint, controls, appName))
        assertEquals("Open Quick Settings, tap Edit, and add $appName.",
            context.getString(R.string.manual_tile, appName))
        assertEquals("$appName is already in Quick Settings.",
            context.getString(R.string.tile_already_added, appName))
        assertEquals("Touch and hold an empty spot on your Home screen, then choose Widgets → $appName → $widget.",
            context.getString(R.string.manual_widget, appName, widget))
    }

    @Test fun widgetFallbackShowsTheInstalledAppAndWidgetLabels() = withSetup(true, true, true) {
        assumeFalse(AppWidgetManager.getInstance(context).isRequestPinAppWidgetSupported)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.controls().single { it.contentDescription == "More options" }.performClick()
            }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            scenario.onActivity {
                val list = WindowInspector.getGlobalWindowViews().asSequence()
                    .flatMap { it.descendants() }.filterIsInstance<ListView>().single { it.isShown }
                val label = context.getString(R.string.add_widget)
                val position = (0 until list.count).single { (list.getItemAtPosition(it) as MenuItem).title == label }
                assertTrue(list.performItemClick(list.getChildAt(position), position, list.getItemIdAtPosition(position)))
            }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            scenario.onActivity {
                val appName = context.getString(R.string.app_name)
                val widget = context.getString(R.string.widget_name)
                val instructions = "Touch and hold an empty spot on your Home screen, then choose Widgets → $appName → $widget."
                assertTrue(WindowInspector.getGlobalWindowViews().asSequence()
                    .flatMap { view -> view.descendants() }.filterIsInstance<TextView>()
                    .any { it.isShown && it.text.toString() == instructions })
            }
        }
    }

    @Test fun widgetOfferAppearsAtMostOnceAndSkipsExistingWidgets() = withSetup(true, true, true) {
        setup.edit().remove("widget_offer").commit()
        val manager = AppWidgetManager.getInstance(context)
        val provider = android.content.ComponentName(context, StartWidget::class.java)
        assertFalse(StartWidget.takeOffer(context, setup))
        StartWidget.sessionCompleted(context)
        assertEquals(manager.isRequestPinAppWidgetSupported && manager.getAppWidgetIds(provider).isEmpty(),
            StartWidget.takeOffer(context, setup))
        StartWidget.sessionCompleted(context)
        assertFalse(StartWidget.takeOffer(context, setup))
    }

    @Test fun quickSettingsTileIsDiscoverableAndSystemProtected() {
        val query = Intent(TileService.ACTION_QS_TILE).setPackage(context.packageName)
        val service = context.packageManager.queryIntentServices(query, PackageManager.GET_META_DATA).single().serviceInfo
        assertTrue(service.metaData.getBoolean(TileService.META_DATA_TOGGLEABLE_TILE))
        assertEquals(StartTile::class.java.name, service.name)
        assertTrue(service.exported)
        assertEquals(android.Manifest.permission.BIND_QUICK_SETTINGS_TILE, service.permission)
        val start = StartWidget.startIntent(context)
        val tile = checkNotNull(TileStartActivity.startAction(context).pendingIntent)
        assertTrue(tile.isImmutable)
        assertTrue(tile != start)
        assertTrue(start.isActivity)
        assertTrue(start.isImmutable)
    }

    @Test fun liveWidgetIsInvisibleAndInertUntilAuvieReturns() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val idle = StartWidget.views(context, live = false)
            val live = StartWidget.views(context, live = true)
            val widget = idle.apply(context, FrameLayout(context))
            fun checkIdle() {
                assertEquals(View.VISIBLE, widget.visibility)
                assertEquals("Start Auvlo", widget.contentDescription)
                assertTrue(widget.hasOnClickListeners())
            }
            checkIdle()
            live.reapply(context, widget)
            assertEquals(View.INVISIBLE, widget.visibility)
            assertNull(widget.contentDescription)
            assertFalse(widget.hasOnClickListeners())
            assertFalse(widget.performClick())
            idle.reapply(context, widget)
            checkIdle()
        }
    }

    @Test fun widgetRequestsOneCellAndUsesTheSameAccessGate() = withSetup(true, true, true) {
        assumeFalse(SkydiveWindows.instance != null)
        val provider = AppWidgetManager.getInstance(context).installedProviders
            .single { it.provider.packageName == context.packageName }
        assertEquals(context.getString(R.string.app_name), context.applicationInfo.loadLabel(context.packageManager).toString())
        assertEquals("Start Auvlo", provider.loadLabel(context.packageManager))
        assertEquals("Start a voice session with Auvie.", provider.loadDescription(context).toString())
        assertEquals(1, provider.targetCellWidth)
        assertEquals(1, provider.targetCellHeight)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { a ->
                val widget = StartWidget.views(a, live = true).apply(a, FrameLayout(a))
                assertFalse(widget.performClick())
                StartWidget.views(a).reapply(a, widget)
                assertTrue(widget.performClick())
            }
            scenario.awaitText("Enable app access")
            scenario.onActivity { it.button("Skip for now").performClick() }
            scenario.recreate()
            scenario.onActivity { assertTrue(it.button("Start").isEnabled) }
        }
    }
}
