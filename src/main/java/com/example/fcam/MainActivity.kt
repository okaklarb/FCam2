package com.example.fcam

import android.Manifest
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.os.Bundle
import android.provider.MediaStore
import android.util.Size
import android.view.Gravity
import android.view.MotionEvent
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.AspectRatio
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import java.util.concurrent.Executors
import kotlin.math.pow
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    private lateinit var previewView: PreviewView
    private lateinit var status: TextView
    private lateinit var zoomBar: SeekBar
    private lateinit var evBar: SeekBar
    private lateinit var modeBtn: Button
    private var imageCapture: ImageCapture? = null
    private var camera: Camera? = null
    private var burst = true
    private var busy = false
    private val burstN = 6
    private val worker = Executors.newSingleThreadExecutor()
    private var evMin = 0

    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) startCamera() else status.text = "Нет доступа к камере"
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        previewView = PreviewView(this)
        status = TextView(this).apply { setTextColor(Color.WHITE); setPadding(dp(12), dp(24), dp(12), 0) }
        zoomBar = SeekBar(this).apply { max = 100 }
        evBar = SeekBar(this)
        modeBtn = Button(this)
        val shutter = Button(this).apply { text = "СНИМОК" }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            addView(modeBtn)
            addView(shutter)
        }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), 0, dp(16), dp(32))
            addView(TextView(context).apply { text = "Зум"; setTextColor(Color.WHITE) })
            addView(zoomBar)
            addView(TextView(context).apply { text = "Яркость (EV)"; setTextColor(Color.WHITE) })
            addView(evBar)
            addView(row)
        }
        root.addView(previewView, FrameLayout.LayoutParams(-1, -1))
        root.addView(status, FrameLayout.LayoutParams(-2, -2, Gravity.TOP))
        root.addView(panel, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        setContentView(root)

        updateModeText()
        modeBtn.setOnClickListener { burst = !burst; updateModeText() }
        shutter.setOnClickListener { takePhoto() }

        zoomBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) {
                camera?.cameraControl?.setLinearZoom(p / 100f)
            }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })
        evBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) {
                camera?.cameraControl?.setExposureCompensationIndex(p + evMin)
            }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })
        previewView.setOnTouchListener { v, ev ->
            if (ev.action == MotionEvent.ACTION_UP) {
                val pt = previewView.meteringPointFactory.createPoint(ev.x, ev.y)
                camera?.cameraControl?.startFocusAndMetering(FocusMeteringAction.Builder(pt).build())
                v.performClick()
            }
            true
        }
        permission.launch(Manifest.permission.CAMERA)
    }

    private fun updateModeText() {
        modeBtn.text = if (burst) "Серия $burstN кадров" else "1 кадр"
        status.text = "Режим: " + modeBtn.text
    }

    private fun startCamera() {
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            val provider = providerFuture.get()
            val aspect = AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY
            val preview = Preview.Builder()
                .setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(aspect).build())
                .build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
            imageCapture = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                .setResolutionSelector(
                    ResolutionSelector.Builder()
                        .setAspectRatioStrategy(aspect)
                        .setResolutionStrategy(
                            ResolutionStrategy(Size(3264, 2448), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)
                        ).build()
                ).build()
            provider.unbindAll()
            camera = provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, imageCapture)
            val range = camera!!.cameraInfo.exposureState.exposureCompensationRange
            evMin = range.lower
            evBar.max = range.upper - range.lower
            evBar.progress = -range.lower
        }, ContextCompat.getMainExecutor(this))
    }

    private fun takePhoto() {
        val ic = imageCapture ?: return
        if (busy) return
        busy = true
        val n = if (burst) burstN else 1
        val frames = ArrayList<ByteArray>()
        var rot = 0
        fun next() {
            status.text = "Снимаю ${frames.size + 1}/$n — не двигай телефон"
            ic.takePicture(ContextCompat.getMainExecutor(this), object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(image: ImageProxy) {
                    val buf = image.planes[0].buffer
                    val bytes = ByteArray(buf.remaining())
                    buf.get(bytes)
                    rot = image.imageInfo.rotationDegrees
                    image.close()
                    frames.add(bytes)
                    if (frames.size < n) next() else process(frames, rot)
                }
                override fun onError(e: ImageCaptureException) {
                    busy = false
                    status.text = "Ошибка: ${e.message}"
                }
            })
        }
        next()
    }

    private fun process(frames: List<ByteArray>, rot: Int) {
        status.text = "Обработка…"
        worker.execute {
            try {
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(frames[0], 0, frames[0].size, o)
                val w = o.outWidth
                val h = o.outHeight
                val size = w * h
                val sr = ShortArray(size)
                val sg = ShortArray(size)
                val sb = ShortArray(size)
                val px = IntArray(size)
                var count = 0
                for (bytes in frames) {
                    val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: continue
                    if (bmp.width != w || bmp.height != h) { bmp.recycle(); continue }
                    bmp.getPixels(px, 0, w, 0, 0, w, h)
                    bmp.recycle()
                    for (i in 0 until size) {
                        val p = px[i]
                        sr[i] = (sr[i] + ((p shr 16) and 255)).toShort()
                        sg[i] = (sg[i] + ((p shr 8) and 255)).toShort()
                        sb[i] = (sb[i] + (p and 255)).toShort()
                    }
                    count++
                }
                if (count == 0) throw IllegalStateException("нет кадров")
                // подъём теней: усреднение убрало шум, поэтому тени можно тянуть
                val lut = IntArray(256) { i ->
                    val x = i / 255f
                    val y = x.pow(0.55f) * 0.75f + x * 0.25f
                    (y * 255f).roundToInt().coerceIn(0, 255)
                }
                for (i in 0 until size) {
                    val r = lut[sr[i] / count]
                    val g = lut[sg[i] / count]
                    val b = lut[sb[i] / count]
                    px[i] = (255 shl 24) or (r shl 16) or (g shl 8) or b
                }
                var out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                out.setPixels(px, 0, w, 0, 0, w, h)
                if (rot != 0) {
                    val m = Matrix().apply { postRotate(rot.toFloat()) }
                    val rotated = Bitmap.createBitmap(out, 0, 0, w, h, m, true)
                    out.recycle()
                    out = rotated
                }
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, "FCam_${System.currentTimeMillis()}.jpg")
                    put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/FCam")
                }
                val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)!!
                contentResolver.openOutputStream(uri)!!.use { out.compress(Bitmap.CompressFormat.JPEG, 95, it) }
                out.recycle()
                runOnUiThread {
                    busy = false
                    updateModeText()
                    Toast.makeText(this, "Сохранено в Pictures/FCam", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Throwable) {
                runOnUiThread { busy = false; status.text = "Ошибка: ${e.message}" }
            }
        }
    }
}
