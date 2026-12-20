package com.lensmeasure.app.auto

import android.app.AlertDialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.widget.SeekBar
import android.widget.Toast
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import com.google.ar.core.ArCoreApk
import com.google.ar.core.Config
import com.google.ar.core.DepthPoint
import com.google.ar.core.Frame
import com.google.ar.core.Plane
import com.google.ar.core.Session
import com.google.ar.core.TrackingState
import com.lensmeasure.app.ar.BackgroundRenderer
import com.lensmeasure.app.ar.DisplayRotationHelper
import com.lensmeasure.app.data.HistoryRepository
import com.lensmeasure.app.data.MeasurementRecord
import com.lensmeasure.app.data.ReferencePreset
import com.lensmeasure.app.databinding.FragmentAutoBinding
import com.lensmeasure.app.math.HomographySolver
import com.lensmeasure.app.math.Point2D
import com.lensmeasure.app.math.UnitFormatter
import com.lensmeasure.app.math.UnitSystem
import com.lensmeasure.app.math.Vec3
import com.lensmeasure.app.vision.AutoMetricDimensions
import com.lensmeasure.app.vision.AutoObjectDetector
import com.lensmeasure.app.vision.DetectedShapeKind
import com.lensmeasure.app.vision.MeasurementTracker
import com.lensmeasure.app.vision.RawAutoDetection
import com.lensmeasure.app.vision.RayPlaneMath
import com.lensmeasure.app.vision.TrackedAutoObject
import com.lensmeasure.app.vision.YuvConverter
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.abs

enum class AutoScaleMode(val label: String) {
    AR_3D("AR 3D"),
    AUTO_REF_CARD("Auto Ref Card"),
    PINHOLE_DIST("Distance Est.")
}

/**
 * Instant Object Recognition & Automatic Measurement Mode ("Auto AI").
 *
 * Recognizes everyday objects on-device via ML Kit + fits exact straight edges, circles,
 * ellipses, and smooth continuous curves via ContourExtractor/ShapeFitter, then automatically
 * computes real-world dimensions using:
 *   1) ARCore 3D Depth / Plane Ray-Plane Intersection (zero reference card needed!), OR
 *   2) Automatic Credit-Card Homography Detection (works on any Android phone), OR
 *   3) Camera2 Optical Pinhole Intrinsics + Distance Estimation (universal fallback).
 */
class AutoMeasureFragment : Fragment(), GLSurfaceView.Renderer {

    private var _binding: FragmentAutoBinding? = null
    private val binding get() = _binding!!

    private lateinit var historyRepo: HistoryRepository
    private lateinit var displayRotationHelper: DisplayRotationHelper

    private var detector: AutoObjectDetector? = null
    private val tracker = MeasurementTracker(emaAlpha = 0.30, maxMissedFrames = 2)
    private val visionExecutor = Executors.newSingleThreadExecutor()
    private val visionBusy = AtomicBoolean(false)
    private val mainHandler = Handler(Looper.getMainLooper())

    // ARCore backend state
    private var arSupported = false
    private var arSession: Session? = null
    private var arInstallRequested = false
    private var arDepthEnabled = false
    private val backgroundRenderer = BackgroundRenderer()
    private val viewMatrix = FloatArray(16)
    private val projMatrix = FloatArray(16)
    private val vpMatrix = FloatArray(16)

    // CameraX backend state
    private var cameraProvider: ProcessCameraProvider? = null
    private var focalLengthMm: Double = 4.2
    private var sensorWidthMm: Double = 5.6
    private var estimatedDistanceM: Double = 0.50

    // Runtime UI state
    @Volatile
    private var scaleMode: AutoScaleMode = AutoScaleMode.PINHOLE_DIST

    @Volatile
    private var unitSystem: UnitSystem = UnitSystem.METRIC

    @Volatile
    private var isPaused: Boolean = false

    @Volatile
    private var surfaceWidth: Int = 1

    @Volatile
    private var surfaceHeight: Int = 1

