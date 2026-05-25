package com.anzym.astrocamera.imager

import android.content.Context
import android.os.BatteryManager
import android.os.Environment
import android.os.StatFs
import android.util.Log
import io.ktor.http.*
import io.ktor.serialization.kotlinx.json.*
import io.ktor.server.application.*
import io.ktor.server.engine.*
import io.ktor.server.cio.*
import io.ktor.server.plugins.contentnegotiation.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.server.websocket.*
import io.ktor.websocket.*
import kotlinx.coroutines.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

@Serializable
data class ControlMessage(
    val action: String,
    val exposureNs: Long? = null,
    val iso: Int? = null,
    val focus: Float? = null,
    val raw: Boolean? = null,
    val count: Int? = null,
    val delaySeconds: Int? = null
)

@Serializable
data class TelemetryMessage(
    val battery: Int,
    val storageGb: Double,
    val status: String,
    val lastCapturedFile: String? = null
)

class AstroServer(
    private val context: Context,
    private val cameraManager: CameraManager,
    private val onCommandReceived: (ControlMessage) -> Unit
) {
    private var serverEngine: CIOApplicationEngine? = null
    private val activeSessions = Collections.newSetFromMap(ConcurrentHashMap<DefaultWebSocketSession, Boolean>())
    private val scope = CoroutineScope(Dispatchers.Default + Job())

    fun start(port: Int = 8080) {
        serverEngine = embeddedServer(CIO, port = port) {
            install(WebSockets)
            install(ContentNegotiation) {
                json(Json {
                    ignoreUnknownKeys = true
                })
            }

            routing {
                // WebSocket for telemetry, control, and binary preview frame streaming
                webSocket("/control") {
                    activeSessions.add(this)
                    Log.i(TAG, "New WebSocket connection accepted")
                    
                    // Send initial telemetry status
                    sendTelemetry(this)

                    try {
                        for (frame in incoming) {
                            if (frame is Frame.Text) {
                                val text = frame.readText()
                                try {
                                    val msg = Json.decodeFromString<ControlMessage>(text)
                                    onCommandReceived(msg)
                                } catch (e: Exception) {
                                    Log.e(TAG, "Error decoding message: $text", e)
                                }
                            }
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "WebSocket session error", e)
                    } finally {
                        activeSessions.remove(this)
                        Log.i(TAG, "WebSocket connection closed")
                    }
                }

                // File download endpoint for captured astrophotos
                get("/download/{filename}") {
                    val filename = call.parameters["filename"] ?: return@get call.respond(HttpStatusCode.BadRequest)
                    val directory = File(this@AstroServer.context.getExternalFilesDir(null), "astrophotos")
                    val file = File(directory, filename)
                    if (file.exists() && file.isFile) {
                        call.respondFile(file)
                    } else {
                        call.respond(HttpStatusCode.NotFound)
                    }
                }

                // Gallery list endpoint
                get("/gallery") {
                    val directory = File(this@AstroServer.context.getExternalFilesDir(null), "astrophotos")
                    if (!directory.exists()) {
                        call.respond(emptyList<String>())
                        return@get
                    }
                    val files = directory.listFiles()?.map { it.name } ?: emptyList()
                    call.respond(files)
                }
            }
        }.apply {
            start(wait = false)
        }
        
        // Start background telemetry loop
        startTelemetryLoop()
        Log.i(TAG, "Ktor Server started on port $port")
    }

    fun broadcastPreview(jpegBytes: ByteArray) {
        scope.launch {
            activeSessions.forEach { session ->
                try {
                    if (session.isActive) {
                        session.send(Frame.Binary(true, jpegBytes))
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to send preview frame to a client")
                }
            }
        }
    }

    fun broadcastTelemetry(status: String, lastFile: String? = null) {
        scope.launch {
            val telemetry = getTelemetry(status, lastFile)
            val jsonText = Json.encodeToString(telemetry)
            activeSessions.forEach { session ->
                try {
                    if (session.isActive) {
                        session.send(Frame.Text(jsonText))
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to send telemetry update")
                }
            }
        }
    }

    private suspend fun sendTelemetry(session: DefaultWebSocketSession) {
        val telemetry = getTelemetry("Connected", null)
        session.send(Frame.Text(Json.encodeToString(telemetry)))
    }

    private fun getTelemetry(status: String, lastFile: String?): TelemetryMessage {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val batteryPct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)

        val stat = StatFs(Environment.getExternalStorageDirectory().path)
        val bytesAvailable = stat.blockSizeLong * stat.availableBlocksLong
        val storageGb = bytesAvailable.toDouble() / (1024 * 1024 * 1024)

        return TelemetryMessage(
            battery = batteryPct,
            storageGb = Math.round(storageGb * 10.0) / 10.0, // round to 1 decimal place
            status = status,
            lastCapturedFile = lastFile
        )
    }

    private fun startTelemetryLoop() {
        scope.launch {
            while (isActive) {
                delay(3000) // update telemetry every 3 seconds
                broadcastTelemetry("Idle", null)
            }
        }
    }

    fun stop() {
        scope.cancel()
        serverEngine?.stop(1000, 2000)
        Log.i(TAG, "Ktor Server stopped")
    }

    companion object {
        private const val TAG = "AstroServer"
    }
}
