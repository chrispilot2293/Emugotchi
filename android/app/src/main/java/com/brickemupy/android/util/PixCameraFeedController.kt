package com.brickemupy.android.util

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.util.Size
import androidx.core.content.ContextCompat
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Streams live frames from the Android device camera (rear preferred, front fallback) into
 * Tamagotchi Pix's emulated GC0308 camera sensor (`320x240` packed `YUYV` / `YCbYCr`, 153,600 bytes).
 *
 * Uses pure Android SDK `android.hardware.camera2` with zero external library dependencies.
 * Automatically stays closed until Pix powers on its camera capture peripheral, and falls back
 * gracefully to Pix's built-in color feed if permission is not granted or hardware is unavailable.
 */
class PixCameraFeedController(
    private val context: Context,
    private val onYuyvFrame: (ByteArray) -> Unit,
    private val onStatusChanged: (Boolean, String?) -> Unit = { _, _ -> }
) {
    companion object {
        const val PIX_CAM_W = 320
        const val PIX_CAM_H = 240
        const val PIX_CAM_BYTES = PIX_CAM_W * PIX_CAM_H * 2
    }

    private val running = AtomicBoolean(false)
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var imageReader: ImageReader? = null
    private var sensorOrientationDeg: Int = 90
    private var isFrontFacing: Boolean = false
    private val yuyvOut = ByteArray(PIX_CAM_BYTES)
    private var lastDeliverMs: Long = 0L

    val isRunning: Boolean get() = running.get()

    fun hasCameraPermission(): Boolean {
        return ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
    }

    fun hasCameraHardware(): Boolean {
        return runCatching {
            val mgr = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return false
            mgr.cameraIdList.isNotEmpty()
        }.getOrDefault(false)
    }

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        if (!hasCameraPermission() || !hasCameraHardware()) {
            onStatusChanged(false, null)
            return false
        }
        if (!running.compareAndSet(false, true)) return true

        val mgr = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
        if (mgr == null) {
            running.set(false)
            return false
        }

        val cameraId = selectCameraId(mgr)
        if (cameraId == null) {
            running.set(false)
            return false
        }

        return try {
            val chars = mgr.getCameraCharacteristics(cameraId)
            sensorOrientationDeg = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
            isFrontFacing = chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT

            val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val sizes = map?.getOutputSizes(ImageFormat.YUV_420_888) ?: emptyArray()
            val chosen = chooseCaptureSize(sizes)

            val ht = HandlerThread("EmugotchiPixCam").apply { start() }
            val h = Handler(ht.looper)
            thread = ht
            handler = h

            val reader = ImageReader.newInstance(chosen.width, chosen.height, ImageFormat.YUV_420_888, 2)
            reader.setOnImageAvailableListener({ r ->
                val img = runCatching { r.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
                try {
                    val now = android.os.SystemClock.uptimeMillis()
                    if (now - lastDeliverMs >= 62L) { // ~15 FPS matching Pix GC0308 capture cadence
                        lastDeliverMs = now
                        convertYuv420ToPixYuyv(img, sensorOrientationDeg, isFrontFacing, yuyvOut)
                        onYuyvFrame(yuyvOut)
                    }
                } catch (_: Throwable) {
                    // Ignore transient frame format glitches
                } finally {
                    runCatching { img.close() }
                }
            }, h)
            imageReader = reader

            mgr.openCamera(cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    if (!running.get()) {
                        runCatching { camera.close() }
                        return
                    }
                    cameraDevice = camera
                    val surface = reader.surface
                    try {
                        @Suppress("DEPRECATION")
                        camera.createCaptureSession(
                            listOf(surface),
                            object : CameraCaptureSession.StateCallback() {
                                override fun onConfigured(session: CameraCaptureSession) {
                                    if (!running.get()) {
                                        runCatching { session.close() }
                                        return
                                    }
                                    captureSession = session
                                    try {
                                        val req = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                            addTarget(surface)
                                            set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                                            set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                                        }
                                        session.setRepeatingRequest(req.build(), null, h)
                                        onStatusChanged(true, "Live Camera")
                                    } catch (_: Throwable) {
                                        stop()
                                    }
                                }

                                override fun onConfigureFailed(session: CameraCaptureSession) {
                                    stop()
                                }
                            },
                            h
                        )
                    } catch (_: Throwable) {
                        stop()
                    }
                }

                override fun onDisconnected(camera: CameraDevice) {
                    runCatching { camera.close() }
                    stop()
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    runCatching { camera.close() }
                    stop()
                }
            }, h)
            true
        } catch (_: Throwable) {
            stop()
            false
        }
    }

    fun stop() {
        val wasRunning = running.getAndSet(false)
        runCatching { captureSession?.stopRepeating() }
        runCatching { captureSession?.close() }
        captureSession = null
        runCatching { cameraDevice?.close() }
        cameraDevice = null
        runCatching { imageReader?.close() }
        imageReader = null
        thread?.quitSafely()
        thread = null
        handler = null
        if (wasRunning) {
            onStatusChanged(false, null)
        }
    }

    @Volatile
    var preferFrontCamera: Boolean = false
        private set

    fun hasMultipleCameras(): Boolean {
        return runCatching {
            val mgr = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return false
            var hasBack = false
            var hasFront = false
            for (id in mgr.cameraIdList) {
                val facing = mgr.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING)
                if (facing == CameraCharacteristics.LENS_FACING_BACK) hasBack = true
                if (facing == CameraCharacteristics.LENS_FACING_FRONT) hasFront = true
            }
            hasBack && hasFront
        }.getOrDefault(false)
    }

    /** Switches between Rear and Front cameras, restarting the active capture session cleanly if running. */
    fun toggleCameraFacing(): Boolean {
        preferFrontCamera = !preferFrontCamera
        if (isRunning) {
            stop()
            start()
        }
        return preferFrontCamera
    }

    private fun selectCameraId(mgr: CameraManager): String? {
        val targetFacing = if (preferFrontCamera) {
            CameraCharacteristics.LENS_FACING_FRONT
        } else {
            CameraCharacteristics.LENS_FACING_BACK
        }
        var fallback: String? = null
        for (id in mgr.cameraIdList) {
            val facing = runCatching {
                mgr.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING)
            }.getOrNull()
            if (facing == targetFacing) return id
            if (fallback == null) fallback = id
        }
        return fallback
    }

    private fun chooseCaptureSize(sizes: Array<Size>): Size {
        if (sizes.isEmpty()) return Size(640, 480)
        // Prefer smallest size >= 320x240 for fast low-power conversion
        val eligible = sizes.filter { minOf(it.width, it.height) >= 240 && maxOf(it.width, it.height) >= 320 }
        return eligible.minByOrNull { it.width * it.height }
            ?: sizes.minByOrNull { kotlin.math.abs(it.width * it.height - 640 * 480) }
            ?: Size(640, 480)
    }

    /**
     * Converts Android `YUV_420_888` image into Tamagotchi Pix's `320x240` `YUYV` (`Y0 Cb Y1 Cr`),
     * handling sensor rotation (`0`/`90`/`180`/`270`) and front-camera mirroring.
     */
    private fun convertYuv420ToPixYuyv(
        image: Image,
        sensorRot: Int,
        mirrorX: Boolean,
        out: ByteArray
    ) {
        val srcW = image.width
        val srcH = image.height
        val planes = image.planes
        if (planes.size < 3) return
        val yBuf = planes[0].buffer
        val uBuf = planes[1].buffer
        val vBuf = planes[2].buffer
        val yRowStride = planes[0].rowStride
        val yPixStride = planes[0].pixelStride
        val uvRowStride = planes[1].rowStride
        val uvPixStride = planes[1].pixelStride
        val vRowStride = planes[2].rowStride
        val vPixStride = planes[2].pixelStride

        val rot = ((sensorRot % 360) + 360) % 360
        val swapAxes = (rot == 90 || rot == 270)
        val effW = if (swapAxes) srcH else srcW
        val effH = if (swapAxes) srcW else srcH

        // Center-crop source to 4:3 aspect ratio matching 320x240
        val cropW: Int
        val cropH: Int
        if (effW * 3 > effH * 4) {
            cropH = effH
            cropW = (effH * 4) / 3
        } else {
            cropW = effW
            cropH = (effW * 3) / 4
        }
        val cropX0 = (effW - cropW) / 2
        val cropY0 = (effH - cropH) / 2

        val yLimit = yBuf.limit()
        val uLimit = uBuf.limit()
        val vLimit = vBuf.limit()

        for (dy in 0 until PIX_CAM_H) {
            val ey = cropY0 + (dy * cropH) / PIX_CAM_H
            val rowOut = dy * PIX_CAM_W * 2
            var dx = 0
            while (dx < PIX_CAM_W) {
                var ex0 = cropX0 + (dx * cropW) / PIX_CAM_W
                var ex1 = cropX0 + ((dx + 1) * cropW) / PIX_CAM_W
                if (mirrorX) {
                    ex0 = effW - 1 - ex0
                    ex1 = effW - 1 - ex1
                }
                val sx0: Int
                val sy0: Int
                val sx1: Int
                val sy1: Int
                when (rot) {
                    90 -> {
                        sx0 = ey; sy0 = srcH - 1 - ex0
                        sx1 = ey; sy1 = srcH - 1 - ex1
                    }
                    180 -> {
                        sx0 = srcW - 1 - ex0; sy0 = srcH - 1 - ey
                        sx1 = srcW - 1 - ex1; sy1 = srcH - 1 - ey
                    }
                    270 -> {
                        sx0 = srcW - 1 - ey; sy0 = ex0
                        sx1 = srcW - 1 - ey; sy1 = ex1
                    }
                    else -> {
                        sx0 = ex0; sy0 = ey
                        sx1 = ex1; sy1 = ey
                    }
                }
                val cx0 = sx0.coerceIn(0, srcW - 1)
                val cy0 = sy0.coerceIn(0, srcH - 1)
                val cx1 = sx1.coerceIn(0, srcW - 1)
                val cy1 = sy1.coerceIn(0, srcH - 1)

                val yIdx0 = (cy0 * yRowStride + cx0 * yPixStride).coerceIn(0, yLimit - 1)
                val yIdx1 = (cy1 * yRowStride + cx1 * yPixStride).coerceIn(0, yLimit - 1)
                val uvX = cx0 ushr 1
                val uvY = cy0 ushr 1
                val uIdx = (uvY * uvRowStride + uvX * uvPixStride).coerceIn(0, uLimit - 1)
                val vIdx = (uvY * vRowStride + uvX * vPixStride).coerceIn(0, vLimit - 1)

                val o = rowOut + dx * 2
                out[o] = yBuf.get(yIdx0)
                out[o + 1] = uBuf.get(uIdx)
                out[o + 2] = yBuf.get(yIdx1)
                out[o + 3] = vBuf.get(vIdx)
                dx += 2
            }
        }
    }
}
