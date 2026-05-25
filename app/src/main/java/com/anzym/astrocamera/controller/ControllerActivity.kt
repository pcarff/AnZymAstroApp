package com.anzym.astrocamera.controller

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.nsd.NsdServiceInfo
import android.os.Bundle
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import android.view.ViewGroup
import android.widget.TextView
import com.anzym.astrocamera.R
import com.anzym.astrocamera.databinding.ActivityControllerBinding
import com.anzym.astrocamera.imager.ControlMessage
import com.anzym.astrocamera.imager.TelemetryMessage
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.*
import okio.ByteString
import java.net.InetAddress

class ControllerActivity : AppCompatActivity(), NsdHelper.NsdDiscoveryListener {

    private lateinit var binding: ActivityControllerBinding
    private lateinit var nsdHelper: NsdHelper
    private var webSocket: WebSocket? = null
    private val client = OkHttpClient()

    private val discoveredServers = mutableListOf<NsdServiceInfo>()
    private lateinit var serverListAdapter: ServerListAdapter

    // Shutter speed options
    private val shutterLabels = arrayOf(
        "1/1000s", "1/500s", "1/250s", "1/125s", "1/60s", "1/30s", 
        "1/15s", "1/8s", "1/4s", "1/2s", "1s", "2s", "5s", "10s", "15s", "30s"
    )
    private val shutterValuesNs = longArrayOf(
        1_000_000L, 2_000_000L, 4_000_000L, 8_000_000L, 16_666_666L, 33_333_333L, 
        66_666_666L, 125_000_000L, 250_000_000L, 500_000_000L, 1_000_000_000L, 
        2_000_000_000L, 5_000_000_000L, 10_000_000_000L, 15_000_000_000L, 30_000_000_000L
    )

    // ISO options
    private val isoLabels = arrayOf("100", "200", "400", "800", "1600", "3200", "6400")
    private val isoValues = intArrayOf(100, 200, 400, 800, 1600, 3200, 6400)

    // Focus state (diopters, 0.0 = infinity)
    private var focusDistance = 0.0f
    private var selectedShutterNs = 100_000_000L // 1/10s default
    private var selectedIso = 800

    // Zoom Loupe State
    private var zoomEnabled = false
    private var zoomPercentX = 0.5f
    private var zoomPercentY = 0.5f
    private val cropSize = 100 // crop box size in pixels

    private var isSequenceRunning = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityControllerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        applyNightVisionIfNeeded()
        setupSpinners()
        setupFocusControls()
        setupTriggerControls()
        setupDiscoveryList()
        setupPreviewTouchListener()

