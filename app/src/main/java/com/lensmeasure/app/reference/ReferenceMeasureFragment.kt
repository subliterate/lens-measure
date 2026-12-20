package com.lensmeasure.app.reference

import android.app.AlertDialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.exifinterface.media.ExifInterface
import androidx.fragment.app.Fragment
import com.lensmeasure.app.R
import com.lensmeasure.app.data.HistoryRepository
import com.lensmeasure.app.data.MeasurementRecord
import com.lensmeasure.app.data.ReferencePreset
import com.lensmeasure.app.databinding.FragmentReferenceBinding
import com.lensmeasure.app.math.Point2D
import com.lensmeasure.app.math.UnitFormatter
import com.lensmeasure.app.math.UnitSystem
import com.lensmeasure.app.vision.AutoObjectDetector
import com.lensmeasure.app.vision.DetectedShapeKind
import com.lensmeasure.app.vision.RayPlaneMath
import java.util.concurrent.Executors
import kotlin.math.abs

class ReferenceMeasureFragment : Fragment() {

    private var _binding: FragmentReferenceBinding? = null
    private val binding get() = _binding!!

    private lateinit var historyRepo: HistoryRepository
    private var cameraProvider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var torchEnabled = false

    private var currentPreset: ReferencePreset = ReferencePreset.DEFAULTS.first()
    private var currentSubMode: ReferenceSubMode = ReferenceSubMode.LINE
    private var frozenBitmap: Bitmap? = null
    private var lastSummary: ReferenceMeasurementSummary? = null

    private var autoDetector: AutoObjectDetector? = null
    private val scanExecutor = Executors.newSingleThreadExecutor()

