package com.example.aiimagegen

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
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
import java.io.File

class MainActivity : AppCompatActivity() {

    private enum class Mode(val label: String) {
        TEXT("Text only"),
        EDGE("Image: edges"),
        DEPTH("Image: depth"),
        FACE("Image: face")
    }

    private var generator: ImageGenerator? = null
    private var sourceBitmap: Bitmap? = null
    private var mode = Mode.TEXT

    private val baseDir: File by lazy { getExternalFilesDir(null)!! }
    // Foundation model files:  <baseDir>/bins/
    private val modelDir: File by lazy { File(baseDir, "bins") }
    // Plugin files:            <baseDir>/plugins/
    private val pluginDir: File by lazy { File(baseDir, "plugins") }

    private lateinit var status: TextView
    private lateinit var sourceView: ImageView

    private val pickImage =
        registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            if (uri != null) loadSource(uri)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val prompt = findViewById<EditText>(R.id.promptInput)
        val spinner = findViewById<Spinner>(R.id.modeSpinner)
        val upload = findViewById<Button>(R.id.uploadButton)
        val generate = findViewById<Button>(R.id.generateButton)
        val result = findViewById<ImageView>(R.id.resultImage)
        sourceView = findViewById(R.id.sourceImage)
        status = findViewById(R.id.statusText)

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

        generate.setOnClickListener {
            val text = prompt.text.toString().trim()
            if (text.isEmpty()) {
                status.text = "Type a prompt first."
                return@setOnClickListener
            }
            if (!modelDir.exists()) {
                status.text = "Model not found. Copy it to:\n${modelDir.absolutePath}"
                return@setOnClickListener
            }
            val src = sourceBitmap
            if (mode != Mode.TEXT && src == null) {
                status.text = "Upload an image first, or choose Text only."
                return@setOnClickListener
            }

            generate.isEnabled = false
            upload.isEnabled = false
            status.text = "Generating... (can take a while)"

            lifecycleScope.launch {
                try {
                    val bitmap = withContext(Dispatchers.Default) {
                        val gen = generator ?: buildGenerator().also { generator = it }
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
                    result.setImageBitmap(bitmap)
                    status.text = "Done"
                } catch (e: Exception) {
                    status.text = "Error: ${e.message}"
                } finally {
                    generate.isEnabled = true
                    upload.isEnabled = true
                }
            }
        }

        status.text = "Plugin files go in:\n${pluginDir.absolutePath}"
    }

    private fun loadSource(uri: Uri) {
        try {
            val bmp = contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it) }
                ?: throw IllegalStateException("Could not read image")
            // Keep it small: the model works at about 512 px.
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

    private fun pluginPath(name: String): String? =
        File(pluginDir, name).takeIf { it.exists() }?.absolutePath

    private fun base(path: String): BaseOptions =
        BaseOptions.builder().setModelAssetPath(path).build()

    /** Builds the generator with every plugin whose files are present on the phone. */
    private fun buildGenerator(): ImageGenerator {
        val options = ImageGeneratorOptions.builder()
            .setImageGeneratorModelDirectory(modelDir.absolutePath)
            .build()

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

    override fun onDestroy() {
        generator?.close()
        super.onDestroy()
    }
}
