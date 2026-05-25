package com.anzym.astrocamera.imager

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.SurfaceTexture
import android.os.Bundle
import android.os.IBinder
import android.util.Log
import android.view.TextureView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.anzym.astrocamera.R
import com.anzym.astrocamera.databinding.ActivityImagerBinding
import java.net.NetworkInterface
import java.util.Collections

class ImagerActivity : AppCompatActivity() {

    private lateinit var binding: ActivityImagerBinding
    private var imagerService: ImagerService? = null
    private var isBound = false

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(className: ComponentName, service: IBinder) {
            val binder = service as ImagerService.LocalBinder
            imagerService = binder.getService()
            isBound = true
            updateUi()
        }

        override fun onServiceDisconnected(arg0: ComponentName) {
            imagerService = null
            isBound = false
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        
        binding = ActivityImagerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Apply theme colors to views if night mode is activated globally (handled in MainActivity)
        applyNightVisionIfNeeded()

        binding.btnStopServer.setOnClickListener {
            stopImagerService()
            finish()
        }

        // Start Foreground Service
        val serviceIntent = Intent(this, ImagerService::class.java)
        ContextCompat.startForegroundService(this, serviceIntent)
        bindService(serviceIntent, serviceConnection, Context.BIND_AUTO_CREATE)

        // Setup Local TextureView listener
        binding.cameraTextureView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                // If service is already bound, we could open camera, but the service handles opening the camera.
                // We'll let the service handle writing to our texture view if it's open, but for simplicity
                // in astrophotography, the local preview is optional and the service streams frames wirelessly.
                Log.d(TAG, "TextureView available")
            }

            override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {}
            override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean = true
            override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}
        }
    }

    private fun updateUi() {
        val ip = getLocalIpAddress()
        binding.textIpAddress.text = "IP Address: $ip:8080"
        binding.textClientConnections.text = "Listening for remote WebSocket connection..."
    }

    private fun stopImagerService() {
        if (isBound) {
            unbindService(serviceConnection)
            isBound = false
        }
        val serviceIntent = Intent(this, ImagerService::class.java)
        stopService(serviceIntent)
        Toast.makeText(this, "Imager server stopped", Toast.LENGTH_SHORT).show()
    }

    private fun getLocalIpAddress(): String {
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            for (intf in Collections.list(interfaces)) {
                val addrs = Collections.list(intf.inetAddresses)
                for (addr in addrs) {
                    if (!addr.isLoopbackAddress) {
                        val sAddr = addr.hostAddress
                        val isIPv4 = sAddr.indexOf(':') < 0
                        if (isIPv4) {
                            // Prefer Wi-Fi address (typically wlan0) or hotspot address (ap0)
                            if (intf.name.contains("wlan") || intf.name.contains("ap") || intf.name.contains("p2p")) {
                                return sAddr
                            }
                        }
                    }
                }
            }
            // Fallback to any non-loopback ipv4
            for (intf in Collections.list(interfaces)) {
                val addrs = Collections.list(intf.inetAddresses)
                for (addr in addrs) {
                    if (!addr.isLoopbackAddress) {
                        val sAddr = addr.hostAddress
                        if (sAddr.indexOf(':') < 0) return sAddr
                    }
                }
            }
        } catch (ex: Exception) {
            Log.e(TAG, "Error getting IP", ex)
        }
        return "127.0.0.1"
    }

    private fun applyNightVisionIfNeeded() {
        val isNightMode = intent.getBooleanExtra("night_mode", false)
        if (isNightMode) {
            setTheme(R.style.Theme_AstroCameraRemote_Red)
            binding.imagerRoot.setBackgroundColor(ContextCompat.getColor(this, R.color.bg_red_mode))
            binding.textImagerHeader.setTextColor(ContextCompat.getColor(this, R.color.text_primary_red_mode))
            binding.cardServerStatus.setCardBackgroundColor(ContextCompat.getColor(this, R.color.surface_card_red_mode))
            binding.cardServerStatus.strokeColor = ContextCompat.getColor(this, R.color.text_primary_red_mode)
            binding.textStatusLabel.setTextColor(ContextCompat.getColor(this, R.color.text_primary_red_mode))
            binding.textIpAddress.setTextColor(ContextCompat.getColor(this, R.color.text_secondary_red_mode))
            binding.textClientConnections.setTextColor(ContextCompat.getColor(this, R.color.text_muted_red_mode))
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isBound) {
            unbindService(serviceConnection)
            isBound = false
        }
    }

    companion object {
        private const val TAG = "ImagerActivity"
    }
}
