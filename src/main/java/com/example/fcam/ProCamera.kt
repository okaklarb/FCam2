package com.example.fcam

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.ImageCapture

/**
 * Runtime capability-gated manual camera controls.
 * Camera2 values are discovered per selected camera; unsupported controls remain unavailable.
 */
class ProCamera(context: Context, private val camera: Camera) {
    data class Capabilities(
        val manualSensor: Boolean,
        val isoMin: Int,
        val isoMax: Int,
        val exposureTimesNs: List<Long>,
        val minimumFocusDistance: Float,
        val whiteBalanceModes: List<Int>,
        val oisModes: List<Int>
    )

    private val characteristics = Camera2CameraInfo.from(camera.cameraInfo)
    val capabilities: Capabilities

    private var iso: Int? = null
    private var exposureNs: Long? = null
    private var focusDistance: Float? = null
    private var whiteBalance: Int? = null
    private var ois: Int? = null

    init {
        val c = characteristics
        val isoRange = c.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
        val timeRange = c.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
        val caps = c.getCameraCharacteristic(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
            ?: intArrayOf()
        val manual = caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR)
        val focus = c.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
        val wb = c.getCameraCharacteristic(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES)
            ?.filter { it != CaptureRequest.CONTROL_AWB_MODE_OFF } ?: emptyList()
        val oisModes = c.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
            ?.toList() ?: emptyList()

        capabilities = Capabilities(
            manualSensor = manual && isoRange != null && timeRange != null,
            isoMin = if (manual) isoRange?.lower ?: 0 else 0,
            isoMax = if (manual) isoRange?.upper ?: 0 else 0,
            exposureTimesNs = if (manual && timeRange != null) listOf(
                1_000_000L, 2_000_000L, 4_000_000L, 8_000_000L, 16_666_667L,
                33_333_333L, 66_666_667L, 100_000_000L, 200_000_000L,
                500_000_000L, 1_000_000_000L
            ).filter { it in timeRange.lower..timeRange.upper } else emptyList(),
            minimumFocusDistance = focus,
            whiteBalanceModes = wb,
            oisModes = oisModes
        )
    }

    fun setIso(value: Int) {
        if (capabilities.manualSensor) iso = value.coerceIn(capabilities.isoMin, capabilities.isoMax)
    }

    fun setExposureTimeNs(value: Long) {
        if (capabilities.manualSensor && value in capabilities.exposureTimesNs) exposureNs = value
    }

    fun setFocusDistance(value: Float) {
        if (capabilities.minimumFocusDistance > 0f)
            focusDistance = value.coerceIn(0f, capabilities.minimumFocusDistance)
    }

    fun setWhiteBalance(mode: Int) {
        if (mode in capabilities.whiteBalanceModes) whiteBalance = mode
    }

    fun clearManualExposure() {
        iso = null
        exposureNs = null
    }

    /**
     * Apply the current values to the still-capture use case via Camera2Interop.
     * Call before capture; changing options requires rebuilding the ImageCapture use case.
     */
    fun applyTo(builder: ImageCapture.Builder): ImageCapture.Builder {
        val extender = Camera2Interop.Extender(builder)
        if (capabilities.manualSensor && (iso != null || exposureNs != null)) {
            extender.setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
            iso?.let { extender.setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, it) }
            exposureNs?.let { extender.setCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME, it) }
        } else {
            extender.setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
        }
        focusDistance?.let {
            extender.setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
            extender.setCaptureRequestOption(CaptureRequest.LENS_FOCUS_DISTANCE, it)
        }
        whiteBalance?.let {
            extender.setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE, it)
        }
        // OIS is enabled only when the camera explicitly advertises an ON mode.
        if (capabilities.oisModes.contains(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON)) {
            extender.setCaptureRequestOption(
                CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON
            )
        }
        return builder
    }
}