    private val pickImageLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            loadImportedPhoto(uri)
        }
    }

    override fun onAttach(context: Context) {
        super.onAttach(context)
        historyRepo = HistoryRepository(context.applicationContext)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentReferenceBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.refCanvasView.setUnitSystem(historyRepo.getUnitSystem())
        binding.refCanvasView.setPreset(currentPreset)
        binding.refCanvasView.onMeasurementChanged = { summary ->
            lastSummary = summary
            _binding?.let { b ->
                b.tvRefPrimaryValue.text = summary.primaryLabel
                b.tvRefSecondaryValue.text = summary.secondaryLabel
            }
        }

        setupControls()
        updateSubModeUi()
        updatePresetUi()
        startCamera()
    }

    private fun setupControls() {
        binding.btnRefPreset.setOnClickListener { showPresetPicker() }

        binding.btnRefTorch.setOnClickListener {
            val cam = camera ?: return@setOnClickListener
            if (cam.cameraInfo.hasFlashUnit()) {
                torchEnabled = !torchEnabled
                cam.cameraControl.enableTorch(torchEnabled)
                binding.btnRefTorch.setTextColor(
                    if (torchEnabled) Color.rgb(255, 179, 0) else Color.rgb(148, 163, 184)
                )
            } else {
                Toast.makeText(requireContext(), "No flashlight available", Toast.LENGTH_SHORT).show()
            }
        }

        binding.btnRefSubLine.setOnClickListener { switchSubMode(ReferenceSubMode.LINE) }
        binding.btnRefSubRect.setOnClickListener { switchSubMode(ReferenceSubMode.RECT) }
        binding.btnRefSubArea.setOnClickListener { switchSubMode(ReferenceSubMode.AREA) }

        binding.btnRefLockRef.setOnClickListener {
            val newLocked = !binding.refCanvasView.isReferenceLocked()
            binding.refCanvasView.setReferenceLocked(newLocked)
            binding.btnRefLockRef.text = if (newLocked) "🔒 Ref" else "🔓 Ref"
            binding.tvRefHint.text = if (newLocked) {
                "Reference locked · Drag cyan handles to measure"
            } else {
                "Align amber handles to ${currentPreset.name}"
            }
        }

        binding.btnRefAutoScan.setOnClickListener {
            runOneTapAutoScan()
        }

        binding.btnRefFreeze.setOnClickListener {
            if (frozenBitmap == null) {
                val snap = binding.refPreviewView.bitmap
                if (snap != null) {
                    enterFrozenMode(snap)
                } else {
                    Toast.makeText(requireContext(), "Camera warming up...", Toast.LENGTH_SHORT).show()
                }
            } else {
                exitFrozenMode()
            }
        }

        binding.btnRefGallery.setOnClickListener {
            pickImageLauncher.launch("image/*")
        }

        binding.btnRefReset.setOnClickListener {
            binding.refCanvasView.setReferenceLocked(false)
            binding.btnRefLockRef.text = "🔓 Ref"
            binding.refCanvasView.resetHandles()
        }

        binding.btnRefAddNode.setOnClickListener {
            binding.refCanvasView.addMeasureNode()
        }

        binding.btnRefSave.setOnClickListener {
            saveAnnotatedMeasurement()
        }
    }

    fun onUnitSystemChanged(newUnit: UnitSystem) {
        _binding?.refCanvasView?.setUnitSystem(newUnit)
    }

    private fun switchSubMode(mode: ReferenceSubMode) {
        currentSubMode = mode
        binding.refCanvasView.setSubMode(mode)
        updateSubModeUi()
    }

    private fun updateSubModeUi() {
        val activeBg = R.drawable.bg_glass_pill
        val activeColor = Color.rgb(0, 229, 255)
        val inactiveColor = Color.rgb(148, 163, 184)

        binding.btnRefSubLine.setTextColor(if (currentSubMode == ReferenceSubMode.LINE) activeColor else inactiveColor)
        binding.btnRefSubRect.setTextColor(if (currentSubMode == ReferenceSubMode.RECT) activeColor else inactiveColor)
        binding.btnRefSubArea.setTextColor(if (currentSubMode == ReferenceSubMode.AREA) activeColor else inactiveColor)

        binding.btnRefSubLine.setBackgroundResource(if (currentSubMode == ReferenceSubMode.LINE) activeBg else 0)
        binding.btnRefSubRect.setBackgroundResource(if (currentSubMode == ReferenceSubMode.RECT) activeBg else 0)
        binding.btnRefSubArea.setBackgroundResource(if (currentSubMode == ReferenceSubMode.AREA) activeBg else 0)
    }

    private fun updatePresetUi() {
        binding.btnRefPreset.text = "Ref: ${currentPreset.name} ▾"
        binding.tvRefHint.text = if (currentPreset.isRectangular) {
            "Align 4 amber corners to ${currentPreset.name}"
        } else {
            "Align amber bar across ${currentPreset.name}"
        }
    }

    private fun showPresetPicker() {
        val presets = ReferencePreset.DEFAULTS
        val labels = presets.map { "${it.name}  (${it.description})" }.toTypedArray() + "Custom Reference Size..."

        AlertDialog.Builder(requireContext())
            .setTitle("Select Reference Object")
            .setItems(labels) { _, which ->
                if (which < presets.size) {
                    currentPreset = presets[which]
                    binding.refCanvasView.setPreset(currentPreset)
                    binding.btnRefLockRef.text = "🔓 Ref"
                    updatePresetUi()
                } else {
                    showCustomRefDialog()
                }
            }
            .show()
    }

    private fun showCustomRefDialog() {
        val dialogView = layoutInflater.inflate(R.layout.dialog_custom_ref, null)
        val etW = dialogView.findViewById<EditText>(R.id.etCustomWidthMm)
        val etH = dialogView.findViewById<EditText>(R.id.etCustomHeightMm)

        AlertDialog.Builder(requireContext())
            .setView(dialogView)
            .setPositiveButton("Apply") { _, _ ->
                val w = etW.text.toString().toDoubleOrNull()
                val h = etH.text.toString().toDoubleOrNull()
                if (w == null || w <= 0.5) {
                    Toast.makeText(requireContext(), "Enter a valid width in mm", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                currentPreset = ReferencePreset(
                    id = "custom",
                    name = if (h != null && h > 0.5) "Custom (${w.toInt()}×${h.toInt()}mm)" else "Custom (${w.toInt()}mm)",
                    widthMm = w,
                    heightMm = if (h != null && h > 0.5) h else null,
                    description = "Custom user reference"
                )
                binding.refCanvasView.setPreset(currentPreset)
                binding.btnRefLockRef.text = "🔓 Ref"
                updatePresetUi()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun enterFrozenMode(bitmap: Bitmap) {
        frozenBitmap?.recycle()
        frozenBitmap = bitmap
        binding.refFrozenImage.setImageBitmap(bitmap)
        binding.refFrozenImage.visibility = View.VISIBLE
        binding.refPreviewView.visibility = View.INVISIBLE
        binding.refCanvasView.setLoupeSourceBitmap(bitmap)
        binding.btnRefFreeze.text = "LIVE"
        binding.tvRefHint.text = "Photo frozen · Drag corners (loupe enabled)"
    }

    private fun exitFrozenMode() {
        binding.refCanvasView.setLoupeSourceBitmap(null)
        binding.refFrozenImage.setImageDrawable(null)
        binding.refFrozenImage.visibility = View.GONE
        binding.refPreviewView.visibility = View.VISIBLE
        frozenBitmap?.recycle()
        frozenBitmap = null
        binding.btnRefFreeze.text = "SNAP"
        updatePresetUi()
    }

    private fun loadImportedPhoto(uri: Uri) {
        try {
            val resolver = requireContext().contentResolver
            val decoded = resolver.openInputStream(uri)?.use { stream ->
                val opts = BitmapFactory.Options().apply { inSampleSize = 1 }
                BitmapFactory.decodeStream(stream, null, opts)
            } ?: return

            // Apply EXIF rotation if present
            val rotated = try {
                resolver.openInputStream(uri)?.use { exifStream ->
                    val exif = ExifInterface(exifStream)
                    val angle = when (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                        ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                        ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                        ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                        else -> 0f
                    }
                    if (angle != 0f) {
                        val m = Matrix().apply { postRotate(angle) }
                        Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, m, true).also {
                            if (it != decoded) decoded.recycle()
                        }
                    } else decoded
                } ?: decoded
            } catch (_: Exception) {
                decoded
            }

            enterFrozenMode(rotated)
        } catch (e: Exception) {
            Toast.makeText(requireContext(), "Could not load image: ${e.localizedMessage}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(requireContext())
        future.addListener({
            val provider = future.get()
            cameraProvider = provider
            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(binding.refPreviewView.surfaceProvider)
            }
            try {
                provider.unbindAll()
                camera = provider.bindToLifecycle(viewLifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview)
            } catch (e: Exception) {
                Toast.makeText(requireContext(), "Camera error: ${e.localizedMessage}", Toast.LENGTH_SHORT).show()
            }
        }, ContextCompat.getMainExecutor(requireContext()))
    }

    private fun saveAnnotatedMeasurement() {
        val summary = binding.refCanvasView.getCurrentSummary()
        if (!summary.isValid) {
            Toast.makeText(requireContext(), "Align the reference handles first", Toast.LENGTH_SHORT).show()
            return
        }

        val w = binding.refCanvasView.width.coerceAtLeast(1)
        val h = binding.refCanvasView.height.coerceAtLeast(1)
        val outBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(outBmp)

        if (frozenBitmap != null) {
            binding.refFrozenImage.draw(canvas)
        } else {
            val liveBmp = binding.refPreviewView.bitmap
            if (liveBmp != null) {
                canvas.drawBitmap(liveBmp, 0f, 0f, null)
                liveBmp.recycle()
            } else {
                canvas.drawColor(Color.BLACK)
            }
        }
        binding.refCanvasView.draw(canvas)

        val uri = historyRepo.saveSnapshotToGallery(outBmp, "PhotoRuler")
        outBmp.recycle()

        historyRepo.addRecord(
            MeasurementRecord(
                id = System.currentTimeMillis(),
                timestampMs = System.currentTimeMillis(),
                mode = "PHOTO RULER",
                subMode = currentSubMode.name,
                primaryLabel = summary.primaryLabel,
                details = "${summary.secondaryLabel}${if (uri != null) " · Photo saved" else ""}",
                snapshotUri = uri?.toString()
            )
        )
        Toast.makeText(requireContext(), "Saved ${summary.primaryLabel} to History & Gallery", Toast.LENGTH_SHORT).show()
    }

    private fun runOneTapAutoScan() {
        // Freeze live preview automatically if not yet frozen
        val sourceBmp = frozenBitmap ?: binding.refPreviewView.bitmap?.also { snap ->
            enterFrozenMode(snap)
        }
        if (sourceBmp == null || sourceBmp.isRecycled) {
            Toast.makeText(requireContext(), "Wait for camera frame or load a photo first", Toast.LENGTH_SHORT).show()
            return
        }

        val viewW = binding.refCanvasView.width.toFloat()
        val viewH = binding.refCanvasView.height.toFloat()
        if (viewW < 20f || viewH < 20f) return

        val copyBmp = sourceBmp.copy(Bitmap.Config.ARGB_8888, false)
        val presetSnapshot = currentPreset
        val refLocked = binding.refCanvasView.isReferenceLocked()
        binding.tvRefHint.text = "Scanning reference & objects..."

        scanExecutor.execute {
            try {
                if (autoDetector == null) {
                    autoDetector = AutoObjectDetector(streamMode = false)
                }
                val det = autoDetector!!

                // Step 1: Auto-snap 4 amber corners to rectangular reference object if unlocked
                var detectedRefQuad: List<Point2D>? = null
                if (!refLocked && presetSnapshot.isRectangular && presetSnapshot.heightMm != null) {
                    val aspect = presetSnapshot.widthMm / presetSnapshot.heightMm
                    detectedRefQuad = det.findReferenceQuad(copyBmp, viewW, viewH, aspect)
                }

                // Step 2: Detect all straight & curved objects in the photo
                val objects = det.analyzeBitmap(copyBmp, viewW, viewH, runFineLabeling = true)
                val targetObj = objects.firstOrNull { obj ->
                    if (detectedRefQuad == null) true
                    else {
                        val rx = detectedRefQuad.map { it.x }.average()
                        val ry = detectedRefQuad.map { it.y }.average()
                        abs(obj.shape.obb.center.x - rx) > 40.0 || abs(obj.shape.obb.center.y - ry) > 40.0
                    }
                }

                activity?.runOnUiThread {
                    val b = _binding ?: return@runOnUiThread
                    if (detectedRefQuad != null) {
                        b.refCanvasView.setReferenceCorners(detectedRefQuad)
                    }

                    if (targetObj != null) {
                        val shape = targetObj.shape
                        val chosenSubMode = when (shape.kind) {
                            DetectedShapeKind.RECTANGLE -> ReferenceSubMode.RECT
                            else -> ReferenceSubMode.AREA
                        }
                        val snapPts = when (shape.kind) {
                            DetectedShapeKind.RECTANGLE -> shape.quadCorners
                            DetectedShapeKind.CIRCLE -> {
                                val cf = shape.circleFit
                                if (cf != null) {
                                    RayPlaneMath.sampleEllipsePoints(cf.center, cf.radius, cf.radius, 0.0, count = 12)
                                } else shape.quadCorners
                            }
                            DetectedShapeKind.ELLIPSE -> {
                                val ef = shape.ellipseFit
                                if (ef != null) {
                                    RayPlaneMath.sampleEllipsePoints(ef.center, ef.semiMajor, ef.semiMinor, ef.angleRad, count = 12)
                                } else shape.quadCorners
                            }
                            DetectedShapeKind.CURVED_FREEFORM -> {
                                // Subsample smooth contour to 10 draggable handles for easy fine-tuning
                                val c = shape.contour
                                if (c.size > 10) {
                                    val step = c.size.toDouble() / 10.0
                                    List(10) { i -> c[(i * step).toInt().coerceIn(0, c.lastIndex)] }
                                } else c
                            }
                        }
                        currentSubMode = chosenSubMode
                        updateSubModeUi()
                        b.refCanvasView.setMeasurementPoints(snapPts, chosenSubMode)

                        val cal = b.refCanvasView.getCurrentCalibration()
                        val metrics = cal?.let { RayPlaneMath.measureShapeWithCalibration(shape, it, presetSnapshot.name) }
                        if (metrics != null) {
                            val unit = historyRepo.getUnitSystem()
                            val mainTxt = if (metrics.diameterMeters != null) {
                                "${targetObj.label}: Ø ${UnitFormatter.formatLengthMeters(metrics.diameterMeters, unit)}"
                            } else {
                                "${targetObj.label}: ${UnitFormatter.formatLengthMeters(metrics.widthMeters, unit)} × ${UnitFormatter.formatLengthMeters(metrics.heightMeters, unit)}"
                            }
                            b.tvRefPrimaryValue.text = mainTxt
                            b.tvRefSecondaryValue.text = "${shape.kind.name} · Area ${UnitFormatter.formatAreaSqMeters(metrics.areaSqMeters, unit)}"
                        }
                        b.tvRefHint.text = buildString {
                            if (detectedRefQuad != null) append("Ref snapped ✓ · ")
                            append("Detected ${targetObj.label} (${shape.kind.name.lowercase()})")
                        }
                    } else if (detectedRefQuad != null) {
                        b.tvRefHint.text = "Snapped ${presetSnapshot.name} ✓ · Drag cyan handles to measure"
                    } else {
                        b.tvRefHint.text = "No clear high-contrast edges found · Align handles manually"
                    }
                }
            } finally {
                copyBmp.recycle()
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        cameraProvider?.unbindAll()
        autoDetector?.close()
        autoDetector = null
        scanExecutor.shutdownNow()
        frozenBitmap?.recycle()
        frozenBitmap = null
        _binding = null
    }
}
