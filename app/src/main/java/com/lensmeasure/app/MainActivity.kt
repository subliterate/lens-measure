package com.lensmeasure.app

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import com.lensmeasure.app.ar.ArMeasureFragment
import com.lensmeasure.app.auto.AutoMeasureFragment
import com.lensmeasure.app.data.HistoryRepository
import com.lensmeasure.app.databinding.ActivityMainBinding
import com.lensmeasure.app.math.UnitSystem
import com.lensmeasure.app.reference.ReferenceMeasureFragment
import com.lensmeasure.app.tilt.TiltMeasureFragment
import com.lensmeasure.app.ui.HelpDialogFragment
import com.lensmeasure.app.ui.HistoryDialogFragment

class MainActivity : AppCompatActivity() {

    enum class AppMode {
        AUTO,
        AR,
        REFERENCE,
        TILT
    }

    private lateinit var binding: ActivityMainBinding
    private lateinit var historyRepo: HistoryRepository
    private var currentMode: AppMode? = null
    private var unitSystem: UnitSystem = UnitSystem.METRIC

    private val cameraPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            binding.permissionOverlay.visibility = View.GONE
            launchInitialMode()
        } else {
            binding.permissionOverlay.visibility = View.VISIBLE
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        historyRepo = HistoryRepository(applicationContext)
        unitSystem = historyRepo.getUnitSystem()
        updateUnitButton()

        setupTopBar()

        binding.btnGrantPermission.setOnClickListener {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }

        if (hasCameraPermission()) {
            binding.permissionOverlay.visibility = View.GONE
            if (savedInstanceState == null) {
                launchInitialMode()
            }
        } else {
            binding.permissionOverlay.visibility = View.VISIBLE
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun hasCameraPermission(): Boolean {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
    }

    private fun launchInitialMode() {
        switchToMode(AppMode.AUTO)
    }

    private fun setupTopBar() {
        binding.tabModeAuto.setOnClickListener { switchToMode(AppMode.AUTO) }
        binding.tabModeAr.setOnClickListener { switchToMode(AppMode.AR) }
        binding.tabModeReference.setOnClickListener { switchToMode(AppMode.REFERENCE) }
        binding.tabModeTilt.setOnClickListener { switchToMode(AppMode.TILT) }

        binding.btnUnitToggle.setOnClickListener {
            unitSystem = if (unitSystem == UnitSystem.METRIC) UnitSystem.IMPERIAL else UnitSystem.METRIC
            historyRepo.setUnitSystem(unitSystem)
            updateUnitButton()
            notifyActiveFragmentUnits()
        }

        binding.btnHistory.setOnClickListener {
            HistoryDialogFragment().show(supportFragmentManager, "history")
        }

        binding.btnHelp.setOnClickListener {
            HelpDialogFragment().show(supportFragmentManager, "help")
        }
    }

    fun switchToMode(mode: AppMode) {
        if (!hasCameraPermission()) return
        if (currentMode == mode) return
        currentMode = mode

        val fragment = when (mode) {
            AppMode.AUTO -> AutoMeasureFragment()
            AppMode.AR -> ArMeasureFragment()
            AppMode.REFERENCE -> ReferenceMeasureFragment()
            AppMode.TILT -> TiltMeasureFragment()
        }

        supportFragmentManager.beginTransaction()
            .replace(R.id.fragmentContainer, fragment)
            .commit()

        updateModeTabUi(mode)
    }

    private fun updateModeTabUi(mode: AppMode) {
        val activeColor = Color.rgb(0, 229, 255)
        val inactiveColor = Color.rgb(148, 163, 184)
        val activeBg = R.drawable.bg_glass_card

        binding.tabModeAuto.setTextColor(if (mode == AppMode.AUTO) activeColor else inactiveColor)
        binding.tabModeAr.setTextColor(if (mode == AppMode.AR) activeColor else inactiveColor)
        binding.tabModeReference.setTextColor(if (mode == AppMode.REFERENCE) activeColor else inactiveColor)
        binding.tabModeTilt.setTextColor(if (mode == AppMode.TILT) activeColor else inactiveColor)

        binding.tabModeAuto.setBackgroundResource(if (mode == AppMode.AUTO) activeBg else 0)
        binding.tabModeAr.setBackgroundResource(if (mode == AppMode.AR) activeBg else 0)
        binding.tabModeReference.setBackgroundResource(if (mode == AppMode.REFERENCE) activeBg else 0)
        binding.tabModeTilt.setBackgroundResource(if (mode == AppMode.TILT) activeBg else 0)
    }

    private fun updateUnitButton() {
        binding.btnUnitToggle.text = if (unitSystem == UnitSystem.METRIC) "cm" else "in"
    }

    private fun notifyActiveFragmentUnits() {
        val active = supportFragmentManager.findFragmentById(R.id.fragmentContainer)
        when (active) {
            is AutoMeasureFragment -> active.onUnitSystemChanged(unitSystem)
            is ArMeasureFragment -> active.onUnitSystemChanged(unitSystem)
            is ReferenceMeasureFragment -> active.onUnitSystemChanged(unitSystem)
            is TiltMeasureFragment -> active.onUnitSystemChanged(unitSystem)
        }
    }
}
