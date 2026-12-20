package com.lensmeasure.app.tilt

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.SeekBar
import android.widget.Toast
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import com.lensmeasure.app.data.HistoryRepository
import com.lensmeasure.app.data.MeasurementRecord
import com.lensmeasure.app.databinding.FragmentTiltBinding
import com.lensmeasure.app.math.TiltMath
import com.lensmeasure.app.math.UnitFormatter
import com.lensmeasure.app.math.UnitSystem
import kotlin.math.asin
import kotlin.math.sqrt

class TiltMeasureFragment : Fragment(), SensorEventListener {

    private var _binding: FragmentTiltBinding? = null
    private val binding get() = _binding!!

    private lateinit var historyRepo: HistoryRepository
    private lateinit var sensorManager: SensorManager
    private var rotationSensor: Sensor? = null
    private var gravitySensor: Sensor? = null
    private var cameraProvider: ProcessCameraProvider? = null

    private var unitSystem: UnitSystem = UnitSystem.METRIC
    private var cameraHeightMeters: Double = 1.50

    // Low-pass filtered pitch & roll in radians
    private var filteredPitchRad: Double = 0.0
    private var filteredRollRad: Double = 0.0
    private var hasSensorSample = false

    private var lockedBaseDistanceM: Double? = null
    private var lockedHeightM: Double? = null

    private val rotMatrix = FloatArray(9)

