package com.anzym.astrocamera

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.anzym.astrocamera.databinding.ActivityMainBinding
import com.anzym.astrocamera.imager.ImagerActivity
import com.anzym.astrocamera.controller.ControllerActivity

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private var isNightMode = false

    private val requiredPermissions = mutableListOf(
        Manifest.permission.CAMERA,
        Manifest.permission.ACCESS_FINE_LOCATION,
        Manifest.permission.ACCESS_COARSE_LOCATION
    ).apply {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            add(Manifest.permission.FOREGROUND_SERVICE)
        }
    }.toTypedArray()

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val cameraGranted = permissions[Manifest.permission.CAMERA] ?: false
        val locationGranted = permissions[Manifest.permission.ACCESS_FINE_LOCATION] ?: false
        
        if (cameraGranted && locationGranted) {
            Toast.makeText(this, "Permissions Granted", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(this, "Camera and Location permissions are required for the app to function.", Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // 1. Request permissions if not granted
        checkAndRequestPermissions()

        // 2. Setup Red Night Mode switch
        binding.switchNightMode.setOnCheckedChangeListener { _, isChecked ->
            isNightMode = isChecked
            applyNightVision(isChecked)
        }

        // 3. Setup Imager mode card
        binding.cardImager.setOnClickListener {
            if (hasAllPermissions()) {
                val intent = Intent(this, ImagerActivity::class.java).apply {
                    putExtra("night_mode", isNightMode)
                }
                startActivity(intent)
            } else {
                checkAndRequestPermissions()
            }
        }

        // 4. Setup Controller mode card
        binding.cardController.setOnClickListener {
            if (hasAllPermissions()) {
                val intent = Intent(this, ControllerActivity::class.java).apply {
                    putExtra("night_mode", isNightMode)
                }
                startActivity(intent)
            } else {
                checkAndRequestPermissions()
            }
        }
    }

    private fun hasAllPermissions(): Boolean {
        return requiredPermissions.all {
            ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun checkAndRequestPermissions() {
        val permissionsToRequest = requiredPermissions.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (permissionsToRequest.isNotEmpty()) {
            permissionLauncher.launch(permissionsToRequest.toTypedArray())
        }
    }

    private fun applyNightVision(enable: Boolean) {
        if (enable) {
            setTheme(R.style.Theme_AstroCameraRemote_Red)
            binding.mainRoot.setBackgroundColor(ContextCompat.getColor(this, R.color.bg_red_mode))
            binding.appTitle.setTextColor(ContextCompat.getColor(this, R.color.text_primary_red_mode))
            binding.appSubtitle.setTextColor(ContextCompat.getColor(this, R.color.text_secondary_red_mode))
            binding.switchNightMode.setTextColor(ContextCompat.getColor(this, R.color.text_primary_red_mode))
            
            binding.cardImager.setCardBackgroundColor(ContextCompat.getColor(this, R.color.surface_card_red_mode))
            binding.cardImager.strokeColor = ContextCompat.getColor(this, R.color.text_primary_red_mode)
            binding.imagerTitle.setTextColor(ContextCompat.getColor(this, R.color.text_primary_red_mode))
            binding.imagerDesc.setTextColor(ContextCompat.getColor(this, R.color.text_secondary_red_mode))

            binding.cardController.setCardBackgroundColor(ContextCompat.getColor(this, R.color.surface_card_red_mode))
            binding.cardController.strokeColor = ContextCompat.getColor(this, R.color.text_primary_red_mode)
            binding.controllerTitle.setTextColor(ContextCompat.getColor(this, R.color.text_primary_red_mode))
            binding.controllerDesc.setTextColor(ContextCompat.getColor(this, R.color.text_secondary_red_mode))
        } else {
            setTheme(R.style.Theme_AstroCameraRemote)
            binding.mainRoot.setBackgroundColor(ContextCompat.getColor(this, R.color.bg_dark))
            binding.appTitle.setTextColor(ContextCompat.getColor(this, R.color.white))
            binding.appSubtitle.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
            binding.switchNightMode.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
            
            binding.cardImager.setCardBackgroundColor(ContextCompat.getColor(this, R.color.surface_card))
            binding.cardImager.strokeColor = ContextCompat.getColor(this, R.color.primary_orange)
            binding.imagerTitle.setTextColor(ContextCompat.getColor(this, R.color.primary_orange))
            binding.imagerDesc.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))

            binding.cardController.setCardBackgroundColor(ContextCompat.getColor(this, R.color.surface_card))
            binding.cardController.strokeColor = ContextCompat.getColor(this, R.color.accent_red)
            binding.controllerTitle.setTextColor(ContextCompat.getColor(this, R.color.accent_red))
            binding.controllerDesc.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
        }
    }
}
