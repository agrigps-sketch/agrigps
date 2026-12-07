package com.example.agrigpsphone

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.PrintWriter
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : Activity(), LocationListener {

    private lateinit var locationManager: LocationManager
    private lateinit var ipInput: EditText
    private lateinit var statusText: TextView
    private lateinit var directionBanner: TextView

    private val sendExecutor = Executors.newSingleThreadExecutor()
    private val listenExecutor = Executors.newSingleThreadExecutor()

    @Volatile private var socket: Socket? = null
    @Volatile private var writer: PrintWriter? = null
    @Volatile private var isRunning = false
    private var lastPulseTime = 0L

    private val port = 5005

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 48, 36, 36)
            setBackgroundColor(Color.parseColor("#121212"))
        }

        val title = TextView(this).apply {
            text = "AGRI GPS - SAMSUNG A52 (USB)"
            textSize = 20f
            setTextColor(Color.WHITE)
        }

        ipInput = EditText(this).apply {
            hint = "IP USB de la Tablet (ej. 192.168.42.129)"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            setSingleLine(true)
        }

        val button = Button(this).apply {
            text = "CONECTAR Y TRANSMITIR"
        }

        directionBanner = TextView(this).apply {
            text = "ESPERANDO SEÑAL"
            textSize = 34f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.DKGRAY)
            setPadding(20, 60, 20, 60)
        }

        statusText = TextView(this).apply {
            text = "GPS desconectado"
            textSize = 16f
            setTextColor(Color.LTGRAY)
            setPadding(0, 24, 0, 0)
        }

        layout.addView(title)
        layout.addView(ipInput)
        layout.addView(button)
        layout.addView(directionBanner)
        layout.addView(statusText)

        setContentView(layout)

        button.setOnClickListener {
            if (ipInput.text.isBlank()) {
                statusText.text = "Escribe la IP USB de la tablet"
                return@setOnClickListener
            }
            isRunning = true
            startGPS()
        }
    }

    private fun startGPS() {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                ),
                100
            )
            return
        }

        try {
            locationManager.requestLocationUpdates(
                LocationManager.GPS_PROVIDER,
                250L,
                0f,
                this
            )
            statusText.text = "Buscando satelites GPS en A52..."
        } catch (e: Exception) {
            statusText.text = "Error GPS: ${e.message}"
        }
    }

    override fun onLocationChanged(location: Location) {
        if (!isRunning) return

        val latitude = location.latitude
        val longitude = location.longitude
        val accuracy = location.accuracy
        val speed = if (location.hasSpeed()) location.speed else 0f
        val bearing = if (location.hasBearing()) location.bearing else 0f
        val timestamp = location.time / 1000.0

        val json = String.format(
            Locale.US,
            "{\"latitude\":%.8f,\"longitude\":%.8f,\"accuracy\":%.2f,\"speed\":%.2f,\"bearing\":%.2f,\"timestamp\":%.3f}",
            latitude, longitude, accuracy, speed, bearing, timestamp
        )

        val tabletIP = ipInput.text.toString().trim()

        sendExecutor.execute {
            try {
                if (socket == null || socket?.isConnected != true || socket?.isClosed == true) {
                    closeConnection()
                    val newSocket = Socket()
                    newSocket.tcpNoDelay = true
                    newSocket.connect(InetSocketAddress(tabletIP, port), 3000)

                    socket = newSocket
                    writer = PrintWriter(newSocket.getOutputStream(), true)
                    startListeningPulses(newSocket)
                }

                writer?.println(json)
                writer?.flush()

                runOnUiThread {
                    statusText.text = String.format(
                        Locale.US,
                        "USB ACTIVO | Precision: %.1f m | Vel: %.1f m/s\nLat: %.6f  Lon: %.6f",
                        accuracy, speed, latitude, longitude
                    )
                }
            } catch (e: Exception) {
                closeConnection()
                runOnUiThread {
                    statusText.text = "Error USB/TCP: ${e.message}"
                }
            }
        }
    }

    private fun startListeningPulses(activeSocket: Socket) {
        listenExecutor.execute {
            try {
                val reader = BufferedReader(InputStreamReader(activeSocket.getInputStream()))
                var line: String?
                while (isRunning && reader.readLine().also { line = it } != null) {
                    val cmd = line ?: continue
                    runOnUiThread { handlePulseCommand(cmd) }
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun handlePulseCommand(cmd: String) {
        val parts = cmd.split(":")
        val dir = parts[0]
        val cm = parts.getOrNull(1) ?: "0"

        when (dir) {
            "IZQUIERDA" -> {
                directionBanner.text = "<<< IZQUIERDA ($cm cm)"
                directionBanner.setBackgroundColor(Color.parseColor("#D32F2F"))
                triggerHapticPulse(isLeft = true)
            }
            "DERECHA" -> {
                directionBanner.text = "DERECHA ($cm cm) >>>"
                directionBanner.setBackgroundColor(Color.parseColor("#1976D2"))
                triggerHapticPulse(isLeft = false)
            }
            else -> {
                directionBanner.text = "EN LINEA ($cm cm)"
                directionBanner.setBackgroundColor(Color.parseColor("#2E7D32"))
            }
        }
    }

    private fun triggerHapticPulse(isLeft: Boolean) {
        val now = System.currentTimeMillis()
        if (now - lastPulseTime < 700L) return
        lastPulseTime = now

        val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
            vm.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val pattern = if (isLeft) {
                longArrayOf(0, 120)
            } else {
                longArrayOf(0, 90, 80, 90)
            }
            vibrator.vibrate(VibrationEffect.createWaveform(pattern, -1))
        }
    }

    private fun closeConnection() {
        try {
            writer?.close()
            socket?.close()
        } catch (_: Exception) {
        }
        writer = null
        socket = null
    }

    override fun onDestroy() {
        super.onDestroy()
        isRunning = false
        locationManager.removeUpdates(this)
        sendExecutor.execute { closeConnection() }
        sendExecutor.shutdown()
        listenExecutor.shutdown()
    }
}
