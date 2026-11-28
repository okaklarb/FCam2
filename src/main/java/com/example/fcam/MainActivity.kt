package com.example.fcam

import android.Manifest
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import android.provider.MediaStore
import android.view.Gravity
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import java.nio.ByteBuffer
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {
    private val executor = Executors.newSingleThreadExecutor()
    private lateinit var preview: PreviewView
    private lateinit var info: TextView
    private lateinit var controls: LinearLayout
    private var provider: ProcessCameraProvider? = null
    private var imageCapture: ImageCapture? = null
    private var camera: Camera? = null
    private var pro: ProCamera? = null
    private var isoValue: Int? = null
    private var exposureValue: Long? = null
    private var focusValue: Float? = null
    private var wbValue: Int? = null
    private var captureBusy = false
    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) startCamera() else info.text = "Нужен доступ к камере"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        preview = PreviewView(this)
        info = TextView(this).apply {
            text = "FCam · запуск камеры…"
            setTextColor(0xffffffff.toInt())
            setPadding(16, 28, 16, 12)
        }
        controls = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(18, 8, 18, 24)
            setBackgroundColor(0xdd101820.toInt())
        }
        val root = FrameLayout(this)
        root.setBackgroundColor(0xff000000.toInt())
        root.addView(preview, FrameLayout.LayoutParams(-1, -1))
        root.addView(info, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        root.addView(controls, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        setContentView(root)
        permission.launch(Manifest.permission.CAMERA)
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            provider = future.get()
            bindCamera()
        }, ContextCompat.getMainExecutor(this))
    }

    private fun bindCamera() {
        val p = provider ?: return
        try {
            val selector = CameraSelector.DEFAULT_BACK_CAMERA
            val previewUseCase = Preview.Builder().build().also {
                it.setSurfaceProvider(preview.surfaceProvider)
            }
            val builder = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
            val cameraInfo = p.availableCameraInfos.firstOrNull()
            if (cameraInfo != null) {
                val bound = try { p.bindToLifecycle(this, selector, previewUseCase, builder.build()) }
                catch (_: Exception) { null }
                if (bound != null) {
                    camera = bound
                    pro = ProCamera(this, bound)
                    buildControls()
                    return
                }
            }
            val fallbackCapture = builder.build()
            p.unbindAll()
            camera = p.bindToLifecycle(this, selector, previewUseCase, fallbackCapture)
            imageCapture = fallbackCapture
            pro = camera?.let { ProCamera(this, it) }
            buildControls()
        } catch (e: Exception) {
            info.text = "Ошибка запуска камеры: ${e.message}"
        }
    }

    private fun rebuildCapture() {
        val p = provider ?: return
        val oldCamera = camera ?: return
        try {
            p.unbindAll()
            val previewUseCase = Preview.Builder().build().also {
                it.setSurfaceProvider(preview.surfaceProvider)
            }
            val b = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
            val ext = Camera2Interop.Extender(b)
            val caps = pro?.capabilities
            if (caps?.manualSensor == true && isoValue != null && exposureValue != null) {
                ext.setCaptureRequestOption(android.hardware.camera2.CaptureRequest.CONTROL_AE_MODE,
                    android.hardware.camera2.CaptureRequest.CONTROL_AE_MODE_OFF)
                ext.setCaptureRequestOption(android.hardware.camera2.CaptureRequest.SENSOR_SENSITIVITY, isoValue!!)
                ext.setCaptureRequestOption(android.hardware.camera2.CaptureRequest.SENSOR_EXPOSURE_TIME, exposureValue!!)
            }
            focusValue?.let {
                ext.setCaptureRequestOption(android.hardware.camera2.CaptureRequest.CONTROL_AF_MODE,
                    android.hardware.camera2.CaptureRequest.CONTROL_AF_MODE_OFF)
                ext.setCaptureRequestOption(android.hardware.camera2.CaptureRequest.LENS_FOCUS_DISTANCE, it)
            }
            wbValue?.let {
                ext.setCaptureRequestOption(android.hardware.camera2.CaptureRequest.CONTROL_AWB_MODE, it)
            }
            val capture = b.build()
            p.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, previewUseCase, capture).also {
                camera = it
                imageCapture = capture
                pro = ProCamera(this, it)
            }
        } catch (e: Exception) {
            info.text = "Не удалось применить настройки: ${e.message}"
            try { bindCamera() } catch (_: Exception) {}
        }
    }

    private fun buildControls() {
        controls.removeAllViews()
        val pc = pro ?: return
        val c = pc.capabilities
        info.text = buildString {
            append("FCam · Pro")
            append(if (c.manualSensor) " · ручная экспозиция доступна" else " · ISO/выдержка: Auto")
            append(if (c.minimumFocusDistance > 0f) " · ручной фокус" else "")
        }
        controls.addView(TextView(this).apply {
            text = "Режим Pro — доступны только функции, поддерживаемые камерой"
            setTextColor(-1)
        })
        if (c.manualSensor) {
            controls.addView(TextView(this).apply { text = "ISO: Auto"; setTextColor(-1) })
            val iso = SeekBar(this).apply {
                max = (c.isoMax - c.isoMin).coerceAtLeast(1)
                progress = 0
                setOnSeekBarChangeListener(simpleSeek { p ->
                    isoValue = c.isoMin + p
                    info.text = "ISO $isoValue · нажми «Применить»"
                })
            }
            controls.addView(iso)
            controls.addView(TextView(this).apply { text = "Выдержка"; setTextColor(-1) })
            val exposureLabels = listOf("Auto") + c.exposureTimesNs.map { "${it / 1_000_000} мс" }
            val spinner = Spinner(this).apply {
                adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, exposureLabels)
                onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                    override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
                    override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: android.view.View?, position: Int, id: Long) {
                        exposureValue = if (position == 0) null else c.exposureTimesNs[position - 1]
                    }
                }
            }
            controls.addView(spinner)
        }
        if (c.minimumFocusDistance > 0f) {
            controls.addView(TextView(this).apply { text = "Фокус"; setTextColor(-1) })
            controls.addView(SeekBar(this).apply {
                max = 100
                setOnSeekBarChangeListener(simpleSeek { p ->
                    focusValue = c.minimumFocusDistance * p / 100f
                })
            })
        }
        if (c.whiteBalanceModes.isNotEmpty()) {
            controls.addView(TextView(this).apply { text = "Баланс белого"; setTextColor(-1) })
            val names = c.whiteBalanceModes.map { modeName(it) }
            controls.addView(Spinner(this).apply {
                adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, names)
                onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                    override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
                    override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: android.view.View?, position: Int, id: Long) {
                        wbValue = c.whiteBalanceModes[position]
                    }
                }
            })
        }
        controls.addView(Button(this).apply {
            text = "ПРИМЕНИТЬ НАСТРОЙКИ"
            setOnClickListener { rebuildCapture() }
        })
        controls.addView(Button(this).apply {
            text = "НОЧНОЙ СНИМОК (4 КАДРА)"
            setOnClickListener { takeNightPhoto() }
        })
    }

    private fun modeName(mode: Int) = when (mode) {
        1 -> "Дневной свет"; 2 -> "Облачно"; 3 -> "Лампа накаливания"
        4 -> "Флуоресцентный"; 5 -> "Тёплый флуоресцентный"; 6 -> "Сумерки"
        7 -> "Тень"; else -> "Авто / режим $mode"
    }

    private fun simpleSeek(action: (Int) -> Unit) =
        object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) { if (fromUser) action(p) }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        }

    private fun takeNightPhoto() {
        val capture = imageCapture ?: return
        if (captureBusy) return
        captureBusy = true
        val frames = mutableListOf<ByteArray>()
        fun next() {
            if (frames.size == 4) {
                executor.execute {
                    try {
                        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeByteArray(frames[0], 0, frames[0].size, opts)
                        val pixels = NightStacker.averageAlignedFrames(frames, opts.outWidth, opts.outHeight)
                        val bitmap = Bitmap.createBitmap(pixels, opts.outWidth, opts.outHeight, Bitmap.Config.ARGB_8888)
                        saveBitmap(bitmap)
                        bitmap.recycle()
                        runOnUiThread {
                            captureBusy = false
                            info.text = "Ночной снимок сохранён"
                        }
                    } catch (e: Exception) {
                        runOnUiThread { captureBusy = false; info.text = "Ошибка ночной обработки: ${e.message}" }
                    }
                }
                return
            }
            runOnUiThread { info.text = "Ночная съёмка: ${frames.size + 1}/4 · держи телефон неподвижно" }
            capture.takePicture(executor, object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(image: ImageProxy) {
                    val buffer: ByteBuffer = image.planes[0].buffer
                    val bytes = ByteArray(buffer.remaining())
                    buffer.get(bytes)
                    image.close()
                    frames.add(bytes)
                    next()
                }
                override fun onError(exception: ImageCaptureException) {
                    captureBusy = false
                    runOnUiThread { info.text = "Ошибка съёмки: ${exception.message}" }
                }
            })
        }
        next()
    }

    private fun saveBitmap(bitmap: Bitmap) {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "FCam_Night_${System.currentTimeMillis()}.jpg")
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/FCam")
        }
        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("Не удалось создать файл фото")
        contentResolver.openOutputStream(uri)?.use { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }
            ?: throw IllegalStateException("Не удалось сохранить фото")
    }

    override fun onDestroy() {
        executor.shutdown()
        super.onDestroy()
    }
}
