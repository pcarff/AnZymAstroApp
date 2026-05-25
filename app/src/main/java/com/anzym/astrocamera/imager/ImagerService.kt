package com.anzym.astrocamera.imager

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.*
import android.util.Log
import androidx.core.app.NotificationCompat
import com.anzym.astrocamera.MainActivity
import com.anzym.astrocamera.R
import kotlinx.coroutines.*
import java.io.File

class ImagerService : Service() {

    private val binder = LocalBinder()
    
    private lateinit var cameraManager: CameraManager
    private lateinit var astroServer: AstroServer
    private lateinit var nsdManager: NsdManager
    
    private var nsdRegistrationListener: NsdManager.RegistrationListener? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    
    private var isSequenceRunning = false
    private var sequenceJob: Job? = null
    
    private val serviceScope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    inner class LocalBinder : Binder() {
        fun getService(): ImagerService = this@ImagerService
    }

    override fun onBind(intent: Intent?): IBinder {
        return binder
    }

    override fun onCreate() {
        super.onCreate()
        Log.d(TAG, "Creating Imager Foreground Service")
        
        // 1. Acquire Locks
        val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AstroCamera:ServerWakeLock").apply {
            acquire()
        }
        
        val wifiManager = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        wifiLock = wifiManager.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "AstroCamera:ServerWifiLock").apply {
            acquire()
        }

        // 2. Setup Foreground Notification
        createNotificationChannel()
        startServiceForeground()

        // 3. Initialize Camera
        cameraManager = CameraManager(applicationContext)
        cameraManager.previewFrameListener = object : CameraManager.PreviewFrameListener {
            private var lastFrameTime = 0L
            override fun onPreviewFrame(jpegBytes: ByteArray) {
                val now = System.currentTimeMillis()
                // Rate limit stream to max 10 FPS to save bandwidth and heat
                if (now - lastFrameTime >= 100) {
                    lastFrameTime = now
                    astroServer.broadcastPreview(jpegBytes)
                }
            }
        }
        cameraManager.openCamera()

        // 4. Initialize and Start Server
        astroServer = AstroServer(applicationContext, cameraManager) { command ->
            handleRemoteCommand(command)
        }
        astroServer.start(PORT)

        // 5. Register network service discovery (NSD)
        registerNsdService()
    }

    private fun handleRemoteCommand(command: ControlMessage) {
        when (command.action) {
            "update_settings" -> {
                val exposure = command.exposureNs ?: 100_000_000L
                val iso = command.iso ?: 800
                val focus = command.focus ?: 0.0f
                Log.d(TAG, "Update settings command: Exp: ${exposure/1000000}ms, ISO: $iso, Focus: $focus")
                cameraManager.updateManualSettings(exposure, iso, focus)
            }
            "capture_single" -> {
                val raw = command.raw ?: false
                Log.d(TAG, "Capture single command (RAW: $raw)")
                executeSingleCapture(raw)
            }
            "start_sequence" -> {
                val count = command.count ?: 10
                val delay = command.delaySeconds ?: 5
                val raw = command.raw ?: false
                Log.d(TAG, "Start sequence: Count: $count, Delay: $delay, RAW: $raw")
                startSequence(count, delay, raw)
            }
            "stop_sequence" -> {
                Log.d(TAG, "Stop sequence requested")
                stopSequence()
            }
        }
    }

    private fun executeSingleCapture(raw: Boolean) {
        serviceScope.launch {
            astroServer.broadcastTelemetry("Exposing image...")
            cameraManager.captureImage(raw, object : CameraManager.CaptureListener {
                override fun onCaptureSaved(filePath: String, isRaw: Boolean) {
                    val file = File(filePath)
                    astroServer.broadcastTelemetry("Image captured successfully", file.name)
                }

                override fun onError(message: String) {
                    astroServer.broadcastTelemetry("Capture error: $message")
                }
            })
        }
    }

    private fun startSequence(count: Int, delaySeconds: Int, raw: Boolean) {
        if (isSequenceRunning) return
        isSequenceRunning = true
        
        sequenceJob = serviceScope.launch {
            for (i in 1..count) {
                if (!isSequenceRunning) break
                
                astroServer.broadcastTelemetry("Sequence: Exposing $i/$count...")
                
                val completer = CompletableDeferred<String>()
                cameraManager.captureImage(raw, object : CameraManager.CaptureListener {
                    override fun onCaptureSaved(filePath: String, isRaw: Boolean) {
                        val file = File(filePath)
                        completer.complete(file.name)
                    }

                    override fun onError(message: String) {
                        Log.e(TAG, "Sequence frame $i failed: $message")
                        completer.complete("")
                    }
                })
                
                val fileName = completer.await()
                if (fileName.isNotEmpty()) {
                    astroServer.broadcastTelemetry("Sequence: Frame $i/$count saved", fileName)
                } else {
                    astroServer.broadcastTelemetry("Sequence: Frame $i/$count failed")
                }
                
                if (i < count && isSequenceRunning) {
                    // Delay loop with updates
                    for (s in 1..delaySeconds) {
                        if (!isSequenceRunning) break
                        val remaining = delaySeconds - s
                        astroServer.broadcastTelemetry("Sequence: Cooling $remaining s...", fileName.takeIf { it.isNotEmpty() })
                        delay(1000)
                    }
                }
            }
            isSequenceRunning = false
            astroServer.broadcastTelemetry("Sequence finished")
        }
    }

    private fun stopSequence() {
        isSequenceRunning = false
        sequenceJob?.cancel()
        sequenceJob = null
        astroServer.broadcastTelemetry("Sequence cancelled")
    }

    private fun registerNsdService() {
        nsdManager = getSystemService(Context.NSD_SERVICE) as NsdManager
        
        val serviceInfo = NsdServiceInfo().apply {
            serviceName = "AstroCamera-${Build.MODEL.replace(" ", "-")}"
            serviceType = "_astrocamera._tcp"
            port = PORT
        }

        nsdRegistrationListener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(NsdServiceInfo: NsdServiceInfo) {
                Log.i(TAG, "NSD Service registered: ${NsdServiceInfo.serviceName}")
            }

            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                Log.e(TAG, "NSD Registration failed: $errorCode")
            }

            override fun onServiceUnregistered(arg0: NsdServiceInfo) {
                Log.i(TAG, "NSD Service unregistered")
            }

            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                Log.e(TAG, "NSD Unregistration failed: $errorCode")
            }
        }

        try {
            nsdManager.registerService(serviceInfo, NsdManager.PROTOCOL_DNS_SD, nsdRegistrationListener)
        } catch (e: Exception) {
            Log.e(TAG, "Error registering NSD", e)
        }
    }

    private fun unregisterNsdService() {
        try {
            if (::nsdManager.isInitialized && nsdRegistrationListener != null) {
                nsdManager.unregisterService(nsdRegistrationListener)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error unregistering NSD", e)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Astro Imager Server Channel",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps the camera server alive while running in the background."
            }
            val notificationManager = getSystemService(NotificationManager::class.java)
            notificationManager.createNotificationChannel(channel)
        }
    }

    private fun startServiceForeground() {
        val notificationIntent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this, 0, notificationIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Astro Imager Server Running")
            .setContentText("Listening for connection requests on port $PORT...")
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentIntent(pendingIntent)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        Log.d(TAG, "Destroying Imager Foreground Service")
        
        stopSequence()
        unregisterNsdService()
        astroServer.stop()
        cameraManager.closeCamera()
        
        wakeLock?.let {
            if (it.isHeld) it.release()
        }
        wifiLock?.let {
            if (it.isHeld) it.release()
        }
        
        serviceScope.cancel()
    }

    companion object {
        private const val TAG = "ImagerService"
        private const val CHANNEL_ID = "astro_imager_channel"
        private const val NOTIFICATION_ID = 4444
        private const val PORT = 8080
    }
}
