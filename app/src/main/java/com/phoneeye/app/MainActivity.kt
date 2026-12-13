package com.phoneeye.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.Locale

class MainActivity : AppCompatActivity() {
    private lateinit var preview: PreviewView
    private lateinit var out: TextView
    private var capture: ImageCapture? = null
    private var tts: TextToSpeech? = null
    private var ruOk = false
    private var busy = false

    private val labeler by lazy {
        ImageLabeling.getClient(ImageLabelerOptions.DEFAULT_OPTIONS)
    }
    private val recognizer by lazy {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }
    private val translator by lazy {
        Translation.getClient(
            TranslatorOptions.Builder()
                .setSourceLanguage(TranslateLanguage.ENGLISH)
                .setTargetLanguage(TranslateLanguage.RUSSIAN)
                .build()
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        preview = PreviewView(this)
        root.addView(preview, LinearLayout.LayoutParams(-1, 0, 1f))
        val b1 = Button(this)
        b1.text = "Bu nima?"
        b1.setOnClickListener { shoot(false) }
        root.addView(b1)
        val b2 = Button(this)
        b2.text = "Matnni o'qi"
        b2.setOnClickListener { shoot(true) }
        root.addView(b2)
        out = TextView(this)
        out.setPadding(32, 16, 32, 16)
        out.text = "Kamerani narsaga tuting va tugmani bosing"
        val sv = ScrollView(this)
        sv.addView(out)
        root.addView(sv, LinearLayout.LayoutParams(-1, 420))
        setContentView(root)

        tts = TextToSpeech(this) { st ->
            if (st == TextToSpeech.SUCCESS) {
                val r = tts?.setLanguage(Locale("ru", "RU"))
                ruOk = r != null && r >= TextToSpeech.LANG_AVAILABLE
                if (!ruOk) out.text = "Telefonda ruscha ovoz yo'q"
            }
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            == PackageManager.PERMISSION_GRANTED
        ) {
            startCamera()
        } else {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CAMERA), 1)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            out.text = "Kamera ruxsati berilmadi"
        }
    }

    private fun startCamera() {
        val f = ProcessCameraProvider.getInstance(this)
        f.addListener({
            try {
                val p = f.get()
                val pv = Preview.Builder().build()
                pv.setSurfaceProvider(preview.surfaceProvider)
                val cap = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .build()
                p.unbindAll()
                p.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, pv, cap)
                capture = cap
            } catch (e: Throwable) {
                out.text = "Kamera xatosi: $e"
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun shoot(readText: Boolean) {
        val c = capture
        if (c == null) {
            out.text = "Kamera tayyor emas"
            return
        }
        if (busy) return
        busy = true
        out.text = "Ko'ryapman..."
        c.takePicture(
            ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(image: ImageProxy) {
                    try {
                        val input = try {
                            InputImage.fromBitmap(image.toBitmap(), image.imageInfo.rotationDegrees)
                        } finally {
                            image.close()
                        }
                        if (readText) doText(input) else doLabels(input)
                    } catch (e: Throwable) {
                        fail(e)
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    fail(exception)
                }
            }
        )
    }

    private fun doLabels(input: InputImage) {
        labeler.process(input)
            .addOnSuccessListener { labels ->
                val top = labels.filter { it.confidence > 0.5f }.take(4).map { it.text }
                if (top.isEmpty()) {
                    out.text = "Hech narsani aniqlay olmadim"
                    speak("Ничего не распознал")
                    busy = false
                    return@addOnSuccessListener
                }
                val en = top.joinToString(", ")
                translateRu(en) { ru ->
                    out.text = "Inglizcha: $en\n\nRuscha: $ru"
                    speak("Я вижу: $ru")
                    busy = false
                }
            }
            .addOnFailureListener { fail(it) }
    }

    private fun doText(input: InputImage) {
        recognizer.process(input)
            .addOnSuccessListener { r ->
                val t = r.text.trim().replace("\n", " ").take(300)
                if (t.isEmpty()) {
                    out.text = "Matn topilmadi"
                    speak("Текст не найден")
                    busy = false
                    return@addOnSuccessListener
                }
                translateRu(t) { ru ->
                    out.text = "Matn: $t\n\nRuscha: $ru"
                    speak(ru)
                    busy = false
                }
            }
            .addOnFailureListener { fail(it) }
    }

    private fun translateRu(text: String, done: (String) -> Unit) {
        translator.downloadModelIfNeeded(DownloadConditions.Builder().build())
            .addOnSuccessListener {
                translator.translate(text)
                    .addOnSuccessListener { done(it) }
                    .addOnFailureListener { fail(it) }
            }
            .addOnFailureListener {
                out.text = "Tarjima modeli yuklanmadi (internet kerak): $it"
                busy = false
            }
    }

    private fun speak(s: String) {
        if (ruOk) {
            tts?.speak(s, TextToSpeech.QUEUE_FLUSH, null, "pe")
        } else {
            out.append("\n(ruscha ovoz yo'q)")
        }
    }

    private fun fail(e: Throwable) {
        busy = false
        out.text = "Xato: $e"
    }

    override fun onDestroy() {
        tts?.stop()
        tts?.shutdown()
        super.onDestroy()
    }
}
