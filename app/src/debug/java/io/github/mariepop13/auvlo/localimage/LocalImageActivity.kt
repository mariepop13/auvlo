package io.github.mariepop13.auvlo.localimage

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.widget.ImageView
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.widget.Button
import android.widget.LinearLayout
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.TextView
import kotlinx.coroutines.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.math.roundToInt

private const val CHOOSE_IMAGE = 17
private const val IMPORT_MODEL = 18
private const val MAX_FILE_BYTES = 12 * 1024 * 1024
private const val MAX_IMAGE_SIDE = 1_536

class LocalImageActivity : Activity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var running: Job? = null
    private val imageReader by lazy { LocalImageReader(this) }
    private var photoPickerOpen = false
    private var uri: Uri? = null
    private var reading: ChosenReading = ChosenReading.Abstained
    private lateinit var result: TextView
    private lateinit var analyze: Button
    private lateinit var confirm: Button
    private lateinit var modelButton: Button
    private lateinit var modelState: TextView
    private lateinit var preview: ImageView
    private val model get() = File(filesDir, MODEL_NAME)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val intro = TextView(this).apply {
            text = "Read a visible status on this device. Android may need a connection to open a photo saved online."
        }
        modelState = TextView(this).apply {
            text = modelLabel()
            accessibilityLiveRegion = android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        preview = ImageView(this).apply {
            visibility = android.view.View.GONE
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = "Selected photo preview"
        }
        result = TextView(this).apply {
            text = "No photo selected."
            pilotResultPanel()
            accessibilityLiveRegion = android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val choose = Button(this).apply {
            text = "Choose a photo"
            pilotAction(primary = true)
            filterTouchesWhenObscured = true
            setOnClickListener { if (running?.isActive != true) openPhotoPicker() }
        }
        val chooseLocal = Button(this).apply {
            text = "Files on this device"
            pilotAction()
            setOnClickListener { if (running?.isActive != true) openLocalFiles() }
        }
        analyze = Button(this).apply {
            text = "Analyze on device"
            pilotAction()
            filterTouchesWhenObscured = true
            isEnabled = false
            setOnClickListener { analyzeSelection() }
        }
        confirm = Button(this).apply {
            text = "Confirm this status"
            pilotAction()
            filterTouchesWhenObscured = true
            isEnabled = false
            setOnClickListener {
                reading = reading.confirmByUser()
                showReading()
            }
        }
        modelButton = Button(this).apply {
            text = if (model.isFile) "Replace local model" else "Import Gemma 4 E2B model"
            pilotAction()
            setOnClickListener { if (running?.isActive != true) openModelPicker() }
        }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val inset = (16 * resources.displayMetrics.density).roundToInt()
            setPadding(inset, inset, inset, inset)
            listOf(intro, chooseLocal, modelState, modelButton, analyze, result, confirm, preview).forEach {
                addView(it, LinearLayout.LayoutParams(MATCH_PARENT, if (it === preview) pilotDp(154) else WRAP_CONTENT).apply {
                    if (it !== intro) topMargin = inset / 2
                })
            }
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val inset = (16 * resources.displayMetrics.density).roundToInt()
            setPadding(inset, inset / 2, inset, inset / 4)
            addView(Button(context).apply {
                text = "Back"
                pilotAction()
                setOnClickListener { finish() }
            }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            addView(context.pilotHeaderLabel("Read a photo locally"))
            choose.minimumHeight = (48 * resources.displayMetrics.density).roundToInt()
            addView(choose, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        showPilotWindow(header, layout)
    }

    @Suppress("DEPRECATION")
    private fun openPhotoPicker() {
        try {
            photoPickerOpen = true
            startActivityForResult(Intent(MediaStore.ACTION_PICK_IMAGES).setType("image/*"), CHOOSE_IMAGE)
        } catch (_: ActivityNotFoundException) {
            openLocalFiles()
        }
    }

    @Suppress("DEPRECATION")
    private fun openLocalFiles() {
        val pick = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
            putExtra(Intent.EXTRA_LOCAL_ONLY, true)
        }
        try {
            photoPickerOpen = true
            startActivityForResult(pick, CHOOSE_IMAGE)
        } catch (_: ActivityNotFoundException) {
            photoPickerOpen = false
            result.text = "Android’s file picker is unavailable."
        }
    }

    @Deprecated("Uses Android image pickers without a persisted grant.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == CHOOSE_IMAGE) photoPickerOpen = false
        if (resultCode != RESULT_OK) return
        if (requestCode == IMPORT_MODEL) {
            data?.data?.takeIf { it.scheme == "content" }?.let(::importModel)
            return
        }
        if (requestCode != CHOOSE_IMAGE) return
        uri = data?.data?.takeIf { it.scheme == "content" }
        preview.setImageDrawable(null)
        preview.visibility = android.view.View.GONE
        reading = ChosenReading.Abstained
        analyze.isEnabled = uri != null && model.isFile
        confirm.isEnabled = false
        result.text = if (uri == null) "Photo unavailable." else if (model.isFile) "Photo selected." else "Photo selected. Import Gemma 4 E2B to analyze it."
    }

    private fun analyzeSelection() {
        if (running?.isActive == true) {
            running?.cancel()
            return
        }
        val chosen = uri ?: return
        if (!model.isFile) return
        reading = ChosenReading.Abstained
        confirm.isEnabled = false
        analyze.text = "Cancel"
        result.text = "Reading the selected photo…"
        running = scope.launch {
            try {
                val image = withContext(Dispatchers.IO) { boundedPng(chosen) }
                try {
                    preview.setImageBitmap(android.graphics.BitmapFactory.decodeByteArray(image, 0, image.size))
                    preview.visibility = android.view.View.VISIBLE
                    reading = imageReader.read(model, image)
                } finally {
                    image.fill(0)
                }
                showReading()
            } catch (cancelled: CancellationException) {
                result.text = "Reading canceled."
                throw cancelled
            } catch (_: LocalImageTooWarm) {
                result.text = "The device is too warm. Let it cool down before reading a photo."
            } catch (failure: LocalEngineUnavailable) {
                result.text = failure.reason.userMessage
            } catch (_: IOException) {
                result.text = "Couldn’t open this photo. Save it to the device and try Files on this device."
            } catch (_: Exception) {
                result.text = "Couldn’t read this photo. Check the image, the model and the device temperature."
            } finally {
                analyze.text = "Analyze on device"
            }
        }
    }

    private fun showReading() {
        val status = when (val value = reading) {
            ChosenReading.Abstained -> null
            is ChosenReading.Estimate -> value.status
            is ChosenReading.UserConfirmed -> value.status
        }
        result.text = when {
            status == null -> "Auvie couldn’t determine a clear status."
            reading is ChosenReading.UserConfirmed -> "Status confirmed: ${status.label()}"
            else -> "Estimated status: ${status.label()}. Check the original photo."
        }
        confirm.isEnabled = reading is ChosenReading.Estimate
    }

    @Suppress("DEPRECATION")
    private fun openModelPicker() {
        try {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
                putExtra(Intent.EXTRA_LOCAL_ONLY, true)
            }, IMPORT_MODEL)
        } catch (_: ActivityNotFoundException) {
            result.text = "Android’s file picker is unavailable."
        }
    }

    private fun importModel(source: Uri) {
        analyze.isEnabled = false
        confirm.isEnabled = false
        modelButton.isEnabled = false
        reading = ChosenReading.Abstained
        result.text = "Importing and checking the Gemma 4 E2B file…"
        running = scope.launch {
            try {
                withContext(Dispatchers.IO) { importVerifiedModel(contentResolver, source, model) }
                result.text = "Gemma 4 E2B is ready."
            } catch (cancelled: CancellationException) {
                result.text = "Model import canceled."
                throw cancelled
            } catch (_: Exception) {
                result.text = "Couldn’t import the model. Check the file is Gemma 4 E2B and there is enough free space."
            } finally {
                modelButton.text = if (model.isFile) "Replace local model" else "Import Gemma 4 E2B model"
                modelButton.isEnabled = true
                modelState.text = modelLabel()
                analyze.isEnabled = uri != null && model.isFile
            }
        }
    }

    private fun modelLabel() = if (model.isFile) "Model: Gemma 4 E2B" else "Model: not imported"

    private fun Status.label() = when (this) {
        Status.DRAFT -> "Draft"
        Status.PENDING -> "Pending"
        Status.DELIVERED -> "Delivered"
        Status.UNKNOWN -> "Unknown"
    }

    private suspend fun boundedPng(chosen: Uri): ByteArray {
        val original = checkNotNull(contentResolver.openInputStream(chosen)).use { source ->
            ByteArrayOutputStream().use { output ->
                val buffer = ByteArray(32 * 1024)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = source.read(buffer)
                    if (count < 0) break
                    require(output.size() + count <= MAX_FILE_BYTES)
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
        }
        try {
            val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(original))) { decoder, info, _ ->
                require(!info.isAnimated)
                val width = info.size.width
                val height = info.size.height
                require(width in 1..32_768 && height in 1..32_768)
                val scale = (MAX_IMAGE_SIDE.toDouble() / maxOf(width, height)).coerceAtMost(1.0)
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetSize((width * scale).roundToInt().coerceAtLeast(1),
                    (height * scale).roundToInt().coerceAtLeast(1))
            }
            return try {
                ByteArrayOutputStream().use {
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                    it.toByteArray()
                }
            } finally {
                bitmap.recycle()
            }
        } finally {
            original.fill(0)
        }
    }

    override fun onStop() {
        running?.cancel()
        if (!photoPickerOpen) imageReader.close()
        super.onStop()
    }

    override fun onDestroy() {
        uri = null
        imageReader.close()
        scope.cancel()
        super.onDestroy()
    }
}
