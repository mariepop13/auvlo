package io.github.mariepop13.auvlo.skydive

import android.text.InputType.*
import android.view.accessibility.AccessibilityNodeInfo.MAX_NUMBER_OF_PREFETCHED_NODES
import android.view.inputmethod.EditorInfo.*
import org.junit.Assert.*
import org.junit.Test

class EditorBindingTest {
    private val binding = SkydiveWindows.Binding(7, "example.mail")
    private val email = TYPE_CLASS_TEXT or TYPE_TEXT_VARIATION_EMAIL_ADDRESS or TYPE_TEXT_FLAG_NO_SUGGESTIONS
    private val host = EditNode("body", 7, binding.app, focused = true, enabled = true, visible = true,
        editable = false, password = false, inputType = TYPE_NULL, dataSensitive = false)
    private val child = host.copy(id = "text", focused = false, editable = true)
    private val sibling = host.copy(id = "label", focused = false)
    private val pair = VirtualEditor(host.id, child.id)

    private fun EditNode.virtual(vararg children: EditNode?) =
        virtualEditor(7, binding.app, children.size) { children[it] }

    private fun target(field: EditNode?, session: SkydiveWindows.Binding?, current: VirtualEditor? = null) =
        treeTarget(7, binding.app, 4, field, session) { current }

    @Test fun insertionUsesSelectionIndicesRelativeToImeTextForInternationalContent() {
        fun context(text: String, start: Int, end: Int, offset: Int = 0) =
            SkydiveEditor.ImeSurrounding(text, start, end, offset)

        // Android selection indices are relative to the returned text, not offset.
        assertEquals("mauve", SkydiveEditor.insertionText(context(" ", 0, 0, 10), "mauve "))
        assertEquals("nuevo", SkydiveEditor.insertionText(context(" ", 0, 0, 42), "nuevo "))
        assertEquals("mauve ", SkydiveEditor.insertionText(context("x", 0, 0, 10), "mauve "))
        assertEquals("mauve ", SkydiveEditor.insertionText(context(".", 0, 0, 10), "mauve "))
        assertEquals("mauve ", SkydiveEditor.insertionText(context("。", 0, 0, 10), "mauve "))
        assertEquals("mauve ", SkydiveEditor.insertionText(context("\n", 0, 0, 10), "mauve "))
        assertEquals("mauve ", SkydiveEditor.insertionText(context(" ", 0, 1, 10), "mauve "))
        assertEquals("мир", SkydiveEditor.insertionText(context(" ", 0, 0, 7), "мир "))
        assertEquals("hola", SkydiveEditor.insertionText(context(" ", 0, 0, 5), "hola "))
        assertEquals("こんにちは", SkydiveEditor.insertionText(context(" ", 0, 0, 9), "こんにちは "))
        assertEquals("mauve ", SkydiveEditor.insertionText(null, "mauve "))
        assertEquals("mauve ", SkydiveEditor.insertionText(context(" ", -1, -1, 10), "mauve "))
        assertEquals("mauve", SkydiveEditor.insertionText(context(" ", 0, 0, -1), "mauve "))
        assertEquals("mauve ", SkydiveEditor.insertionText(context(" ", 2, 2, 10), "mauve "))
        assertEquals("deux\nmots ", SkydiveEditor.insertionText(context(" ", 0, 0, 10), "deux\nmots "))
        assertEquals("sin espacio", SkydiveEditor.insertionText(context(" ", 0, 0, 10), "sin espacio"))
    }

    @Test fun onlyTheBoundWindowAndAppCanUseTheConnection() {
        assertTrue(binding.matches(7, "example.mail", email))
        assertFalse(binding.matches(8, "example.mail", email))
        assertFalse(binding.matches(7, "other.app", email))
        assertFalse(binding.matches(7, null, email))
        assertFalse(SkydiveWindows.Binding(null, binding.app).matches(7, binding.app, email))
        assertFalse(SkydiveWindows.Binding(7, "").matches(7, "", email))
    }

    @Test fun rejectPasswordsAndNonTextConnections() {
        for (variation in listOf(TYPE_TEXT_VARIATION_PASSWORD, TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            TYPE_TEXT_VARIATION_WEB_PASSWORD)) {
            assertFalse(binding.matches(7, "example.mail", TYPE_CLASS_TEXT or variation or TYPE_TEXT_FLAG_NO_SUGGESTIONS))
        }
        for (type in listOf(TYPE_NULL, TYPE_CLASS_PHONE, TYPE_CLASS_NUMBER or TYPE_NUMBER_VARIATION_PASSWORD)) {
            assertFalse(binding.matches(7, "example.mail", type))
        }
    }

