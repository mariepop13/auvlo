package io.github.mariepop13.auvlo.skydive

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.inputmethod.InputConnection
import android.view.inputmethod.EditorInfo
import android.widget.*
import android.text.Editable
import android.text.TextWatcher
import io.github.mariepop13.auvlo.R
import kotlin.math.roundToInt

internal fun Context.px(n: Int) = (resources.displayMetrics.density * n).roundToInt()
internal fun Context.canDictate() = checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
    PackageManager.PERMISSION_GRANTED

internal const val ENTER_TO_SEND = "text_enter_to_send"

internal fun sendOnEnter(enabled: Boolean, shift: Boolean, repeat: Int, down: Boolean) =
    enabled && !shift && repeat == 0 && down

/** Audio stays with the on-device recognizer. Only a manual send submits text. */
@android.annotation.SuppressLint("ViewConstructor") // Built only by the two session surfaces.
internal class TextComposer(
    ctx: Context,
    private val requestMic: () -> Unit,
    private val listening: (Boolean) -> Unit = {},
    private val submit: (String) -> Unit,
) : LinearLayout(ctx) {
    private var recognizer: SpeechRecognizer? = null
    private var busy = false
    private val enterToSend = ctx.getSharedPreferences("setup", Context.MODE_PRIVATE).getBoolean(ENTER_TO_SEND, true)
    private val field = object : EditText(ctx) {
        override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
            val connection = super.onCreateInputConnection(outAttrs)
            // Multiline editors normally suppress the action key. Keep wrapping and pasted newlines.
            if (enterToSend) outAttrs.imeOptions = outAttrs.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION.inv()
            return connection
        }
    }.apply {
        setHint(R.string.text_hint)
        setHintTextColor(0xffadc6d3.toInt())
        setTextColor(Color.WHITE)
        textSize = 16f
        background = null
        maxLines = 3
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or
            InputType.TYPE_TEXT_FLAG_MULTI_LINE
        filters = arrayOf(InputFilter.LengthFilter(8192))
        imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or
            (if (enterToSend) EditorInfo.IME_ACTION_SEND else EditorInfo.IME_ACTION_NONE)
        importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        isSaveEnabled = false
        setPadding(ctx.px(10), ctx.px(8), 0, ctx.px(8))
    }
    private fun icon(res: Int, title: Int) = ImageButton(context).apply {
        setImageResource(res)
        contentDescription = context.getString(title)
        setBackgroundResource(android.R.drawable.list_selector_background)
        filterTouchesWhenObscured = true
    }
    private val mic = icon(R.drawable.ic_text_mic, R.string.text_mic)
    private val send = icon(R.drawable.ic_text_send, R.string.text_send)

    init {
        gravity = Gravity.CENTER_VERTICAL
        background = GradientDrawable().apply {
            cornerRadius = ctx.px(26).toFloat()
            setColor(0xff0c2636.toInt())
            setStroke(ctx.px(1), 0xff458792.toInt())
        }
        val pad = ctx.px(4)
        setPadding(pad, pad, pad, pad)
        addView(field, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        for (button in listOf(mic, send)) addView(button, ctx.px(48), ctx.px(48))
        field.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) = update()
        })
        send.setOnClickListener {
            if (!busy && recognizer == null && field.text.isNotBlank()) submit(field.text.toString().trim())
        }
        field.setOnEditorActionListener { _, action, event ->
            if (enterToSend && event == null && action == EditorInfo.IME_ACTION_SEND) {
                if (send.isEnabled) send.performClick()
                true
            } else false
        }
        field.setOnKeyListener { _, code, event ->
            if (!enterToSend || event.isShiftPressed ||
                (code != KeyEvent.KEYCODE_ENTER && code != KeyEvent.KEYCODE_NUMPAD_ENTER)) {
                false
            } else {
                if (send.isEnabled && sendOnEnter(enterToSend, event.isShiftPressed,
                        event.repeatCount, event.action == KeyEvent.ACTION_DOWN)) send.performClick()
                true
            }
        }
        mic.setOnClickListener {
            val active = recognizer
            when {
                active != null -> {
                    mic.isEnabled = false
                    runCatching { active.stopListening() }.onFailure { fail() }
                }
                !ctx.canDictate() -> requestMic()
                else -> dictate()
            }
        }
        update()
    }

    fun focus() {
        field.requestFocus()
        field.post {
            if (field.isAttachedToWindow) field.windowInsetsController?.show(android.view.WindowInsets.Type.ime())
        }
    }

    fun pending(value: Boolean) {
        busy = value
        update()
    }

    fun draft() = field.text.toString()
    fun restoreDraft(text: String) {
        if (field.text.isNotEmpty()) return
        field.setText(text)
        field.setSelection(field.length())
    }
    fun clearDraft() = field.text.clear()

    private fun update() {
        val recording = recognizer != null
        send.isEnabled = !busy && !recording && field.text.isNotBlank()
        send.alpha = if (send.isEnabled) 1f else .35f
        mic.isEnabled = !busy
        mic.setImageResource(if (recording) R.drawable.ic_text_stop else R.drawable.ic_text_mic)
        mic.contentDescription = context.getString(if (recording) R.string.text_listening else R.string.text_mic)
        mic.setColorFilter(if (recording) 0xffff9797.toInt() else 0xff77efe7.toInt())
        field.isEnabled = !busy && !recording
    }

    private val timeout = Runnable { fail() }
    private fun fail() {
        cancel()
        Toast.makeText(context, R.string.text_retry, Toast.LENGTH_SHORT).show()
    }

    fun cancel() {
        removeCallbacks(timeout)
        val old = recognizer ?: return
        recognizer = null
        runCatching { old.cancel() }
        old.destroy()
        listening(false)
        update()
    }

    override fun onDetachedFromWindow() {
        cancel()
        super.onDetachedFromWindow()
    }

    fun dictate() {
        if (!isAttachedToWindow || recognizer != null || busy || !context.canDictate()) return
        if (!SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) {
            Toast.makeText(context, R.string.text_unavailable, Toast.LENGTH_LONG).show()
            return
        }
        val start = field.selectionStart.coerceAtLeast(0)
        val end = field.selectionEnd.coerceAtLeast(start)
        try {
            val engine = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            recognizer = engine
            engine.setRecognitionListener(object : RecognitionListener {
                override fun onResults(results: Bundle?) {
                    if (recognizer !== engine) return
                    val words = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()?.trim()
                    if (words.isNullOrEmpty()) return fail()
                    cancel()
                    val draft = field.text
                    val result = dictationInsertion(draft.toString(), start, end, words)
                    if (result == null) {
                        Toast.makeText(context, R.string.text_too_long, Toast.LENGTH_SHORT).show()
                    } else {
                        draft.replace(start, end, result)
                        field.setSelection(start + result.length)
                    }
                    focus()
                }
                override fun onError(error: Int) { if (recognizer === engine) fail() }
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onPartialResults(results: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            update()
            listening(true)
            postDelayed(timeout, 30000)
            engine.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            })
        } catch (_: RuntimeException) { fail() }
    }
}

internal fun dictationInsertion(text: String, start: Int, end: Int, words: String): String? {
    if (start !in 0..text.length || end !in start..text.length) return null
    val prefix = if (start > 0 && !text[start - 1].isWhitespace()) " " else ""
    val suffix = if (end < text.length && text[end].isLetterOrDigit()) " " else ""
    return (prefix + words + suffix).takeIf { text.length - (end - start) + it.length <= 8192 }
}