    @Volatile
    private var lastAnalysisMs: Long = 0L

    @Volatile
    private var selectedTrackId: Int? = null

    @Volatile
    private var latestTrackedObjects: List<TrackedAutoObject> = emptyList()

    @Volatile
    private var latestRefQuad: List<Point2D>? = null

    override fun onAttach(context: Context) {
        super.onAttach(context)
        historyRepo = HistoryRepository(context.applicationContext)
        displayRotationHelper = DisplayRotationHelper(context.applicationContext)
        readRearCameraIntrinsics(context.applicationContext)
        arSupported = runCatching {
            !ArCoreApk.getInstance().checkAvailability(context).isUnsupported
        }.getOrDefault(false)
        scaleMode = if (arSupported) AutoScaleMode.AR_3D else AutoScaleMode.AUTO_REF_CARD
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentAutoBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        unitSystem = historyRepo.getUnitSystem()
        detector = AutoObjectDetector(streamMode = true)

        binding.autoArSurfaceView.apply {
            preserveEGLContextOnPause = true
            setEGLContextClientVersion(2)
            setEGLConfigChooser(8, 8, 8, 8, 16, 0)
            setRenderer(this@AutoMeasureFragment)
            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
        }

        binding.autoOverlayView.onObjectTapped = { tapped ->
            selectedTrackId = tapped?.trackId
            refreshOverlayAndCard()
        }

        setupControls()
        updateScaleModeUi()
    }