        nsdHelper = NsdHelper(this, this)
        nsdHelper.startDiscovery()
    }

    private fun setupSpinners() {
        // Shutter Spinner
        val shutterAdapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, shutterLabels).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        binding.spinnerShutter.adapter = shutterAdapter
        binding.spinnerShutter.setSelection(9) // 1/2s
        binding.spinnerShutter.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p0: AdapterView<*>?, p1: View?, index: Int, p3: Long) {
                selectedShutterNs = shutterValuesNs[index]
                sendSettingsUpdate()
            }
            override fun onNothingSelected(p0: AdapterView<*>?) {}
        }

        // ISO Spinner
        val isoAdapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, isoLabels).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        binding.spinnerIso.adapter = isoAdapter
        binding.spinnerIso.setSelection(3) // ISO 800
        binding.spinnerIso.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p0: AdapterView<*>?, p1: View?, index: Int, p3: Long) {
                selectedIso = isoValues[index]
                sendSettingsUpdate()
            }
            override fun onNothingSelected(p0: AdapterView<*>?) {}
        }
    }

    private fun setupFocusControls() {
        // Seekbar ranges 0 - 1000 representing 0.00 to 10.00 diopters (infinity to extreme macro)
        binding.seekbarFocus.max = 1000
        binding.seekbarFocus.progress = 0
        binding.seekbarFocus.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: android.widget.SeekBar?, progress: Int, fromUser: Boolean) {
                focusDistance = progress / 100.0f
                binding.textFocusValue.text = String.format("%.2f", focusDistance)
                if (fromUser) {
                    sendSettingsUpdate()
                }
            }
            override fun onStartTrackingTouch(p0: android.widget.SeekBar?) {}
            override fun onStopTrackingTouch(p0: android.widget.SeekBar?) {}
        })

        // Fine Adjustment Buttons
        binding.btnFocusMinusLarge.setOnClickListener { adjustFocus(-0.10f) }
        binding.btnFocusMinusSmall.setOnClickListener { adjustFocus(-0.01f) }
        binding.btnFocusPlusSmall.setOnClickListener { adjustFocus(0.01f) }
        binding.btnFocusPlusLarge.setOnClickListener { adjustFocus(0.10f) }
    }

    private fun adjustFocus(delta: Float) {
        focusDistance = (focusDistance + delta).coerceIn(0.0f, 10.0f)
        binding.seekbarFocus.progress = (focusDistance * 100).toInt()
        binding.textFocusValue.text = String.format("%.2f", focusDistance)
        sendSettingsUpdate()
    }

    private fun setupTriggerControls() {
        binding.btnTrigger.setOnClickListener {
            val captureRaw = binding.cbCaptureRaw.isChecked
            val command = ControlMessage(action = "capture_single", raw = captureRaw)
            sendWebSocketCommand(command)
        }

        binding.btnTriggerSequence.setOnClickListener {
            if (isSequenceRunning) {
                // Cancel sequence
                val command = ControlMessage(action = "stop_sequence")
                sendWebSocketCommand(command)
                binding.btnTriggerSequence.text = "Start Sequence"
                isSequenceRunning = false
            } else {
                // Start sequence
                val count = binding.etIntervalCount.text.toString().toIntOrNull() ?: 10
                val delay = binding.etIntervalDelay.text.toString().toIntOrNull() ?: 5
                val captureRaw = binding.cbCaptureRaw.isChecked
                
                val command = ControlMessage(
                    action = "start_sequence",
                    count = count,
                    delaySeconds = delay,
                    raw = captureRaw
                )
                sendWebSocketCommand(command)
                binding.btnTriggerSequence.text = "Cancel Sequence"
                isSequenceRunning = true
            }
        }
    }

    private fun setupDiscoveryList() {
        serverListAdapter = ServerListAdapter(discoveredServers) { serviceInfo ->
            connectToImager(serviceInfo.host, serviceInfo.port)
        }
        binding.rvServers.layoutManager = LinearLayoutManager(this)
        binding.rvServers.adapter = serverListAdapter
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupPreviewTouchListener() {
        binding.remotePreviewView.setOnTouchListener { v, event ->
            if (event.action == MotionEvent.ACTION_DOWN) {
                val viewWidth = v.width
                val viewHeight = v.height
                
                if (viewWidth > 0 && viewHeight > 0) {
                    zoomPercentX = event.x / viewWidth
                    zoomPercentY = event.y / viewHeight
                    zoomEnabled = true

                    // Position the overlay focus box on the main preview
                    val lp = binding.viewFocusBox.layoutParams as android.widget.FrameLayout.LayoutParams
                    lp.leftMargin = (event.x - binding.viewFocusBox.width / 2).toInt()
                    lp.topMargin = (event.y - binding.viewFocusBox.height / 2).toInt()
                    binding.viewFocusBox.layoutParams = lp
                    binding.viewFocusBox.visibility = View.VISIBLE
                    binding.cardZoomLoupe.visibility = View.VISIBLE
                }
            }
            true
        }
    }

    private fun connectToImager(host: InetAddress, port: Int) {
        val ip = host.hostAddress
        val url = "ws://$ip:$port/control"
        Log.i(TAG, "Connecting to WebSocket at $url")

        val request = Request.Builder().url(url).build()
        webSocket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                runOnUiThread {
                    binding.layoutDiscovery.visibility = View.GONE
                    binding.layoutPreviewContainer.visibility = View.VISIBLE
                    Toast.makeText(this@ControllerActivity, "Connected to Telescope Camera!", Toast.LENGTH_SHORT).show()
                    sendSettingsUpdate()
                }
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                // This is a binary frame containing the JPEG preview stream
                val byteArray = bytes.toByteArray()
                val bitmap = BitmapFactory.decodeByteArray(byteArray, 0, byteArray.size) ?: return
                
                runOnUiThread {
                    binding.remotePreviewView.setImageBitmap(bitmap)
                    
                    if (zoomEnabled) {
                        // Render Zoom Loupe
                        val px = (zoomPercentX * bitmap.width).toInt()
                        val py = (zoomPercentY * bitmap.height).toInt()
                        
                        val left = (px - cropSize / 2).coerceIn(0, bitmap.width - cropSize)
                        val top = (py - cropSize / 2).coerceIn(0, bitmap.height - cropSize)
                        
                        try {
                            val cropped = Bitmap.createBitmap(bitmap, left, top, cropSize, cropSize)
                            binding.imgZoomLoupe.setImageBitmap(cropped)
                        } catch (e: Exception) {
                            Log.e(TAG, "Error cropping zoom preview", e)
                        }
                    }
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                // This is a text frame containing telemetry updates
                try {
                    val telemetry = Json.decodeFromString<TelemetryMessage>(text)
                    runOnUiThread {
                        binding.textTelemetry.text = "Batt: ${telemetry.battery}% | Storage: ${telemetry.storageGb} GB"
                        binding.textPreviewStatus.text = "Status: ${telemetry.status}"
                        
                        if (telemetry.status.contains("finished") || telemetry.status.contains("cancelled")) {
                            binding.btnTriggerSequence.text = "Start Sequence"
                            isSequenceRunning = false
                        }
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to decode telemetry: $text", e)
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                runOnUiThread {
                    Toast.makeText(this@ControllerActivity, "Connection lost: ${t.message}", Toast.LENGTH_LONG).show()
                    binding.layoutDiscovery.visibility = View.VISIBLE
                    binding.layoutPreviewContainer.visibility = View.GONE
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                runOnUiThread {
                    Toast.makeText(this@ControllerActivity, "Disconnected from Server", Toast.LENGTH_SHORT).show()
                    binding.layoutDiscovery.visibility = View.VISIBLE
                    binding.layoutPreviewContainer.visibility = View.GONE
                }
            }
        })
    }

    private fun sendSettingsUpdate() {
        val command = ControlMessage(
            action = "update_settings",
            exposureNs = selectedShutterNs,
            iso = selectedIso,
            focus = focusDistance
        )
        sendWebSocketCommand(command)
    }

    private fun sendWebSocketCommand(command: ControlMessage) {
        val ws = webSocket
        if (ws != null) {
            val jsonText = Json.encodeToString(command)
            ws.send(jsonText)
        }
    }

    override fun onServiceFound(serviceInfo: NsdServiceInfo) {
        runOnUiThread {
            if (!discoveredServers.any { it.serviceName == serviceInfo.serviceName }) {
                discoveredServers.add(serviceInfo)
                serverListAdapter.notifyItemInserted(discoveredServers.size - 1)
            }
        }
    }

    override fun onServiceLost(serviceInfo: NsdServiceInfo) {
        runOnUiThread {
            val index = discoveredServers.indexOfFirst { it.serviceName == serviceInfo.serviceName }
            if (index != -1) {
                discoveredServers.removeAt(index)
                serverListAdapter.notifyItemRemoved(index)
            }
        }
    }

    private fun applyNightVisionIfNeeded() {
        val isNightMode = intent.getBooleanExtra("night_mode", false)
        if (isNightMode) {
            setTheme(R.style.Theme_AstroCameraRemote_Red)
            binding.controllerRoot.setBackgroundColor(ContextCompat.getColor(this, R.color.bg_red_mode))
            binding.layoutTopBar.setBackgroundColor(ContextCompat.getColor(this, R.color.surface_red_mode))
            binding.textControllerTitle.setTextColor(ContextCompat.getColor(this, R.color.text_primary_red_mode))
            binding.textTelemetry.setTextColor(ContextCompat.getColor(this, R.color.text_secondary_red_mode))
            binding.layoutBottomControls.setBackgroundColor(ContextCompat.getColor(this, R.color.surface_red_mode))
            binding.textFocusValue.setTextColor(ContextCompat.getColor(this, R.color.text_primary_red_mode))
            binding.btnFocusMinusLarge.setTextColor(ContextCompat.getColor(this, R.color.text_primary_red_mode))
            binding.btnFocusMinusSmall.setTextColor(ContextCompat.getColor(this, R.color.text_primary_red_mode))
            binding.btnFocusPlusLarge.setTextColor(ContextCompat.getColor(this, R.color.text_primary_red_mode))
            binding.btnFocusPlusSmall.setTextColor(ContextCompat.getColor(this, R.color.text_primary_red_mode))
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        nsdHelper.stopDiscovery()
        webSocket?.close(1000, "Activity destroyed")
    }

    // Recycler view adapter for found servers list
    private class ServerListAdapter(
        private val servers: List<NsdServiceInfo>,
        private val onClick: (NsdServiceInfo) -> Unit
    ) : RecyclerView.Adapter<ServerListAdapter.ViewHolder>() {

        class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val textName: TextView = view.findViewById(android.R.id.text1)
            val textDetails: TextView = view.findViewById(android.R.id.text2)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val view = android.view.LayoutInflater.from(parent.context)
                .inflate(android.R.layout.simple_list_item_2, parent, false)
            return ViewHolder(view)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val service = servers[position]
            holder.textName.text = service.serviceName
            holder.textName.setTextColor(android.graphics.Color.WHITE)
            holder.textDetails.text = "${service.host?.hostAddress ?: "Resolving..."}:${service.port}"
            holder.textDetails.setTextColor(android.graphics.Color.GRAY)
            holder.itemView.setOnClickListener { onClick(service) }
        }

        override fun getItemCount() = servers.size
    }

    companion object {
        private const val TAG = "ControllerActivity"
    }
}