    @Test fun restartingInputRetiresTheOldTargetEvenInTheSameWindow() {
        val target = SkydiveWindows.Target(7, "example.mail", null, null, binding)
        assertEquals(target, target.copy())
        assertSame(binding, target.input)
        assertNotEquals(target, target.copy(session = SkydiveWindows.Binding(7, "example.mail")))
        assertNotEquals(target, target.copy(session = null))
    }

    @Test fun regularEditorKeepsItsKeysButNotThePreviousSessionsPictures() {
        val field = child.copy(focused = true)
        val direct = target(field, binding)!!
        assertSame(binding, direct.session)
        assertNull(direct.input) // do not route regular keys through keyboard-only navigation
        assertTrue(direct.accepts(field.copy()))
        assertEquals(direct, target(field.copy(), binding))
        assertNotEquals(direct, target(field, SkydiveWindows.Binding(7, binding.app)))
        assertNotEquals(direct, target(field, null))
        assertTrue(target(field, null)!!.accepts(field)) // already editing when sharing started
        for (other in listOf(field.copy(id = "title"), field.copy(window = 8), field.copy(app = "other"),
            field.copy(enabled = false), field.copy(focused = false), field.copy(password = true),
            field.copy(dataSensitive = true), field.copy(editable = false))) {
            assertFalse(direct.accepts(other))
        }
        assertFalse(target(field.copy(app = "other"), binding)!!.accepts(field.copy(app = "other")))
    }

    @Test fun onlyOneVisibleEnabledDirectEditorCanCorroborateTheHost() {
        val children = arrayOf(sibling, child, sibling.copy(id = "decoration"))
        assertEquals(pair, host.virtual(*children))
        val session = SkydiveWindows.Binding(7, binding.app, pair)
        val first = target(host, session, host.virtual(*children))!!
        assertSame(session, first.input)
        assertNull(first.editor)
        assertFalse(first.accepts(child))
        assertEquals(first, target(host, session, host.virtual(child, sibling)))
        assertEquals(pair, host.virtual(child, child.copy(id = "hidden", visible = false)))
        assertEquals(pair, host.virtual(child, child.copy(id = "disabled", enabled = false)))
        assertNull(host.virtual(child, child.copy(id = "other")))
        assertNull(host.virtual(child, null))
        assertNull(host.virtual())
        assertNull(host.virtual(sibling))
        assertNull(host.virtual(child.copy(enabled = false)))
        assertNull(host.virtual(child.copy(visible = false)))
        assertNull(host.virtual(child.copy(id = host.id)))
    }

    @Test fun oversizedHostsAreRejectedWithoutScanningAPrefix() {
        assertNull(host.virtualEditor(7, binding.app, MAX_NUMBER_OF_PREFETCHED_NODES + 1) {
            error("Should not query a large container")
        })
    }

    @Test fun aRetiredConnectionCannotFollowAnEditorIntoAnotherWindowOfTheSameApp() {
        val field = child.copy(focused = true, window = 8)
        binding.observeWindow(8)
        val redirected = treeTarget(8, binding.app, 4, field, binding) { null }!!
        assertFalse(redirected.accepts(field))
        assertFalse(binding.matches(7, binding.app, email))
        val fresh = SkydiveWindows.Binding(8, binding.app)
        assertTrue(treeTarget(8, binding.app, 4, field, fresh) { null }!!.accepts(field))
    }

    @Test fun rejectUnsafeHostsAndEveryUnsafeSiblingEvenWhenNotEditable() {
        for (node in listOf(host.copy(focused = false), host.copy(enabled = false), host.copy(visible = false),
            host.copy(editable = true))) assertNull(node.virtual(child))
        for (node in listOf(host.copy(password = true), host.copy(dataSensitive = true),
            host.copy(inputType = TYPE_CLASS_TEXT or TYPE_TEXT_VARIATION_WEB_PASSWORD),
            host.copy(inputType = TYPE_CLASS_NUMBER or TYPE_NUMBER_VARIATION_PASSWORD),
            host.copy(window = 8), host.copy(app = "other"), host.copy(app = null), host.copy(app = ""))) {
            assertNull(node.virtual(child))
            assertNull(host.virtual(node.copy(id = "text", editable = true)))
            assertNull(host.virtual(child, node.copy(id = "sibling", visible = false)))
        }
        assertNull(target(host.copy(password = true), binding))
        assertNull(target(host.copy(dataSensitive = true), binding))
    }