    private fun setupControls() {
        binding.btnAutoScaleSource.setOnClickListener { showScaleSourceDialog() }

        binding.seekAutoDistance.max = 285 // 15 cm .. 300 cm
        binding.seekAutoDistance.progress = ((estimatedDistanceM * 100.0).toInt() - 15).coerceIn(0, 285)
        binding.tvAutoDistanceVal.text = UnitFormatter.formatLengthMeters(estimatedDistanceM, unitSystem)
        binding.seekAutoDistance.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                estimatedDistanceM = (progress + 15) / 100.0
                binding.tvAutoDistanceVal.text = UnitFormatter.formatLengthMeters(estimatedDistanceM, unitSystem)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })

        binding.btnAutoPause.setOnClickListener {
            isPaused = !isPaused
            binding.btnAutoPause.text = if (isPaused) "▶" else "⏸"
            binding.tvAutoStatus.text = if (isPaused) "Frozen · Tap any object to inspect" else "Live auto-recognition active"
        }

        binding.btnAutoClearSelection.setOnClickListener {
            selectedTrackId = null
            tracker.clear()
            latestTrackedObjects = emptyList()
            latestRefQuad = null
            isPaused = false
            binding.btnAutoPause.text = "⏸"
            refreshOverlayAndCard()
        }

        binding.btnAutoCaptureSave.setOnClickListener {
            captureAndSaveAutoMeasurement()
        }
    }

    fun onUnitSystemChanged(newUnit: UnitSystem) {
        unitSystem = newUnit
        _binding?.tvAutoDistanceVal?.text = UnitFormatter.formatLengthMeters(estimatedDistanceM, unitSystem)
        refreshOverlayAndCard()
    }

    private fun showScaleSourceDialog() {
        val modes = if (arSupported) {
            listOf(AutoScaleMode.AR_3D, AutoScaleMode.AUTO_REF_CARD, AutoScaleMode.PINHOLE_DIST)
        } else {
            listOf(AutoScaleMode.AUTO_REF_CARD, AutoScaleMode.PINHOLE_DIST)
        }
        val labels = modes.map { mode ->
            when (mode) {
                AutoScaleMode.AR_3D -> "AR 3D Depth & Planes (Zero-card automatic)"
                AutoScaleMode.AUTO_REF_CARD -> "Auto Ref Card (Place credit card in view)"
                AutoScaleMode.PINHOLE_DIST -> "Distance Estimate (Optical pinhole lens)"
            }
        }.toTypedArray()

        AlertDialog.Builder(requireContext())
            .setTitle("Automatic Scale Calibration")
            .setItems(labels) { _, which ->
                val chosen = modes[which]
                if (chosen != scaleMode) {
                    stopActiveBackend()
                    scaleMode = chosen
                    tracker.clear()
                    latestTrackedObjects = emptyList()
                    latestRefQuad = null
                    updateScaleModeUi()
                    startActiveBackend()
                }
            }
            .show()
    }

    private fun updateScaleModeUi() {
        val b = _binding ?: return
        b.btnAutoScaleSource.text = "Scale: ${scaleMode.label} ▾"
        b.autoDistanceSliderCard.visibility = if (scaleMode == AutoScaleMode.PINHOLE_DIST) View.VISIBLE else View.GONE
        b.autoArSurfaceView.visibility = if (scaleMode == AutoScaleMode.AR_3D) View.VISIBLE else View.GONE
        b.autoCameraPreview.visibility = if (scaleMode == AutoScaleMode.AR_3D) View.GONE else View.VISIBLE
        b.tvAutoStatus.text = when (scaleMode) {
            AutoScaleMode.AR_3D -> "Scanning surfaces & recognizing objects..."
            AutoScaleMode.AUTO_REF_CARD -> "Place a credit card next to object for auto mm scale"
            AutoScaleMode.PINHOLE_DIST -> "Set approx. distance for instant lens sizing"
        }
    }

    override fun onResume() {
        super.onResume()
        unitSystem = historyRepo.getUnitSystem()
        startActiveBackend()
    }

    override fun onPause() {
        super.onPause()
        stopActiveBackend()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        stopActiveBackend()
        arSession?.close()
        arSession = null
        detector?.close()
        detector = null
        visionExecutor.shutdownNow()
        _binding = null
    }

    private fun startActiveBackend() {
        if (scaleMode == AutoScaleMode.AR_3D) {
            if (initArSession()) {
                try {
                    arSession?.resume()
                    binding.autoArSurfaceView.onResume()
                    displayRotationHelper.onResume()
                } catch (_: Exception) {
                    fallbackToCameraX()
                }
            } else {
                fallbackToCameraX()
            }
        } else {
            startCameraXAnalysis()
        }
    }

    private fun stopActiveBackend() {
        displayRotationHelper.onPause()
        _binding?.autoArSurfaceView?.onPause()
        runCatching { arSession?.pause() }
        runCatching { cameraProvider?.unbindAll() }
    }

    private fun fallbackToCameraX() {
        arSupported = false
        scaleMode = AutoScaleMode.AUTO_REF_CARD
        updateScaleModeUi()
        startCameraXAnalysis()
    }

    // ---- ARCore Backend ----

    private fun initArSession(): Boolean {
        if (arSession != null) return true
        val act = activity ?: return false
        return try {
            val avail = ArCoreApk.getInstance().checkAvailability(act)
            if (avail.isUnsupported) return false
            if (ArCoreApk.getInstance().requestInstall(act, !arInstallRequested) == ArCoreApk.InstallStatus.INSTALL_REQUESTED) {
                arInstallRequested = true
                return false
            }
            val session = Session(act)
            val cfg = Config(session).apply {
                planeFindingMode = Config.PlaneFindingMode.HORIZONTAL_AND_VERTICAL
                instantPlacementMode = Config.InstantPlacementMode.LOCAL_Y_UP
                focusMode = Config.FocusMode.AUTO
                if (session.isDepthModeSupported(Config.DepthMode.AUTOMATIC)) {
                    depthMode = Config.DepthMode.AUTOMATIC
                    arDepthEnabled = true
                } else {
                    depthMode = Config.DepthMode.DISABLED
                    arDepthEnabled = false
                }
            }
            session.configure(cfg)
            arSession = session
            true
        } catch (_: Throwable) {
            false
        }
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0.05f, 0.07f, 0.09f, 1.0f)
        backgroundRenderer.createOnGlThread()
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        surfaceWidth = width.coerceAtLeast(1)
        surfaceHeight = height.coerceAtLeast(1)
        GLES20.glViewport(0, 0, surfaceWidth, surfaceHeight)
        displayRotationHelper.onSurfaceChanged(surfaceWidth, surfaceHeight)
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        val session = arSession ?: return
        if (scaleMode != AutoScaleMode.AR_3D) return

        try {
            session.setCameraTextureName(backgroundRenderer.textureId)
            displayRotationHelper.updateSessionIfNeeded(session)
            val frame = session.update()
            backgroundRenderer.draw(frame)

            if (isPaused) return
            val now = System.currentTimeMillis()
            if (now - lastAnalysisMs < 280L || !visionBusy.compareAndSet(false, true)) return
            lastAnalysisMs = now

            val camera = frame.camera
            val isTracking = camera.trackingState == TrackingState.TRACKING
            if (!isTracking) {
                visionBusy.set(false)
                mainHandler.post {
                    _binding?.tvAutoStatus?.text = "Move phone slowly to lock 3D scale..."
                }
                return
            }

            camera.getProjectionMatrix(projMatrix, 0, 0.05f, 100f)
            camera.getViewMatrix(viewMatrix, 0)
            Matrix.multiplyMM(vpMatrix, 0, projMatrix, 0, viewMatrix, 0)
            val invVp = RayPlaneMath.invertMatrix4x4(vpMatrix)

            // Grab AR camera intrinsics (focal length in pixels) and dominant tracked plane or center depth
            val intrinsics = camera.imageIntrinsics
            val arFocalPx = ((intrinsics.focalLength[0] + intrinsics.focalLength[1]) * 0.5).toDouble()
            val arImgW = intrinsics.imageDimensions[0].coerceAtLeast(1)
            val arImgH = intrinsics.imageDimensions[1].coerceAtLeast(1)

            val centerHit = findArReferencePlaneAndDistance(frame, surfaceWidth / 2f, surfaceHeight / 2f)
            val camImage = runCatching { frame.acquireCameraImage() }.getOrNull()
            if (camImage == null) {
                visionBusy.set(false)
                return
            }

            // Convert ARCore YUV camera frame to upright portrait Bitmap right before closing Image
            val bitmap = try {
                YuvConverter.yuvImageToBitmap(camImage, rotationDegrees = 90, maxDimension = 480)
            } finally {
                camImage.close()
            }

            if (bitmap == null) {
                visionBusy.set(false)
                return
            }

            val viewW = surfaceWidth
            val viewH = surfaceHeight
            val scaleTag = if (centerHit.hasPlane) {
                if (arDepthEnabled) "AR Depth + Plane" else "AR Plane"
            } else {
                if (arDepthEnabled) "AR Depth" else "AR Instant"
            }

            visionExecutor.execute {
                try {
                    val dets = detector?.analyzeBitmap(bitmap, viewW.toFloat(), viewH.toFloat(), runFineLabeling = true)
                        ?: emptyList()

                    val rawList = dets.map { d ->
                        val metrics = computeArMetricsForDetection(
                            d.shape,
                            viewW,
                            viewH,
                            invVp,
                            centerHit,
                            arFocalPx,
                            arImgW,
                            arImgH,
                            scaleTag
                        )
                        RawAutoDetection(
                            mlTrackingId = d.mlTrackingId,
                            label = d.label,
                            labelConfidence = d.confidence,
                            shape = d.shape,
                            metrics = metrics,
                            bboxLeft = d.bboxLeft,
                            bboxTop = d.bboxTop,
                            bboxRight = d.bboxRight,
                            bboxBottom = d.bboxBottom
                        )
                    }

                    val tracked = tracker.update(rawList)
                    latestTrackedObjects = tracked
                    latestRefQuad = null

                    mainHandler.post {
                        val status = if (tracked.isNotEmpty()) {
                            "${tracked.size} object(s) detected · $scaleTag"
                        } else {
                            "$scaleTag ready · Point at object"
                        }
                        _binding?.tvAutoStatus?.text = status
                        refreshOverlayAndCard()
                    }
                } finally {
                    bitmap.recycle()
                    visionBusy.set(false)
                }
            }
        } catch (_: Throwable) {
            visionBusy.set(false)
        }
    }

    private data class ArSceneScaleContext(
        val hasPlane: Boolean,
        val planePoint: Vec3?,
        val planeNormal: Vec3?,
        val centerDistanceM: Double?
    )

    private fun findArReferencePlaneAndDistance(frame: Frame, cx: Float, cy: Float): ArSceneScaleContext {
        val camPose = frame.camera.pose
        val camPos = Vec3(camPose.tx(), camPose.ty(), camPose.tz())

        val hits = frame.hitTest(cx, cy)
        // Prefer detected plane directly under center
        val planeHit = hits.firstOrNull { h ->
            val p = h.trackable as? Plane
            p != null && p.trackingState == TrackingState.TRACKING && p.isPoseInPolygon(h.hitPose)
        }
        if (planeHit != null) {
            val plane = planeHit.trackable as Plane
            val pose = plane.centerPose
            val yAxis = pose.yAxis
            val hitPos = Vec3(planeHit.hitPose.tx(), planeHit.hitPose.ty(), planeHit.hitPose.tz())
            val dist = (hitPos - camPos).length().toDouble()
            return ArSceneScaleContext(
                hasPlane = true,
                planePoint = hitPos,
                planeNormal = Vec3(yAxis[0], yAxis[1], yAxis[2]).normalized(),
                centerDistanceM = dist
            )
        }

        // Next prefer DepthPoint distance
        val depthHit = hits.firstOrNull { it.trackable is DepthPoint }
        if (depthHit != null) {
            val hp = Vec3(depthHit.hitPose.tx(), depthHit.hitPose.ty(), depthHit.hitPose.tz())
            return ArSceneScaleContext(false, null, null, (hp - camPos).length().toDouble())
        }

        // Fallback: any tracked horizontal plane or instant placement distance
        val instantHit = runCatching { frame.hitTestInstantPlacement(cx, cy, 1.0f).firstOrNull() }.getOrNull()
        val dist = instantHit?.let {
            val hp = Vec3(it.hitPose.tx(), it.hitPose.ty(), it.hitPose.tz())
            (hp - camPos).length().toDouble()
        }
        return ArSceneScaleContext(false, null, null, dist)
    }

    private fun computeArMetricsForDetection(
        shape: com.lensmeasure.app.vision.FittedShape,
        viewW: Int,
        viewH: Int,
        invVp: FloatArray?,
        ctx: ArSceneScaleContext,
        arFocalPx: Double,
        arImgW: Int,
        arImgH: Int,
        scaleTag: String
    ): AutoMetricDimensions? {
        // Priority 1: Exact 3D ray-plane projection (automatically un-warps oblique perspective!)
        if (ctx.hasPlane && ctx.planePoint != null && ctx.planeNormal != null && invVp != null) {
            val planeMetrics = RayPlaneMath.measureShapeOnPlane3D(
                shape = shape,
                viewportWidth = viewW,
                viewportHeight = viewH,
                invVpMatrix = invVp,
                planePoint = ctx.planePoint,
                planeNormal = ctx.planeNormal,
                scaleSource = scaleTag
            )
            if (planeMetrics != null) return planeMetrics
        }

        // Priority 2: ARCore depth distance + ARCore optical focal length in pixels
        val distM = ctx.centerDistanceM ?: return null
        if (arFocalPx > 50.0) {
            // Convert focal length from sensor landscape pixels to viewport portrait pixels
            val sensorPortraitW = minOf(arImgW, arImgH).toDouble()
            val focalViewPx = arFocalPx * (viewW.toDouble() / sensorPortraitW.coerceAtLeast(1.0))
            val metersPerPx = distM / focalViewPx.coerceAtLeast(100.0)
            return RayPlaneMath.measureShapeWithScale(shape, metersPerPx, scaleTag)
        }
        return null
    }

    // ---- CameraX Universal Backend (Auto Ref Card & Optical Pinhole Distance) ----

    private fun startCameraXAnalysis() {
        val future = ProcessCameraProvider.getInstance(requireContext())
        future.addListener({
            val provider = future.get()
            cameraProvider = provider

            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(binding.autoCameraPreview.surfaceProvider)
            }

            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
                .also {
                    it.setAnalyzer(visionExecutor) { imageProxy ->
                        processCameraXFrame(imageProxy)
                    }
                }

            try {
                provider.unbindAll()
                provider.bindToLifecycle(
                    viewLifecycleOwner,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    preview,
                    analysis
                )
            } catch (e: Exception) {
                Toast.makeText(requireContext(), "Camera error: ${e.localizedMessage}", Toast.LENGTH_SHORT).show()
            }
        }, ContextCompat.getMainExecutor(requireContext()))
    }

    @androidx.annotation.OptIn(androidx.camera.core.ExperimentalGetImage::class)
    private fun processCameraXFrame(imageProxy: ImageProxy) {
        try {
            if (isPaused) return
            val now = System.currentTimeMillis()
            if (now - lastAnalysisMs < 280L) return
            lastAnalysisMs = now

            val viewW = binding.autoOverlayView.width
            val viewH = binding.autoOverlayView.height
            if (viewW < 20 || viewH < 20) return

            val mediaImg = imageProxy.image ?: return
            val rotation = imageProxy.imageInfo.rotationDegrees
            val bitmap = YuvConverter.yuvImageToBitmap(mediaImg, rotation, maxDimension = 480) ?: return

            try {
                val dets = detector?.analyzeBitmap(bitmap, viewW.toFloat(), viewH.toFloat(), runFineLabeling = true)
                    ?: emptyList()

                if (scaleMode == AutoScaleMode.AUTO_REF_CARD) {
                    val cardPreset = ReferencePreset.DEFAULTS.first() // ISO Credit Card 85.6 x 53.98 mm
                    val aspect = cardPreset.widthMm / cardPreset.heightMm!!
                    val refQuad = detector?.findReferenceQuad(bitmap, viewW.toFloat(), viewH.toFloat(), aspect)
                    val homography = refQuad?.let {
                        HomographySolver.solveFromRect(it, cardPreset.widthMm, cardPreset.heightMm)
                    }
                    latestRefQuad = refQuad

                    val rawList = dets
                        .filterNot { d ->
                            // Skip duplicating the credit card itself as a target object when locked as reference
                            refQuad != null && isSameCenter(d.shape.obb.center, refQuad)
                        }
                        .map { d ->
                            val metrics = homography?.let {
                                RayPlaneMath.measureShapeWithCalibration(d.shape, it, "Ref Card")
                            }
                            RawAutoDetection(
                                mlTrackingId = d.mlTrackingId,
                                label = d.label,
                                labelConfidence = d.confidence,
                                shape = d.shape,
                                metrics = metrics,
                                bboxLeft = d.bboxLeft,
                                bboxTop = d.bboxTop,
                                bboxRight = d.bboxRight,
                                bboxBottom = d.bboxBottom
                            )
                        }

                    val tracked = tracker.update(rawList)
                    latestTrackedObjects = tracked

                    mainHandler.post {
                        _binding?.tvAutoStatus?.text = when {
                            homography != null -> "Ref Card locked ✓ · ${tracked.size} object(s) measured"
                            tracked.isNotEmpty() -> "${tracked.size} object(s) found · Show credit card for mm scale"
                            else -> "Place a credit card next to the object"
                        }
                        refreshOverlayAndCard()
                    }
                } else {
                    // Optical Pinhole Distance Estimation using real Camera2 focal length & sensor size
                    val metersPerPx = RayPlaneMath.pinholeMetersPerPixel(
                        distanceMeters = estimatedDistanceM,
                        focalLengthMm = focalLengthMm,
                        sensorSpanMm = sensorWidthMm,
                        imageSpanPx = viewW
                    )
                    latestRefQuad = null

                    val rawList = dets.map { d ->
                        val metrics = RayPlaneMath.measureShapeWithScale(d.shape, metersPerPx, "Pinhole Est.")
                        RawAutoDetection(
                            mlTrackingId = d.mlTrackingId,
                            label = d.label,
                            labelConfidence = d.confidence,
                            shape = d.shape,
                            metrics = metrics,
                            bboxLeft = d.bboxLeft,
                            bboxTop = d.bboxTop,
                            bboxRight = d.bboxRight,
                            bboxBottom = d.bboxBottom
                        )
                    }

                    val tracked = tracker.update(rawList)
                    latestTrackedObjects = tracked

                    mainHandler.post {
                        _binding?.tvAutoStatus?.text = if (tracked.isNotEmpty()) {
                            "${tracked.size} object(s) · Lens ${String.format("%.1f", focalLengthMm)}mm"
                        } else {
                            "Point camera at object · Adjust distance slider"
                        }
                        refreshOverlayAndCard()
                    }
                }
            } finally {
                bitmap.recycle()
            }
        } catch (_: Throwable) {
        } finally {
            imageProxy.close()
        }
    }

    private fun isSameCenter(center: Point2D, quad: List<Point2D>): Boolean {
        val qx = quad.map { it.x }.average()
        val qy = quad.map { it.y }.average()
        return abs(center.x - qx) < 42.0 && abs(center.y - qy) < 42.0
    }

    private fun readRearCameraIntrinsics(context: Context) {
        try {
            val mgr = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            for (id in mgr.cameraIdList) {
                val chars = mgr.getCameraCharacteristics(id)
                val facing = chars.get(CameraCharacteristics.LENS_FACING)
                if (facing == CameraCharacteristics.LENS_FACING_BACK) {
                    val focals = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
                    val sensor = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
                    if (focals != null && focals.isNotEmpty()) {
                        focalLengthMm = focals[0].toDouble()
                    }
                    if (sensor != null) {
                        // Portrait width corresponds to the shorter physical sensor dimension
                        sensorWidthMm = minOf(sensor.width.toDouble(), sensor.height.toDouble())
                    }
                    break
                }
            }
        } catch (_: Exception) {
        }
    }

    // ---- HUD & Saving ----

    private fun refreshOverlayAndCard() {
        val b = _binding ?: return
        val list = latestTrackedObjects
        b.autoOverlayView.updateDetections(list, selectedTrackId, latestRefQuad, unitSystem)

        val focus = list.firstOrNull { it.trackId == selectedTrackId } ?: list.firstOrNull()
        if (focus == null) {
            b.tvAutoObjectTitle.text = "Point camera at any object"
            b.tvAutoShapeBadge.text = "AUTO AI"
            b.tvAutoPrimaryMetrics.text = "--"
            b.tvAutoSecondaryMetrics.text = "Detects straight edges, circles, ovals & smooth curves"
            return
        }

        val confPct = (focus.labelConfidence * 100f).toInt().coerceIn(50, 99)
        b.tvAutoObjectTitle.text = "${focus.label} ($confPct%)"
        b.tvAutoShapeBadge.text = when (focus.shape.kind) {
            DetectedShapeKind.CIRCLE -> "CIRCLE"
            DetectedShapeKind.ELLIPSE -> "ELLIPSE"
            DetectedShapeKind.RECTANGLE -> "RECTANGLE"
            DetectedShapeKind.CURVED_FREEFORM -> "SMOOTH CURVE"
        }

        val m = focus.metrics
        if (m == null) {
            b.tvAutoPrimaryMetrics.text = "Calibrating scale..."
            b.tvAutoSecondaryMetrics.text = when (scaleMode) {
                AutoScaleMode.AUTO_REF_CARD -> "Place a credit card in frame to unlock exact mm dimensions"
                else -> "Move phone slightly so depth/plane locks"
            }
        } else {
            b.tvAutoPrimaryMetrics.text = if (m.diameterMeters != null) {
                "Ø ${UnitFormatter.formatLengthMeters(m.diameterMeters, unitSystem)}"
            } else {
                "${UnitFormatter.formatLengthMeters(m.widthMeters, unitSystem)} × ${UnitFormatter.formatLengthMeters(m.heightMeters, unitSystem)}"
            }
            val perimStr = UnitFormatter.formatLengthMeters(m.perimeterMeters, unitSystem)
            val areaStr = UnitFormatter.formatAreaSqMeters(m.areaSqMeters, unitSystem)
            b.tvAutoSecondaryMetrics.text = "Perim: $perimStr · Area: $areaStr · ${m.scaleSource}"
        }
    }

    private fun captureAndSaveAutoMeasurement() {
        val list = latestTrackedObjects
        val focus = list.firstOrNull { it.trackId == selectedTrackId } ?: list.firstOrNull()
        val m = focus?.metrics
        if (focus == null || m == null) {
            Toast.makeText(requireContext(), "Wait for an object measurement to lock first", Toast.LENGTH_SHORT).show()
            return
        }

        val primary = if (m.diameterMeters != null) {
            "${focus.label}: Ø ${UnitFormatter.formatLengthMeters(m.diameterMeters, unitSystem)}"
        } else {
            "${focus.label}: ${UnitFormatter.formatLengthMeters(m.widthMeters, unitSystem)} × ${UnitFormatter.formatLengthMeters(m.heightMeters, unitSystem)}"
        }
        val details = "Shape: ${focus.shape.kind.name} · Perim: ${UnitFormatter.formatLengthMeters(m.perimeterMeters, unitSystem)} · Area: ${UnitFormatter.formatAreaSqMeters(m.areaSqMeters, unitSystem)} · ${m.scaleSource}"

        val overlay = binding.autoOverlayView
        val w = overlay.width.coerceAtLeast(1)
        val h = overlay.height.coerceAtLeast(1)

        if (scaleMode == AutoScaleMode.AR_3D) {
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            try {
                PixelCopy.request(binding.autoArSurfaceView, bmp, { res ->
                    val uri = if (res == PixelCopy.SUCCESS) {
                        val c = Canvas(bmp)
                        overlay.draw(c)
                        historyRepo.saveSnapshotToGallery(bmp, "AutoAI")
                    } else null
                    bmp.recycle()
                    logAndToast(focus, primary, details, uri?.toString())
                }, mainHandler)
            } catch (_: Exception) {
                bmp.recycle()
                logAndToast(focus, primary, details, null)
            }
        } else {
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            val camBmp = binding.autoCameraPreview.bitmap
            if (camBmp != null) {
                c.drawBitmap(camBmp, 0f, 0f, null)
                camBmp.recycle()
            } else {
                c.drawColor(Color.BLACK)
            }
            overlay.draw(c)
            val uri = historyRepo.saveSnapshotToGallery(bmp, "AutoAI")
            bmp.recycle()
            logAndToast(focus, primary, details, uri?.toString())
        }
    }

    private fun logAndToast(focus: TrackedAutoObject, primary: String, details: String, uriStr: String?) {
        historyRepo.addRecord(
            MeasurementRecord(
                id = System.currentTimeMillis(),
                timestampMs = System.currentTimeMillis(),
                mode = "AUTO AI",
                subMode = focus.shape.kind.name,
                primaryLabel = primary,
                details = if (uriStr != null) "$details · Photo saved" else details,
                snapshotUri = uriStr
            )
        )
        Toast.makeText(requireContext(), "Saved $primary", Toast.LENGTH_SHORT).show()
    }
}
