package com.example.fcam

import android.Manifest
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.hardware.camera2.CameraCharacteristics
import android.os.Bundle
import android.provider.MediaStore
import android.util.Size
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.core.Camera
import androidx.camera.core.CameraFilter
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
import org.tensorflow.lite.Interpreter
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    private class Q(val name: String, val w: Int, val h: Int, val wide: Boolean)
    private class Cam(val label: String, val selector: CameraSelector)

    private val presets = listOf(
        Q("8 МП (3264×2448)", 3264, 2448, false),
        Q("FHD (1920×1080)", 1920, 1080, true),
        Q("HD (1280×720)", 1280, 720, true),
        Q("VGA (640×480)", 640, 480, false),
        Q("QVGA (320×240)", 320, 240, false),
        Q("QQVGA (160×120)", 160, 120, false)
    )
    private val cams = ArrayList<Cam>()
    private var camIdx = 0
    private var qIdx = 0

    private lateinit var previewView: PreviewView
    private lateinit var status: TextView
    private lateinit var zoomLabel: TextView
    private lateinit var zoomBar: SeekBar
    private lateinit var evBar: SeekBar
    private lateinit var modeBtn: Button
    private lateinit var aiBtn: Button
    private lateinit var settingsPanel: LinearLayout
    private lateinit var camSpinner: Spinner
    private lateinit var qSpinner: Spinner
    private lateinit var overlay: LinearLayout
    private lateinit var progress: ProgressBar
    private lateinit var stageText: TextView

    private var provider: ProcessCameraProvider? = null
    private var imageCapture: ImageCapture? = null
    private var camera: Camera? = null
    private var burst = true
    private var aiOn = true
    private var busy = false
    private val burstN = 6
    private val worker = Executors.newSingleThreadExecutor()
    private var evMin = 0
    private var zMin = 1f
    private var camMax = 1f
    private var extra = 1f
    private val zoomMaxUser = 25f

    private var modelFile: File? = null
    @Volatile private var modelReady = false
    private val modelUrl = "https://huggingface.co/mlboydaisuke/zero-dce-litert/resolve/main/zerodce_512_fp16.tflite"

    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) startCamera() else status.text = "Нет доступа к камере"
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun label(t: String) = TextView(this).apply { text = t; setTextColor(Color.WHITE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        previewView = PreviewView(this)
        status = TextView(this).apply {
            setTextColor(Color.WHITE); setBackgroundColor(0x66000000); textSize = 13f
            setPadding(dp(10), dp(24), dp(10), dp(6))
        }
        camSpinner = Spinner(this)
        qSpinner = Spinner(this)
        qSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, presets.map { it.name })
            .also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        qSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                if (pos != qIdx) { qIdx = pos; bindCamera() }
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        camSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                if (pos != camIdx) { camIdx = pos; bindCamera() }
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        modeBtn = Button(this).apply { setOnClickListener { burst = !burst; updateStatus() } }
        aiBtn = Button(this).apply { setOnClickListener { aiOn = !aiOn; updateStatus() } }
        settingsPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            addView(label("Камера"))
            addView(camSpinner)
            addView(label("Качество (разрешение)"))
            addView(qSpinner)
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                addView(modeBtn)
                addView(aiBtn)
            })
        }
        zoomLabel = label("Зум: 1.0x")
        zoomBar = SeekBar(this).apply { max = 100 }
        evBar = SeekBar(this)
        val gear = Button(this).apply {
            text = "⚙"
            setOnClickListener {
                settingsPanel.visibility = if (settingsPanel.visibility == View.GONE) View.VISIBLE else View.GONE
            }
        }
        val shutter = Button(this).apply { text = "СНИМОК"; setOnClickListener { takePhoto() } }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0x88000000.toInt())
            setPadding(dp(16), dp(8), dp(16), dp(24))
            addView(settingsPanel)
            addView(zoomLabel)
            addView(zoomBar)
            addView(label("Яркость (EV)"))
            addView(evBar)
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                addView(gear)
                addView(shutter)
            })
        }
        stageText = TextView(this).apply { setTextColor(Color.WHITE); textSize = 18f; gravity = Gravity.CENTER }
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        overlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(0xDD000000.toInt())
            setPadding(dp(32), 0, dp(32), 0)
            isClickable = true
            visibility = View.GONE
            addView(stageText)
            addView(progress, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })
            addView(label("Обработка на устройстве, не закрывай приложение").apply {
                textSize = 12f; gravity = Gravity.CENTER; setPadding(0, dp(12), 0, 0)
            })
        }
        root.addView(previewView, FrameLayout.LayoutParams(-1, -1))
        root.addView(status, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        root.addView(panel, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        root.addView(overlay, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
        updateStatus()

        zoomBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) { applyZoom(p) }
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
        worker.execute { ensureModel() }
        permission.launch(Manifest.permission.CAMERA)
    }

    private fun updateStatus() {
        modeBtn.text = if (burst) "Серия $burstN кадров" else "1 кадр"
        aiBtn.text = if (aiOn) "ИИ: вкл" else "ИИ: выкл"
        val ai = when {
            !aiOn -> "выкл"
            modelReady -> "готов"
            else -> "модель не загружена"
        }
        status.text = "${modeBtn.text} · ИИ: $ai"
    }

    // ---------- ИИ-модель ----------
    private fun ensureModel() {
        val f = File(filesDir, "zerodce_512_fp16.tflite")
        modelFile = f
        if (f.exists() && f.length() > 50_000) { modelReady = true; runOnUiThread { updateStatus() }; return }
        try {
            assets.open("zerodce_512_fp16.tflite").use { i -> f.outputStream().use { o -> i.copyTo(o) } }
            if (f.length() > 50_000) { modelReady = true; runOnUiThread { updateStatus() }; return }
        } catch (_: Exception) { }
        f.delete()
        runOnUiThread { status.text = "Загружаю ИИ-модель (~0.2 МБ)…" }
        try {
            val conn = URL(modelUrl).openConnection() as HttpURLConnection
            conn.connectTimeout = 15000
            conn.readTimeout = 30000
            val tmp = File(filesDir, "model.tmp")
            conn.inputStream.use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
            if (tmp.length() > 50_000) {
                tmp.renameTo(f)
                modelReady = true
            } else {
                tmp.delete()
            }
        } catch (_: Exception) { }
        runOnUiThread { updateStatus() }
    }

    // ---------- Камеры ----------
    private fun startCamera() {
        val pf = ProcessCameraProvider.getInstance(this)
        pf.addListener({
            val p = pf.get()
            provider = p
            buildCameraList(p)
            if (cams.isEmpty()) { status.text = "Камеры не найдены"; return@addListener }
            camSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, cams.map { it.label })
                .also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
            camIdx = cams.indexOfFirst { it.label.startsWith("Основная") }.let { if (it >= 0) it else 0 }
            camSpinner.setSelection(camIdx)
            bindCamera()
        }, ContextCompat.getMainExecutor(this))
    }

    private fun buildCameraList(p: ProcessCameraProvider) {
        cams.clear()
        for (info in p.availableCameraInfos) {
            try {
                val c2 = Camera2CameraInfo.from(info)
                val id = c2.cameraId
                val facing = c2.getCameraCharacteristic(CameraCharacteristics.LENS_FACING)
                val focal = c2.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull()
                val size = c2.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
                val equiv = if (focal != null && size != null) focal * 43.27f / hypot(size.width, size.height) else null
                val mm = if (equiv != null) " ~${equiv.roundToInt()} мм" else ""
                val name = when {
                    facing == CameraCharacteristics.LENS_FACING_FRONT -> "Фронтальная"
                    equiv == null -> "Камера"
                    equiv < 20f -> "Ультраширокая"
                    equiv < 32f -> "Основная"
                    else -> "Телефото/другая"
                }
                val selector = CameraSelector.Builder()
                    .addCameraFilter(CameraFilter { list ->
                        list.filter { Camera2CameraInfo.from(it).cameraId == id }
                    })
                    .build()
                cams.add(Cam("$name$mm (id $id)", selector))
            } catch (_: Exception) { }
        }
    }

    private fun bindCamera() {
        val p = provider ?: return
        if (cams.isEmpty()) return
        val q = presets[qIdx]
        val aspect = if (q.wide) AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY
        else AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY
        val rule = if (q.w >= 3000) ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER
        else ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
        val preview = Preview.Builder()
            .setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(aspect).build())
            .build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
        val ic = ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
            .setResolutionSelector(
                ResolutionSelector.Builder()
                    .setAspectRatioStrategy(aspect)
                    .setResolutionStrategy(ResolutionStrategy(Size(q.w, q.h), rule))
                    .build()
            ).build()
        try {
            p.unbindAll()
            camera = p.bindToLifecycle(this, cams[camIdx].selector, preview, ic)
            imageCapture = ic
        } catch (e: Exception) {
            status.text = "Камера недоступна: ${e.message}"
            return
        }
        val cam = camera!!
        val zs = cam.cameraInfo.zoomState.value
        zMin = zs?.minZoomRatio ?: 1f
        camMax = zs?.maxZoomRatio ?: 1f
        val range = cam.cameraInfo.exposureState.exposureCompensationRange
        evMin = range.lower
        evBar.max = range.upper - range.lower
        evBar.progress = -range.lower
        evBar.isEnabled = range.upper > range.lower
        zoomBar.progress = 0
        applyZoom(0)
        updateStatus()
    }

    // зум до 25x: сколько умеет камера — оптически/аппаратно, остальное — цифровой кроп
    private fun applyZoom(p: Int) {
        val z = zMin * (zoomMaxUser / zMin).pow(p / 100f)
        val camZ = z.coerceIn(zMin, maxOf(zMin, camMax))
        camera?.cameraControl?.setZoomRatio(camZ)
        extra = (z / camZ).coerceAtLeast(1f)
        previewView.scaleX = extra
        previewView.scaleY = extra
        zoomLabel.text = "Зум: ${"%.1f".format(z)}x" + if (extra > 1.01f) " (цифровой)" else ""
    }

    // ---------- Съёмка ----------
    private fun takePhoto() {
        val ic = imageCapture ?: return
        if (busy) return
        busy = true
        val n = if (burst) burstN else 1
        val q = presets[qIdx]
        val ex = extra
        val useAi = aiOn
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
                    if (frames.size < n) next() else process(frames, rot, q, ex, useAi)
                }
                override fun onError(e: ImageCaptureException) {
                    busy = false
                    status.text = "Ошибка: ${e.message}"
                }
            })
        }
        next()
    }

    private fun setProgress(p: Int, text: String) = runOnUiThread { progress.progress = p; stageText.text = text }

    private fun process(frames: List<ByteArray>, rot: Int, q: Q, ex: Float, useAi: Boolean) {
        overlay.visibility = View.VISIBLE
        progress.progress = 0
        stageText.text = "Подготовка…"
        worker.execute {
            try {
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(frames[0], 0, frames[0].size, o)
                val w = o.outWidth
                val h = o.outHeight
                val px = averageFrames(frames, w, h)

                var gain: FloatArray? = null
                var note = ""
                if (useAi) {
                    setProgress(45, "ИИ улучшает освещение…")
                    gain = try {
                        aiGainMap(px, w, h)
                    } catch (t: Throwable) {
                        note = " (ИИ не сработал: ${t.message})"
                        null
                    }
                    if (gain == null && note.isEmpty()) note = " (ИИ-модель не загружена)"
                }
                setProgress(70, "Применяю улучшение…")
                applyGain(px, w, h, gain)

                setProgress(85, "Финальная обработка…")
                var bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                bmp.setPixels(px, 0, w, 0, 0, w, h)
                if (ex > 1.01f) {
                    val cw = (w / ex).toInt().coerceAtLeast(16)
                    val ch = (h / ex).toInt().coerceAtLeast(16)
                    val c = Bitmap.createBitmap(bmp, (w - cw) / 2, (h - ch) / 2, cw, ch)
                    bmp.recycle(); bmp = c
                }
                val tw = q.w
                val th = (tw / (bmp.width.toFloat() / bmp.height)).roundToInt().coerceAtLeast(1)
                if (bmp.width != tw) {
                    val s = Bitmap.createScaledBitmap(bmp, tw, th, true)
                    if (s !== bmp) bmp.recycle()
                    bmp = s
                }
                if (rot != 0) {
                    val m = Matrix().apply { postRotate(rot.toFloat()) }
                    val r = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
                    bmp.recycle(); bmp = r
                }
                setProgress(95, "Сохраняю…")
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, "FCam_${System.currentTimeMillis()}.jpg")
                    put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/FCam")
                }
                val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)!!
                val finalBmp = bmp
                contentResolver.openOutputStream(uri)!!.use { finalBmp.compress(Bitmap.CompressFormat.JPEG, 95, it) }
                val fw = bmp.width
                val fh = bmp.height
                bmp.recycle()
                runOnUiThread {
                    busy = false
                    overlay.visibility = View.GONE
                    updateStatus()
                    Toast.makeText(this, "Сохранено ${fw}×${fh}$note", Toast.LENGTH_LONG).show()
                }
            } catch (e: Throwable) {
                runOnUiThread {
                    busy = false
                    overlay.visibility = View.GONE
                    status.text = "Ошибка: ${e.message}"
                }
            }
        }
    }

    // усреднение кадров + баланс белого (убирает зелёный оттенок)
    private fun averageFrames(frames: List<ByteArray>, w: Int, h: Int): IntArray {
        val size = w * h
        val sr = ShortArray(size)
        val sg = ShortArray(size)
        val sb = ShortArray(size)
        val px = IntArray(size)
        var count = 0
        for ((idx, bytes) in frames.withIndex()) {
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
            setProgress(5 + 35 * (idx + 1) / frames.size, "Склейка кадров ${idx + 1}/${frames.size}")
        }
        if (count == 0) throw IllegalStateException("нет кадров")
        var tr = 0L
        var tg = 0L
        var tb = 0L
        for (i in 0 until size) { tr += sr[i]; tg += sg[i]; tb += sb[i] }
        val mean = (tr + tg + tb) / 3.0
        val gr = (mean / tr).coerceIn(0.85, 1.15).toFloat()
        val gg = (mean / tg).coerceIn(0.85, 1.15).toFloat()
        val gb = (mean / tb).coerceIn(0.85, 1.15).toFloat()
        for (i in 0 until size) {
            val r = (sr[i] * gr / count).coerceIn(0f, 255f).toInt()
            val g = (sg[i] * gg / count).coerceIn(0f, 255f).toInt()
            val b = (sb[i] * gb / count).coerceIn(0f, 255f).toInt()
            px[i] = (255 shl 24) or (r shl 16) or (g shl 8) or b
        }
        return px
    }

    // Zero-DCE на 512×512 -> карта усиления яркости (потом растягивается на полное фото)
    private fun aiGainMap(px: IntArray, w: Int, h: Int): FloatArray? {
        if (!modelReady) return null
        val f = modelFile ?: return null
        val n = 512
        val full = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
        val small = Bitmap.createScaledBitmap(full, n, n, true)
        if (small !== full) full.recycle()
        val sp = IntArray(n * n)
        small.getPixels(sp, 0, n, 0, 0, n, n)
        small.recycle()
        val inBuf = ByteBuffer.allocateDirect(n * n * 3 * 4).order(ByteOrder.nativeOrder())
        val fb = inBuf.asFloatBuffer()
        for (p in sp) {
            fb.put(((p shr 16) and 255) / 255f)
            fb.put(((p shr 8) and 255) / 255f)
            fb.put((p and 255) / 255f)
        }
        val outBuf = ByteBuffer.allocateDirect(n * n * 3 * 4).order(ByteOrder.nativeOrder())
        val interp = Interpreter(f, Interpreter.Options().setNumThreads(4))
        try {
            interp.run(inBuf, outBuf)
        } finally {
            interp.close()
        }
        outBuf.rewind()
        val of = outBuf.asFloatBuffer()
        val gain = FloatArray(n * n)
        for (i in sp.indices) {
            val p = sp[i]
            val yi = 0.299f * ((p shr 16) and 255) / 255f + 0.587f * ((p shr 8) and 255) / 255f + 0.114f * (p and 255) / 255f
            val yo = 0.299f * of.get() + 0.587f * of.get() + 0.114f * of.get()
            gain[i] = ((yo + 0.02f) / (yi + 0.02f)).coerceIn(1f, 6f)
        }
        return gain
    }

    // применяем усиление (ИИ или обычная кривая теней), приглушаем цвет в тенях
    private fun applyGain(px: IntArray, w: Int, h: Int, gain: FloatArray?) {
        val lut = FloatArray(256) { i ->
            val x = i / 255f
            (x.pow(0.55f) * 0.75f + x * 0.25f) * 255f
        }
        val gw = 512
        val sx = (gw - 1).toFloat() / (w - 1)
        val sy = (gw - 1).toFloat() / (h - 1)
        for (y in 0 until h) {
            var gy0 = 0
            var ty = 0f
            if (gain != null) {
                val fy = y * sy
                gy0 = fy.toInt().coerceAtMost(gw - 2)
                ty = fy - gy0
            }
            for (x in 0 until w) {
                val p = px[y * w + x]
                var r = ((p shr 16) and 255).toFloat()
                var g = ((p shr 8) and 255).toFloat()
                var b = (p and 255).toFloat()
                val yl = 0.299f * r + 0.587f * g + 0.114f * b
                val gn: Float = if (gain != null) {
                    val fx = x * sx
                    val gx0 = fx.toInt().coerceAtMost(gw - 2)
                    val tx = fx - gx0
                    val i0 = gy0 * gw + gx0
                    val a = gain[i0] * (1 - tx) + gain[i0 + 1] * tx
                    val c = gain[i0 + gw] * (1 - tx) + gain[i0 + gw + 1] * tx
                    a * (1 - ty) + c * ty
                } else {
                    (lut[yl.toInt().coerceIn(0, 255)] + 1f) / (yl + 1f)
                }
                val k = 0.55f + 0.45f * minOf(1f, yl / 80f)
                r = yl + (r - yl) * k
                g = yl + (g - yl) * k
                b = yl + (b - yl) * k
                r *= gn; g *= gn; b *= gn
                val m = maxOf(r, g, b)
                if (m > 255f) { val s = 255f / m; r *= s; g *= s; b *= s }
                px[y * w + x] = (255 shl 24) or (r.toInt() shl 16) or (g.toInt() shl 8) or b.toInt()
            }
        }
    }
}