    override fun onAttach(context: Context) {
        super.onAttach(context)
        historyRepo = HistoryRepository(context.applicationContext)
        sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        rotationSensor = sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
            ?: sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
        gravitySensor = sensorManager.getDefaultSensor(Sensor.TYPE_GRAVITY)
            ?: sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentTiltBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        unitSystem = historyRepo.getUnitSystem()
        val savedCm = historyRepo.getCameraHeightCm()
        cameraHeightMeters = savedCm / 100.0

        // SeekBar range: 30 cm .. 250 cm (progress 0..220)
        binding.seekCameraHeight.max = 220
        binding.seekCameraHeight.progress = (savedCm - 30).coerceIn(0, 220)
        updateCameraHeightLabel()

        binding.seekCameraHeight.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val cm = progress + 30
                cameraHeightMeters = cm / 100.0
                if (fromUser) historyRepo.setCameraHeightCm(cm)
                updateCameraHeightLabel()
                refreshReadouts()
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })

        binding.btnTiltAction.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            onActionButtonPressed()
        }

        binding.btnTiltReset.setOnClickListener {
            resetMeasurement()
        }

        binding.btnTiltSave.setOnClickListener {
            saveTiltMeasurement()
        }

        startCamera()
        refreshReadouts()
    }

    override fun onResume() {
        super.onResume()
        unitSystem = historyRepo.getUnitSystem()
        updateCameraHeightLabel()
        val activeSensor = rotationSensor ?: gravitySensor
        if (activeSensor != null) {
            sensorManager.registerListener(this, activeSensor, SensorManager.SENSOR_DELAY_UI)
        } else {
            Toast.makeText(requireContext(), "No tilt sensor available on this device", Toast.LENGTH_LONG).show()
        }
    }

    override fun onPause() {
        super.onPause()
        sensorManager.unregisterListener(this)
    }

    fun onUnitSystemChanged(newUnit: UnitSystem) {
        unitSystem = newUnit
        updateCameraHeightLabel()
        refreshReadouts()
    }

    private fun updateCameraHeightLabel() {
        _binding?.tvCameraHeightValue?.text = UnitFormatter.formatLengthMeters(cameraHeightMeters, unitSystem)
    }

    private fun onActionButtonPressed() {
        if (lockedBaseDistanceM == null) {
            val d = TiltMath.computeGroundDistanceMeters(cameraHeightMeters, filteredPitchRad)
            if (d == null) {
                Toast.makeText(requireContext(), "Tilt camera DOWN toward the object's base on the ground", Toast.LENGTH_SHORT).show()
                return
            }
            lockedBaseDistanceM = d
            lockedHeightM = null
            binding.btnTiltAction.text = "Lock Top"
            binding.tvTiltInstruction.text = "Step 2: Tilt up to object TOP & tap Lock Top"
        } else if (lockedHeightM == null) {
            val d = lockedBaseDistanceM!!
            val h = TiltMath.computeObjectHeightMeters(cameraHeightMeters, d, filteredPitchRad)
            if (h == null) {
                Toast.makeText(requireContext(), "Aim crosshair at the top of the object", Toast.LENGTH_SHORT).show()
                return
            }
            lockedHeightM = h
            binding.btnTiltAction.text = "Measure Again"
            binding.tvTiltInstruction.text = "Locked! Tap 💾 to save or Measure Again"
        } else {
            resetMeasurement()
        }
        refreshReadouts()
    }

    private fun resetMeasurement() {
        lockedBaseDistanceM = null
        lockedHeightM = null
        binding.btnTiltAction.text = "Lock Base"
        binding.tvTiltInstruction.text = "Step 1: Aim at object BASE on ground & tap Lock Base"
        refreshReadouts()
    }

    override fun onSensorChanged(event: SensorEvent) {
        val rawPitch: Double
        val rawRoll: Double

        when (event.sensor.type) {
            Sensor.TYPE_ROTATION_VECTOR, Sensor.TYPE_GAME_ROTATION_VECTOR -> {
                SensorManager.getRotationMatrixFromVector(rotMatrix, event.values)
                // Row 2 of R is world-UP expressed in device coords: (R[6], R[7], R[8]).
                // Rear camera optical axis is (0, 0, -1), so dot(camDir, worldUp) = -R[8].
                val camUp = (-rotMatrix[8]).coerceIn(-1f, 1f).toDouble()
                val rightUp = rotMatrix[6].coerceIn(-1f, 1f).toDouble()
                rawPitch = asin(camUp)
                rawRoll = asin(rightUp)
            }
            Sensor.TYPE_GRAVITY, Sensor.TYPE_ACCELEROMETER -> {
                val gx = event.values[0].toDouble()
                val gy = event.values[1].toDouble()
                val gz = event.values[2].toDouble()
                val norm = sqrt(gx * gx + gy * gy + gz * gz)
                if (norm < 1.0) return
                rawPitch = asin((-gz / norm).coerceIn(-1.0, 1.0))
                rawRoll = asin((gx / norm).coerceIn(-1.0, 1.0))
            }
            else -> return
        }

        if (!hasSensorSample) {
            filteredPitchRad = rawPitch
            filteredRollRad = rawRoll
            hasSensorSample = true
        } else {
            val alpha = 0.18
            filteredPitchRad += alpha * (rawPitch - filteredPitchRad)
            filteredRollRad += alpha * (rawRoll - filteredRollRad)
        }

        _binding?.tiltOverlayView?.updateAngles(
            pitchDegrees = Math.toDegrees(filteredPitchRad).toFloat(),
            rollDegrees = Math.toDegrees(filteredRollRad).toFloat(),
            isBaseLocked = lockedBaseDistanceM != null,
            isTopLocked = lockedHeightM != null
        )
        refreshReadouts()
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun refreshReadouts() {
        val b = _binding ?: return
        val distM = lockedBaseDistanceM ?: TiltMath.computeGroundDistanceMeters(cameraHeightMeters, filteredPitchRad)
        b.tvTiltDistance.text = distM?.let { UnitFormatter.formatLengthMeters(it, unitSystem) } ?: "--"

        val heightM = when {
            lockedHeightM != null -> lockedHeightM
            lockedBaseDistanceM != null -> TiltMath.computeObjectHeightMeters(
                cameraHeightMeters,
                lockedBaseDistanceM!!,
                filteredPitchRad
            )
            else -> null
        }
        b.tvTiltHeight.text = heightM?.let { UnitFormatter.formatLengthMeters(it, unitSystem) } ?: "--"
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(requireContext())
        future.addListener({
            val provider = future.get()
            cameraProvider = provider
            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(binding.tiltPreviewView.surfaceProvider)
            }
            try {
                provider.unbindAll()
                provider.bindToLifecycle(viewLifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview)
            } catch (_: Exception) {
            }
        }, ContextCompat.getMainExecutor(requireContext()))
    }

    private fun saveTiltMeasurement() {
        val d = lockedBaseDistanceM ?: TiltMath.computeGroundDistanceMeters(cameraHeightMeters, filteredPitchRad)
        if (d == null) {
            Toast.makeText(requireContext(), "Aim at the base and lock a distance first", Toast.LENGTH_SHORT).show()
            return
        }
        val h = lockedHeightM ?: TiltMath.computeObjectHeightMeters(cameraHeightMeters, d, filteredPitchRad)

        val primary = if (h != null) {
            "H: ${UnitFormatter.formatLengthMeters(h, unitSystem)}"
        } else {
            "D: ${UnitFormatter.formatLengthMeters(d, unitSystem)}"
        }
        val details = buildString {
            append("Distance: ${UnitFormatter.formatLengthMeters(d, unitSystem)}")
            append(" · Cam H: ${UnitFormatter.formatLengthMeters(cameraHeightMeters, unitSystem)}")
        }

        // Capture snapshot of camera preview + overlay
        val w = binding.tiltOverlayView.width.coerceAtLeast(1)
        val hPx = binding.tiltOverlayView.height.coerceAtLeast(1)
        val bmp = Bitmap.createBitmap(w, hPx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val previewBmp = binding.tiltPreviewView.bitmap
        if (previewBmp != null) {
            canvas.drawBitmap(previewBmp, 0f, 0f, null)
            previewBmp.recycle()
        } else {
            canvas.drawColor(Color.BLACK)
        }
        binding.tiltOverlayView.draw(canvas)
        val uri = historyRepo.saveSnapshotToGallery(bmp, "TiltHeight")
        bmp.recycle()

        historyRepo.addRecord(
            MeasurementRecord(
                id = System.currentTimeMillis(),
                timestampMs = System.currentTimeMillis(),
                mode = "TILT HEIGHT",
                subMode = if (h != null) "HEIGHT" else "DISTANCE",
                primaryLabel = primary,
                details = if (uri != null) "$details · Photo saved" else details,
                snapshotUri = uri?.toString()
            )
        )
        Toast.makeText(requireContext(), "Saved $primary to History & Gallery", Toast.LENGTH_SHORT).show()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        cameraProvider?.unbindAll()
        _binding = null
    }
}