    @Test fun missingEvidenceKeepsNavigationButCannotCreateABinding() {
        for (field in listOf(null, host, sibling)) {
            val screen = target(field, null)!!
            assertNull(screen.editor)
            assertNull(screen.input)
            assertFalse(screen.accepts(child.copy(focused = true)))
            assertEquals(screen, target(field, binding, pair))
        }
        for (bound in listOf(SkydiveWindows.Binding(8, binding.app, pair),
            SkydiveWindows.Binding(7, "other", pair))) assertNull(target(host, bound, pair)!!.input)
    }

    @Test fun losingEitherIdentityPermanentlyRevokesTheVirtualEditor() {
        for (changed in listOf(null, pair.copy(host = "new host"), pair.copy(child = "new child"))) {
            val session = SkydiveWindows.Binding(7, binding.app, pair)
            val before = target(host, session, pair)!!
            val after = target(host, session, changed)!!
            assertNotEquals(before, after)
            assertNull(after.input)
            assertEquals(after, target(host, session, pair))
            assertFalse(session.matches(7, binding.app, email)) // cannot fall through to a missing tree
            assertNotEquals(before, target(host, SkydiveWindows.Binding(7, binding.app, pair), pair))
        }
        val session = SkydiveWindows.Binding(7, binding.app, pair)
        assertNull(target(null, session, pair)!!.input)
        assertTrue(session.retired)
    }

    @Test fun missingTreeCannotDowngradeAVirtualBindingToKeyboardOnly() {
        val session = SkydiveWindows.Binding(7, binding.app, pair)
        session.retireVirtual()
        assertFalse(session.matches(7, binding.app, TYPE_CLASS_TEXT or TYPE_TEXT_FLAG_CAP_SENTENCES))
        assertNull(target(host, session, pair)!!.input)
        binding.retireVirtual()
        assertTrue(binding.matches(7, binding.app, email))
    }

    @Test fun losingAnUnverifiedOrSensitiveTreeDoesNotGrantKeyboardOnlyInput() {
        val unverified = SkydiveWindows.Binding(7, binding.app, rootless = false)
        assertFalse(unverified.matches(7, binding.app, email))
        assertTrue(binding.matches(7, binding.app, email))
        assertNull(target(host.copy(password = true), binding))
        assertFalse(binding.matches(7, binding.app, email))
    }

    @Test fun staleHostAndChildEvidenceCannotAuthorizeANewField() {
        for (field in listOf(host.copy(id = "other"), host.copy(visible = false), host.copy(enabled = false),
            host.copy(focused = false), host.copy(window = 8), host.copy(app = "other"),
            host.copy(editable = true))) {
            val session = SkydiveWindows.Binding(7, binding.app, pair)
            assertNull(target(field, session, pair)!!.input)
            assertNull(target(host, session, pair)!!.input)
        }
        val direct = target(child.copy(focused = true), binding)!!
        assertNull(direct.input)
        assertFalse(direct.accepts(child))
    }

    @Test fun navigateOnlyWhenTheEditorOffersFieldNavigation() {
        assertEquals(IME_ACTION_NEXT, SkydiveEditor.navigation("Tab", IME_ACTION_NEXT))
        assertEquals(IME_ACTION_NEXT, SkydiveEditor.navigation("tab", IME_FLAG_NAVIGATE_NEXT or IME_ACTION_DONE))
        assertEquals(IME_ACTION_NEXT, SkydiveEditor.navigation("Return", IME_ACTION_NEXT))
        assertEquals(IME_ACTION_PREVIOUS, SkydiveEditor.navigation("Enter", IME_ACTION_PREVIOUS))
        assertNull(SkydiveEditor.navigation("Enter", IME_ACTION_NEXT or IME_FLAG_NO_ENTER_ACTION))
        assertNull(SkydiveEditor.navigation("ctrl+Tab", IME_ACTION_NEXT))
        for (action in listOf(IME_ACTION_SEND, IME_ACTION_GO, IME_ACTION_DONE, IME_ACTION_SEARCH, IME_ACTION_NONE)) {
            assertNull(SkydiveEditor.navigation("Tab", action))
            assertNull(SkydiveEditor.navigation("Enter", action))
        }
    }
}
