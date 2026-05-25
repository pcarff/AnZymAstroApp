package com.anzym.astrocamera.imager

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.*
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import android.view.TextureView
import java.io.File
import java.io.FileOutputStream

class CameraManager(private val context: Context) {

    interface PreviewFrameListener {
        fun onPreviewFrame(jpegBytes: ByteArray)
    }

    interface CaptureListener {
        fun onCaptureSaved(filePath: String, isRaw: Boolean)
        fun onError(message: String)
    }

    private var systemCameraManager = context.getSystemService(Context.CAMERA_SERVICE) as android.hardware.camera2.CameraManager
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var previewRequestBuilder: CaptureRequest.Builder? = null
    
    private var previewImageReader: ImageReader? = null
    private var captureImageReaderJpeg: ImageReader? = null
    private var captureImageReaderRaw: ImageReader? = null

    private var cameraThread: HandlerThread? = null
    private var cameraHandler: Handler? = null

    var previewFrameListener: PreviewFrameListener? = null
    private var activeCaptureListener: CaptureListener? = null
    private var shouldCaptureRaw = false
    private var lastCaptureResult: TotalCaptureResult? = null

    // Manual camera parameters
    private var currentExposureNs: Long = 100_000_000L // Default 1/10s (100ms)
    private var currentIso: Int = 800
    private var currentFocusDistance: Float = 0.0f // 0.0 = Infinity

    init {
        startBackgroundThread()
    }

    private fun startBackgroundThread() {
        cameraThread = HandlerThread("CameraBackground").also { it.start() }
        cameraHandler = Handler(cameraThread!!.looper)
    }

    private fun stopBackgroundThread() {
        cameraThread?.quitSafely()
        try {
            cameraThread?.join()
            cameraThread = null
            cameraHandler = null
        } catch (e: InterruptedException) {
            Log.e(TAG, "Background thread interrupted", e)
        }
    }

