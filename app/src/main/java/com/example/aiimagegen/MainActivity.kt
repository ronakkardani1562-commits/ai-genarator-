package com.example.aiimagegen

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.Spinner
import android.widget.TextView
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.mediapipe.framework.image.BitmapExtractor
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.imagegenerator.ImageGenerator
import com.google.mediapipe.tasks.vision.imagegenerator.ImageGenerator.ConditionOptions
import com.google.mediapipe.tasks.vision.imagegenerator.ImageGenerator.ConditionOptions.ConditionType
import com.google.mediapipe.tasks.vision.imagegenerator.ImageGenerator.ImageGeneratorOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.util.zip.ZipInputStream

class MainActivity : AppCompatActivity() {

    private enum class Mode(val label: String) {
        TEXT("Text only"),
        EDGE("Image: edges"),
        DEPTH("Image: depth"),
        FACE("Image: face")
    }

    private var generator: ImageGenerator? = null
    private var generatorUsesLora = false
    private var sourceBitmap: Bitmap? = null
    private var mode = Mode.TEXT

    private val baseDir: File by lazy { getExternalFilesDir(null)!! }
    private val modelDir: File by lazy { File(baseDir, "bins") }       // foundation model
    private val pluginDir: File by lazy { File(baseDir, "plugins") }   // condition plugins
    private val loraDir: File by lazy { File(baseDir, "lora") }        // LoRA weights

    private lateinit var status: TextView
    private lateinit var sourceView: ImageView
    private lateinit var resultView: ImageView
    private lateinit var useLora: CheckBox
    private lateinit var allButtons: List<Button>

    // ---- file pickers ----------------------------------------------------

    private val pickImage =
        registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            if (uri != null) loadSource(uri)
        }

    private val pickModelZip =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) importModelZip(uri)
        }

    private val pickPlugins =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isNotEmpty()) importPlugins(uris)
        }

    private val pickLora =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) importLora(uri)
        }

    // ---- lifecycle -------------------------------------------------------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val prompt = findViewById<EditText>(R.id.promptInput)
        val spinner = findViewById<Spinner>(R.id.modeSpinner)
        val upload = findViewById<Button>(R.id.uploadButton)
        val generate = findViewById<Button>(R.id.generateButton)
        val importModel = findViewById<Button>(R.id.importModelButton)
        val importPlugins = findViewById<Button>(R.id.importPluginsButton)
        val importLora = findViewById<Button>(R.id.importLoraButton)
        useLora = findViewById(R.id.useLoraCheck)
        resultView = findViewById(R.id.resultImage)
        sourceView = findViewById(R.id.sourceImage)
        status = findViewById(R.id.statusText)
        allButtons = listOf(upload, generate, importModel, importPlugins, importLora)

        spinner.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item, Mode.values().map { it.label }
        )
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                mode = Mode.values()[pos]
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }

        upload.setOnClickListener {
            pickImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }
        importModel.setOnClickListener { pickModelZip.launch(arrayOf("*/*")) }
        importPlugins.setOnClickListener { pickPlugins.launch(arrayOf("*/*")) }
        importLora.setOnClickListener { pickLora.launch(arrayOf("*/*")) }

        generate.setOnClickListener {
            val text = prompt.text.toString().trim()
            if (text.isEmpty()) {
                status.text = "Type a prompt first."
                return@setOnClickListener
            }
            if (!hasModel()) {
                status.text = "No model yet. Tap \"Import model\" and choose sd15-mediapipe.zip."
                return@setOnClickListener
            }
            val src = sourceBitmap
            if (mode != Mode.TEXT && src == null) {
                status.text = "Upload an image first, or choose Text only."
                return@setOnClickListener
            }
            val wantLora = useLora.isChecked
            if (wantLora && loraFile() == null) {
                status.text = "No LoRA file yet. Tap \"Import LoRA\" or untick Use LoRA."
                return@setOnClickListener
            }
            // Rebuild the generator if the LoRA setting changed.
            if (generator != null && generatorUsesLora != wantLora) {
                generator?.close()
                generator = null
            }

            setBusy(true)
            status.text = "Generating... (can take a while)"

            lifecycleScope.launch {
                try {
                    val bitmap = withContext(Dispatchers.Default) {
                        val gen = generator ?: buildGenerator(wantLora).also {
                            generator = it
                            generatorUsesLora = wantLora
                        }
                        val seed = (0..9999).random()
                        val out = if (mode == Mode.TEXT) {
                            gen.generate(text, 20, seed)
                        } else {
                            val type = when (mode) {
                                Mode.EDGE -> ConditionType.EDGE
                                Mode.DEPTH -> ConditionType.DEPTH
                                else -> ConditionType.FACE
                            }
                            gen.generate(text, BitmapImageBuilder(src!!).build(), type, 20, seed)
                        }
                        BitmapExtractor.extract(out.generatedImage())
                    }
                    resultView.setImageBitmap(bitmap)
                    status.text = "Done"
                } catch (e: Exception) {
                    status.text = "Error: ${e.message}"
                } finally {
                    setBusy(false)
                }
            }
        }

        showSummary()
    }

    override fun onDestroy() {
        generator?.close()
        super.onDestroy()
    }

    // ---- helpers ---------------------------------------------------------

    private fun setBusy(busy: Boolean) = allButtons.forEach { it.isEnabled = !busy }

    private fun hasModel(): Boolean = (modelDir.listFiles()?.size ?: 0) > 0

    private fun loraFile(): File? = loraDir.listFiles()?.firstOrNull { it.isFile }

    private fun resetGenerator() {
        generator?.close()
        generator = null
    }

    private fun showSummary() {
        val plugins = pluginDir.listFiles()?.map { it.name }?.sorted().orEmpty()
        status.text = buildString {
            append("Model: ").append(if (hasModel()) "installed" else "not installed").append('\n')
            append("Plugins: ").append(if (plugins.isEmpty()) "none" else plugins.joinToString()).append('\n')
            append("LoRA: ").append(loraFile()?.name ?: "none")
        }
    }

    private fun displayName(uri: Uri): String {
        contentResolver.query(uri, null, null, null, null)?.use { c ->
            val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (i >= 0 && c.moveToFirst()) return c.getString(i)
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "file"
    }

    // ---- importing -------------------------------------------------------

    /** Unpacks sd15-mediapipe.zip into the bins folder (flat), replacing any old model. */
    private fun importModelZip(uri: Uri) {
        setBusy(true)
        status.text = "Importing model... this takes a few minutes. Keep the app open."
        lifecycleScope.launch {
            try {
                val count = withContext(Dispatchers.IO) {
                    val tmp = File(baseDir, "bins_tmp")
                    tmp.deleteRecursively()
                    tmp.mkdirs()
                    var n = 0
                    ZipInputStream(BufferedInputStream(contentResolver.openInputStream(uri)!!)).use { zis ->
                        var entry = zis.nextEntry
                        while (entry != null) {
                            val name = File(entry.name).name
                            if (!entry.isDirectory && name.isNotEmpty() &&
                                !entry.name.startsWith("__MACOSX") && !name.startsWith("._")
                            ) {
                                File(tmp, name).outputStream().use { zis.copyTo(it) }
                                n++
                                if (n % 25 == 0) {
                                    val done = n
                                    runOnUiThread { status.text = "Importing model... $done files" }
                                }
                            }
                            zis.closeEntry()
                            entry = zis.nextEntry
                        }
                    }
                    if (n == 0) {
                        tmp.deleteRecursively()
                        throw IllegalStateException("No files found in that zip")
                    }
                    modelDir.deleteRecursively()
                    tmp.renameTo(modelDir)
                    n
                }
                resetGenerator()
                showSummary()
                status.text = "Model imported ($count files).\n" + status.text
            } catch (e: Exception) {
                status.text = "Import failed: ${e.message}\n(Check free storage: it needs about 4 GB.)"
            } finally {
                setBusy(false)
            }
        }
    }

    /** Copies plugin files (.tflite / .task) into the plugins folder, keeping their names. */
    private fun importPlugins(uris: List<Uri>) {
        setBusy(true)
        status.text = "Importing plugin files..."
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    pluginDir.mkdirs()
                    for (u in uris) {
                        val name = displayName(u)
                        contentResolver.openInputStream(u)!!.use { input ->
                            File(pluginDir, name).outputStream().use { input.copyTo(it) }
                        }
                    }
                }
                resetGenerator()
                showSummary()
            } catch (e: Exception) {
                status.text = "Import failed: ${e.message}"
            } finally {
                setBusy(false)
            }
        }
    }

    /** Copies one LoRA weights file into the lora folder (replaces any previous one). */
    private fun importLora(uri: Uri) {
        setBusy(true)
        status.text = "Importing LoRA..."
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    loraDir.deleteRecursively()
                    loraDir.mkdirs()
                    contentResolver.openInputStream(uri)!!.use { input ->
                        File(loraDir, displayName(uri)).outputStream().use { input.copyTo(it) }
                    }
                }
                resetGenerator()
                useLora.isChecked = true
                showSummary()
            } catch (e: Exception) {
                status.text = "Import failed: ${e.message}"
            } finally {
                setBusy(false)
            }
        }
    }

    // ---- source image ----------------------------------------------------

    private fun loadSource(uri: Uri) {
        try {
            val bmp = contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it) }
                ?: throw IllegalStateException("Could not read image")
            val scale = 512f / maxOf(bmp.width, bmp.height)
            val scaled = if (scale < 1f) {
                Bitmap.createScaledBitmap(
                    bmp, (bmp.width * scale).toInt(), (bmp.height * scale).toInt(), true
                )
            } else bmp
            sourceBitmap = scaled.copy(Bitmap.Config.ARGB_8888, false)
            sourceView.setImageBitmap(sourceBitmap)
            status.text = "Image loaded. Pick a mode and tap Generate."
        } catch (e: Exception) {
            status.text = "Error loading image: ${e.message}"
        }
    }

    // ---- generator -------------------------------------------------------

    private fun pluginPath(name: String): String? =
        File(pluginDir, name).takeIf { it.exists() }?.absolutePath

    private fun base(path: String): BaseOptions =
        BaseOptions.builder().setModelAssetPath(path).build()

    /** Builds the generator with the model, optional LoRA, and every plugin present. */
    private fun buildGenerator(withLora: Boolean): ImageGenerator {
        val ob = ImageGeneratorOptions.builder()
            .setImageGeneratorModelDirectory(modelDir.absolutePath)
        if (withLora) loraFile()?.let { ob.setLoraWeightsFilePath(it.absolutePath) }
        val options = ob.build()

        val cond = ConditionOptions.builder()
        var anyPlugin = false

        pluginPath("canny_edge_plugin.tflite")?.let { plugin ->
            cond.setEdgeConditionOptions(
                ConditionOptions.EdgeConditionOptions.builder()
                    .setThreshold1(100.0f)
                    .setThreshold2(100.0f)
                    .setApertureSize(3)
                    .setL2Gradient(false)
                    .setPluginModelBaseOptions(base(plugin))
                    .build()
            )
            anyPlugin = true
        }

        val depthModel = pluginPath("depth_model.tflite")
        val depthPlugin = pluginPath("depth_plugin.tflite")
        if (depthModel != null && depthPlugin != null) {
            cond.setDepthConditionOptions(
                ConditionOptions.DepthConditionOptions.builder()
                    .setDepthModelBaseOptions(base(depthModel))
                    .setPluginModelBaseOptions(base(depthPlugin))
                    .build()
            )
            anyPlugin = true
        }

        val faceModel = pluginPath("face_landmarker.task")
        val facePlugin = pluginPath("face_landmark_plugin.tflite")
        if (faceModel != null && facePlugin != null) {
            cond.setFaceConditionOptions(
                ConditionOptions.FaceConditionOptions.builder()
                    .setFaceModelBaseOptions(base(faceModel))
                    .setPluginModelBaseOptions(base(facePlugin))
                    .setMinFaceDetectionConfidence(0.3f)
                    .setMinFacePresenceConfidence(0.3f)
                    .build()
            )
            anyPlugin = true
        }

        return if (anyPlugin) {
            ImageGenerator.createFromOptions(this, options, cond.build())
        } else {
            ImageGenerator.createFromOptions(this, options)
        }
    }
}