    @SuppressLint("MissingPermission")
    fun openCamera(localTextureView: TextureView? = null) {
        try {
            val cameraId = getBackCameraId() ?: throw Exception("No suitable back camera found")
            val characteristics = systemCameraManager.getCameraCharacteristics(cameraId)

            // 1. Setup ImageReaders
            // Preview reader (low res JPEG for wireless streaming)
            previewImageReader = ImageReader.newInstance(640, 480, ImageFormat.JPEG, 2)
            previewImageReader?.setOnImageAvailableListener({ reader ->
                val image = reader.acquireLatestImage()
                if (image != null) {
                    try {
                        val buffer = image.planes[0].buffer
                        val bytes = ByteArray(buffer.remaining())
                        buffer.get(bytes)
                        previewFrameListener?.onPreviewFrame(bytes)
                    } catch (e: Exception) {
                        Log.e(TAG, "Error reading preview image", e)
                    } finally {
                        image.close()
                    }
                }
            }, cameraHandler)

            // Capture reader Jpeg (High-Res)
            val jpegSizes = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                ?.getOutputSizes(ImageFormat.JPEG)
            val captureWidth = jpegSizes?.firstOrNull()?.width ?: 1920
            val captureHeight = jpegSizes?.firstOrNull()?.height ?: 1080
            captureImageReaderJpeg = ImageReader.newInstance(captureWidth, captureHeight, ImageFormat.JPEG, 2)
            captureImageReaderJpeg?.setOnImageAvailableListener({ reader ->
                val image = reader.acquireNextImage()
                if (image != null) {
                    saveHighResImage(image, false)
                }
            }, cameraHandler)

            // Capture reader Raw (High-Res RAW/DNG)
            val rawSizes = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                ?.getOutputSizes(ImageFormat.RAW_SENSOR)
            if (rawSizes != null && rawSizes.isNotEmpty()) {
                captureImageReaderRaw = ImageReader.newInstance(rawSizes[0].width, rawSizes[0].height, ImageFormat.RAW_SENSOR, 2)
                captureImageReaderRaw?.setOnImageAvailableListener({ reader ->
                    val image = reader.acquireNextImage()
                    if (image != null) {
                        saveHighResImage(image, true, characteristics)
                    }
                }, cameraHandler)
            }

            // 2. Open Camera Device
            systemCameraManager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    cameraDevice = camera
                    createCaptureSession(localTextureView)
                }

                override fun onDisconnected(camera: CameraDevice) {
                    camera.close()
                    cameraDevice = null
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    cameraDevice = null
                    Log.e(TAG, "Camera device error: $error")
                }
            }, cameraHandler)

        } catch (e: Exception) {
            Log.e(TAG, "Failed to open camera", e)
        }
    }

    private fun getBackCameraId(): String? {
        for (id in systemCameraManager.cameraIdList) {
            val characteristics = systemCameraManager.getCameraCharacteristics(id)
            val facing = characteristics.get(CameraCharacteristics.LENS_FACING)
            if (facing == CameraMetadata.LENS_FACING_BACK) {
                return id
            }
        }
        return systemCameraManager.cameraIdList.firstOrNull()
    }

    private fun createCaptureSession(localTextureView: TextureView?) {
        val device = cameraDevice ?: return
        try {
            val surfaces = mutableListOf<Surface>()
            
            // Add Preview stream surface
            previewImageReader?.surface?.let { surfaces.add(it) }
            
            // Add Capture surfaces
            captureImageReaderJpeg?.surface?.let { surfaces.add(it) }
            captureImageReaderRaw?.surface?.let { surfaces.add(it) }

            // Add optional local surface
            var localSurface: Surface? = null
            if (localTextureView != null && localTextureView.isAvailable) {
                localSurface = Surface(localTextureView.surfaceTexture)
                surfaces.add(localSurface)
            }

            device.createCaptureSession(surfaces, object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    captureSession = session
                    startPreview(localSurface)
                }

                override fun onConfigureFailed(session: CameraCaptureSession) {
                    Log.e(TAG, "Failed to configure capture session")
                }
            }, cameraHandler)
        } catch (e: Exception) {
            Log.e(TAG, "Error creating capture session", e)
        }
    }

    private fun startPreview(localSurface: Surface?) {
        val device = cameraDevice ?: return
        val session = captureSession ?: return
        try {
            previewRequestBuilder = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                // Add preview image reader surface
                previewImageReader?.surface?.let { addTarget(it) }
                
                // Add local TextureView surface if available
                localSurface?.let { addTarget(it) }
                
                // Apply current manual settings
                applyManualSettings(this)
            }

            session.setRepeatingRequest(previewRequestBuilder!!.build(), null, cameraHandler)
        } catch (e: Exception) {
            Log.e(TAG, "Error starting preview", e)
        }
    }

    private fun applyManualSettings(builder: CaptureRequest.Builder) {
        // Disable auto white balance, exposure, and focus
        builder.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_OFF)
        
        // Manual Exposure Settings
        builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
        builder.set(CaptureRequest.SENSOR_EXPOSURE_TIME, currentExposureNs)
        builder.set(CaptureRequest.SENSOR_SENSITIVITY, currentIso)
        // Ensure frame duration is long enough for the exposure time
        builder.set(CaptureRequest.SENSOR_FRAME_DURATION, maxOf(currentExposureNs, 30_000_000L))

        // Manual Focus Settings
        builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
        builder.set(CaptureRequest.LENS_FOCUS_DISTANCE, currentFocusDistance)

        // Lock white balance to Daylight (typically 5000-6000K range)
        builder.set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_DAYLIGHT)
    }

    fun updateManualSettings(exposureNs: Long, iso: Int, focusDistance: Float) {
        currentExposureNs = exposureNs
        currentIso = iso
        currentFocusDistance = focusDistance
        
        val builder = previewRequestBuilder
        val session = captureSession
        if (builder != null && session != null) {
            try {
                applyManualSettings(builder)
                session.setRepeatingRequest(builder.build(), null, cameraHandler)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to update preview manual settings", e)
            }
        }
    }

    fun captureImage(shouldCaptureRaw: Boolean, listener: CaptureListener) {
        val device = cameraDevice ?: return listener.onError("Camera not open")
        val session = captureSession ?: return listener.onError("No active capture session")

        this.activeCaptureListener = listener
        this.shouldCaptureRaw = shouldCaptureRaw && captureImageReaderRaw != null

        try {
            // Stop repeating preview request to avoid sensor traffic during exposure
            session.stopRepeating()

            val captureBuilder = device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                applyManualSettings(this)
                
                if (this@CameraManager.shouldCaptureRaw) {
                    captureImageReaderRaw?.surface?.let { addTarget(it) }
                } else {
                    captureImageReaderJpeg?.surface?.let { addTarget(it) }
                }
            }

            session.capture(captureBuilder.build(), object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(
                    session: CameraCaptureSession,
                    request: CaptureRequest,
                    result: TotalCaptureResult
                ) {
                    super.onCaptureCompleted(session, request, result)
                    lastCaptureResult = result
                    Log.d(TAG, "Still capture completed, metadata captured.")
                }

                override fun onCaptureFailed(
                    session: CameraCaptureSession,
                    request: CaptureRequest,
                    failure: CaptureFailure
                ) {
                    super.onCaptureFailed(session, request, failure)
                    listener.onError("Capture failed: ${failure.reason}")
                    startPreview(null)
                }
            }, cameraHandler)

        } catch (e: Exception) {
            Log.e(TAG, "Error capturing image", e)
            listener.onError(e.message ?: "Capture exception")
        }
    }

    private fun saveHighResImage(image: Image, isRaw: Boolean, characteristics: CameraCharacteristics? = null) {
        val folder = File(context.getExternalFilesDir(null), "astrophotos").apply {
            if (!exists()) mkdirs()
        }
        val timestamp = System.currentTimeMillis()
        val extension = if (isRaw) "dng" else "jpg"
        val file = File(folder, "IMG_$timestamp.$extension")

        try {
            if (isRaw && characteristics != null && lastCaptureResult != null) {
                // Use DngCreator to save RAW image with correct metadata
                val dngCreator = DngCreator(characteristics, lastCaptureResult!!)
                FileOutputStream(file).use { output ->
                    dngCreator.writeImage(output, image)
                }
                dngCreator.close()
                Log.d(TAG, "RAW image saved: ${file.absolutePath}")
            } else {
                // Save regular JPEG
                val buffer = image.planes[0].buffer
                val bytes = ByteArray(buffer.remaining())
                buffer.get(bytes)
                FileOutputStream(file).use { it.write(bytes) }
                Log.d(TAG, "JPEG image saved: ${file.absolutePath}")
            }
            activeCaptureListener?.onCaptureSaved(file.absolutePath, isRaw)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to save image", e)
            activeCaptureListener?.onError("Failed to save image: ${e.message}")
        } finally {
            image.close()
            // Always restart preview after capture is fully done and saved
            startPreview(null)
        }
    }

    fun closeCamera() {
        try {
            captureSession?.close()
            captureSession = null
            cameraDevice?.close()
            cameraDevice = null
            previewImageReader?.close()
            previewImageReader = null
            captureImageReaderJpeg?.close()
            captureImageReaderJpeg = null
            captureImageReaderRaw?.close()
            captureImageReaderRaw = null
        } catch (e: Exception) {
            Log.e(TAG, "Error closing camera", e)
        }
        stopBackgroundThread()
    }

    companion object {
        private const val TAG = "CameraManager"
    }
}
