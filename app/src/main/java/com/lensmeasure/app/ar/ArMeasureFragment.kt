package com.lensmeasure.app.ar

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.fragment.app.Fragment
import com.google.ar.core.Anchor
import com.google.ar.core.ArCoreApk
import com.google.ar.core.Config
import com.google.ar.core.DepthPoint
import com.google.ar.core.Frame
import com.google.ar.core.InstantPlacementPoint
import com.google.ar.core.Plane
import com.google.ar.core.Point
import com.google.ar.core.Pose
import com.google.ar.core.Session
import com.google.ar.core.TrackingState
import com.google.ar.core.exceptions.UnavailableException
import com.lensmeasure.app.MainActivity
import com.lensmeasure.app.R
import com.lensmeasure.app.data.HistoryRepository
import com.lensmeasure.app.data.MeasurementRecord
import com.lensmeasure.app.databinding.FragmentArBinding
import com.lensmeasure.app.math.MeasurementMath
import com.lensmeasure.app.math.UnitFormatter
import com.lensmeasure.app.math.UnitSystem
import com.lensmeasure.app.math.Vec3
import java.util.concurrent.CopyOnWriteArrayList
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

enum class ArSubMode {
    LINE,
    HEIGHT,
    AREA
}

data class FinishedArGroup(
    val subMode: ArSubMode,
    val anchors: List<Anchor>,
    val customTopPoint: Vec3? = null
)

class ArMeasureFragment : Fragment(), GLSurfaceView.Renderer {

    private var _binding: FragmentArBinding? = null
    private val binding get() = _binding!!

    private lateinit var historyRepo: HistoryRepository
    private lateinit var displayRotationHelper: DisplayRotationHelper

    private var arSession: Session? = null
    private var installRequested = false
    private var depthEnabled = false
    private var arSupported = true

    private val backgroundRenderer = BackgroundRenderer()
    private val lineRenderer = LineAndPointRenderer()

    @Volatile
    private var subMode: ArSubMode = ArSubMode.LINE

    @Volatile
    private var unitSystem: UnitSystem = UnitSystem.METRIC

    @Volatile
    private var addPointRequested = false

    @Volatile
    private var surfaceWidth = 1

    @Volatile
    private var surfaceHeight = 1

    // Thread-safe measurement state accessed from GL thread & UI thread
    private val activeAnchors = CopyOnWriteArrayList<Anchor>()
    private val finishedGroups = CopyOnWriteArrayList<FinishedArGroup>()

    @Volatile
    private var lastPrimarySummary = ""

    @Volatile
    private var lastDetailsSummary = ""

    private val viewMatrix = FloatArray(16)
    private val projMatrix = FloatArray(16)
    private val vpMatrix = FloatArray(16)

    private val mainHandler = Handler(Looper.getMainLooper())
    private var lastHudUpdateMs = 0L

    override fun onAttach(context: Context) {
        super.onAttach(context)
        historyRepo = HistoryRepository(context.applicationContext)
        displayRotationHelper = DisplayRotationHelper(context.applicationContext)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentArBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        unitSystem = historyRepo.getUnitSystem()

        binding.arSurfaceView.apply {
            preserveEGLContextOnPause = true
            setEGLContextClientVersion(2)
            setEGLConfigChooser(8, 8, 8, 8, 16, 0)
            setRenderer(this@ArMeasureFragment)
            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
        }

        setupControls()
        updateSubModeUi()
    }

    private fun setupControls() {
        binding.btnArSubLine.setOnClickListener { switchSubMode(ArSubMode.LINE) }
        binding.btnArSubHeight.setOnClickListener { switchSubMode(ArSubMode.HEIGHT) }
        binding.btnArSubArea.setOnClickListener { switchSubMode(ArSubMode.AREA) }

        binding.btnArAddPoint.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            addPointRequested = true
        }

        binding.btnArUndo.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            binding.arSurfaceView.queueEvent {
                if (activeAnchors.isNotEmpty()) {
                    val removed = activeAnchors.removeAt(activeAnchors.size - 1)
                    runCatching { removed.detach() }
                } else if (finishedGroups.isNotEmpty()) {
                    val lastGroup = finishedGroups.removeAt(finishedGroups.size - 1)
                    lastGroup.anchors.forEach { a -> runCatching { a.detach() } }
                }
            }
        }

        binding.btnArClear.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            clearAllMeasurements()
        }

        binding.btnArFinish.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            finishActiveGroup()
        }

        binding.btnArSave.setOnClickListener {
            captureAndSaveSnapshot()
        }

        binding.btnSwitchToReference.setOnClickListener {
            (activity as? MainActivity)?.switchToMode(MainActivity.AppMode.REFERENCE)
        }
    }

    fun onUnitSystemChanged(newUnit: UnitSystem) {
        unitSystem = newUnit
    }

    private fun switchSubMode(newMode: ArSubMode) {
        if (subMode == newMode) return
        finishActiveGroup()
        subMode = newMode
        updateSubModeUi()
    }

    private fun updateSubModeUi() {
        val activeBg = R.drawable.bg_glass_pill
        val activeColor = Color.rgb(0, 229, 255)
        val inactiveColor = Color.rgb(148, 163, 184)

        binding.btnArSubLine.setTextColor(if (subMode == ArSubMode.LINE) activeColor else inactiveColor)
        binding.btnArSubHeight.setTextColor(if (subMode == ArSubMode.HEIGHT) activeColor else inactiveColor)
        binding.btnArSubArea.setTextColor(if (subMode == ArSubMode.AREA) activeColor else inactiveColor)

        binding.btnArSubLine.setBackgroundResource(if (subMode == ArSubMode.LINE) activeBg else 0)
        binding.btnArSubHeight.setBackgroundResource(if (subMode == ArSubMode.HEIGHT) activeBg else 0)
        binding.btnArSubArea.setBackgroundResource(if (subMode == ArSubMode.AREA) activeBg else 0)
    }

    private fun finishActiveGroup() {
        binding.arSurfaceView.queueEvent {
            if (activeAnchors.size >= 2) {
                finishedGroups.add(FinishedArGroup(subMode, activeAnchors.toList()))
                activeAnchors.clear()
            } else if (activeAnchors.size == 1) {
                val a = activeAnchors.removeAt(0)
                runCatching { a.detach() }
            }
        }
    }

    private fun clearAllMeasurements() {
        binding.arSurfaceView.queueEvent {
            activeAnchors.forEach { runCatching { it.detach() } }
            activeAnchors.clear()
            finishedGroups.forEach { g -> g.anchors.forEach { runCatching { it.detach() } } }
            finishedGroups.clear()
        }
        lastPrimarySummary = ""
        lastDetailsSummary = ""
    }

    override fun onResume() {
        super.onResume()
        unitSystem = historyRepo.getUnitSystem()
        if (!initArSession()) {
            return
        }
        try {
            arSession?.resume()
        } catch (e: Exception) {
            showFallback("Could not start AR camera session: ${e.localizedMessage ?: "Unsupported device"}")
            return
        }
        binding.arSurfaceView.onResume()
        displayRotationHelper.onResume()
    }

    override fun onPause() {
        super.onPause()
        displayRotationHelper.onPause()
        binding.arSurfaceView.onPause()
        arSession?.pause()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        arSession?.close()
        arSession = null
        _binding = null
    }

    private fun initArSession(): Boolean {
        if (arSession != null) return true
        val act = activity ?: return false

        return try {
            val availability = ArCoreApk.getInstance().checkAvailability(act)
            if (availability.isUnsupported) {
                showFallback(getString(R.string.ar_not_supported_msg))
                return false
            }

            when (ArCoreApk.getInstance().requestInstall(act, !installRequested)) {
                ArCoreApk.InstallStatus.INSTALL_REQUESTED -> {
                    installRequested = true
                    return false
                }
                ArCoreApk.InstallStatus.INSTALLED -> Unit
            }

            val session = Session(act)
            val config = Config(session).apply {
                planeFindingMode = Config.PlaneFindingMode.HORIZONTAL_AND_VERTICAL
                instantPlacementMode = Config.InstantPlacementMode.LOCAL_Y_UP
                focusMode = Config.FocusMode.AUTO
                if (session.isDepthModeSupported(Config.DepthMode.AUTOMATIC)) {
                    depthMode = Config.DepthMode.AUTOMATIC
                    depthEnabled = true
                } else {
                    depthMode = Config.DepthMode.DISABLED
                    depthEnabled = false
                }
            }
            session.configure(config)
            arSession = session
            arSupported = true
            binding.arFallbackOverlay.visibility = View.GONE
            true
        } catch (e: UnavailableException) {
            showFallback(e.localizedMessage ?: getString(R.string.ar_not_supported_msg))
            false
        } catch (e: Exception) {
            showFallback(e.localizedMessage ?: getString(R.string.ar_not_supported_msg))
            false
        }
    }

    private fun showFallback(message: String) {
        arSupported = false
        _binding?.let { b ->
            b.arFallbackOverlay.visibility = View.VISIBLE
            b.tvArFallbackMsg.text = message
        }
    }

    // ---- GLSurfaceView.Renderer ----

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0.05f, 0.07f, 0.09f, 1.0f)
        backgroundRenderer.createOnGlThread()
        lineRenderer.createOnGlThread()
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

        try {
            session.setCameraTextureName(backgroundRenderer.textureId)
            displayRotationHelper.updateSessionIfNeeded(session)
            val frame = session.update()
            backgroundRenderer.draw(frame)

            val camera = frame.camera
            if (camera.trackingState != TrackingState.TRACKING) {
                updateHudThrottled(
                    status = "Move phone slowly in well-lit area...",
                    reticle = ReticleState.SEARCHING,
                    primary = "Scanning...",
                    secondary = "Aim at a textured surface"
                )
                _binding?.arOverlayView?.updateOverlay(emptyList(), null, ReticleState.SEARCHING)
                return
            }

            camera.getProjectionMatrix(projMatrix, 0, 0.05f, 100f)
            camera.getViewMatrix(viewMatrix, 0)
            Matrix.multiplyMM(vpMatrix, 0, projMatrix, 0, viewMatrix, 0)

            val cx = surfaceWidth / 2f
            val cy = surfaceHeight / 2f

            val currentSubMode = subMode
            val camPose = camera.pose
            val camOrigin = Vec3(camPose.tx(), camPose.ty(), camPose.tz())
            val zAxis = camPose.zAxis // ARCore camera looks along -Z
            val camForward = Vec3(-zAxis[0], -zAxis[1], -zAxis[2]).normalized()

            // Determine live reticle 3D target point
            var reticleTarget: Vec3? = null
            var reticleState = ReticleState.SEARCHING
            var hitStatusText = if (depthEnabled) "Depth API Ready · Scan surface" else "Scan surface slowly"

            if (currentSubMode == ArSubMode.HEIGHT && activeAnchors.size == 1) {
                // Vertical projection mode: project center ray onto vertical axis above base anchor!
                val basePos = activeAnchors[0].pose.toVec3()
                val projectedTop = MeasurementMath.projectRayOntoVerticalAxis(camOrigin, camForward, basePos)
                if (projectedTop != null) {
                    reticleTarget = projectedTop
                    reticleState = ReticleState.LOCKED
                    hitStatusText = "Vertical Axis Locked · Aim at top & tap +"
                }
            } else {
                val bestHit = findBestHit(frame, cx, cy)
                if (bestHit != null) {
                    val (pose, quality) = bestHit
                    reticleTarget = pose.toVec3()
                    reticleState = quality
                    hitStatusText = when (quality) {
                        ReticleState.LOCKED -> if (depthEnabled) "Surface + Depth Locked ✓" else "Surface Locked ✓"
                        ReticleState.INSTANT -> "Instant Placement (move closer for higher precision)"
                        ReticleState.SEARCHING -> "Scanning surface..."
                    }
                }
            }

            // Handle Add Point button click synchronously on GL thread
            if (addPointRequested) {
                addPointRequested = false
                if (currentSubMode == ArSubMode.HEIGHT && activeAnchors.size == 1 && reticleTarget != null) {
                    val baseAnchor = activeAnchors[0]
                    val topPose = Pose.makeTranslation(reticleTarget.x, reticleTarget.y, reticleTarget.z)
                    val topAnchor = session.createAnchor(topPose)
                    finishedGroups.add(
                        FinishedArGroup(
                            subMode = ArSubMode.HEIGHT,
                            anchors = listOf(baseAnchor, topAnchor)
                        )
                    )
                    activeAnchors.clear()
                } else {
                    val anchorHit = findBestHitResult(frame, cx, cy)
                    if (anchorHit != null) {
                        val anchor = anchorHit.createAnchor()
                        activeAnchors.add(anchor)
                    } else if (reticleTarget != null) {
                        val pose = Pose.makeTranslation(reticleTarget.x, reticleTarget.y, reticleTarget.z)
                        activeAnchors.add(session.createAnchor(pose))
                    }
                }
            }

            // Collect 3D geometry & projected 2D labels
            val cyanSegments = mutableListOf<Pair<Vec3, Vec3>>()
            val greenSegments = mutableListOf<Pair<Vec3, Vec3>>()
            val anchorPoints = mutableListOf<Vec3>()
            val screenLabels = mutableListOf<ScreenLabel>()
            var liveScreenSeg: ScreenSegment? = null

            // Render finished groups
            for (group in finishedGroups) {
                val pts = group.anchors
                    .filter { it.trackingState == TrackingState.TRACKING }
                    .map { it.pose.toVec3() }
                if (pts.isEmpty()) continue
                anchorPoints.addAll(pts)

                val isHeight = group.subMode == ArSubMode.HEIGHT
                val isArea = group.subMode == ArSubMode.AREA
                val targetList = if (isHeight || isArea) greenSegments else cyanSegments

                for (i in 0 until pts.size - 1) {
                    val a = pts[i]
                    val b = pts[i + 1]
                    targetList.add(a to b)
                    val dist = if (isHeight) MeasurementMath.verticalHeight(a, b) else MeasurementMath.distance3D(a, b)
                    addMidpointLabel(screenLabels, a, b, UnitFormatter.formatLengthMeters(dist.toDouble(), unitSystem))
                }
                if (isArea && pts.size >= 3) {
                    targetList.add(pts.last() to pts.first())
                    val closeDist = MeasurementMath.distance3D(pts.last(), pts.first())
                    addMidpointLabel(screenLabels, pts.last(), pts.first(), UnitFormatter.formatLengthMeters(closeDist.toDouble(), unitSystem))
                    lineRenderer.drawPolygonFill(vpMatrix, pts, AREA_FILL_RGBA)
                    val area = MeasurementMath.polygonArea3D(pts)
                    val centroid = averagePoint(pts)
                    projectToScreen(centroid)?.let { (sx, sy) ->
                        screenLabels.add(
                            ScreenLabel(
                                sx, sy,
                                "Area ${UnitFormatter.formatAreaSqMeters(area.toDouble(), unitSystem)}",
                                isAreaBadge = true
                            )
                        )
                    }
                }
            }

            // Render active group
            val activePts = activeAnchors
                .filter { it.trackingState == TrackingState.TRACKING }
                .map { it.pose.toVec3() }
            anchorPoints.addAll(activePts)

            for (i in 0 until activePts.size - 1) {
                val a = activePts[i]
                val b = activePts[i + 1]
                val targetList = if (currentSubMode == ArSubMode.AREA) greenSegments else cyanSegments
                targetList.add(a to b)
                val d = MeasurementMath.distance3D(a, b)
                addMidpointLabel(screenLabels, a, b, UnitFormatter.formatLengthMeters(d.toDouble(), unitSystem))
            }

            // Live preview segment from last active anchor -> reticle target
            var liveDistanceMeters = 0f
            if (activePts.isNotEmpty() && reticleTarget != null) {
                val lastPt = activePts.last()
                liveDistanceMeters = if (currentSubMode == ArSubMode.HEIGHT) {
                    MeasurementMath.verticalHeight(lastPt, reticleTarget)
                } else {
                    MeasurementMath.distance3D(lastPt, reticleTarget)
                }

                val p1 = projectToScreen(lastPt)
                val p2 = projectToScreen(reticleTarget)
                if (p1 != null && p2 != null) {
                    liveScreenSeg = ScreenSegment(
                        p1.first, p1.second, p2.first, p2.second,
                        isLive = true,
                        isHeight = currentSubMode == ArSubMode.HEIGHT
                    )
                    screenLabels.add(
                        ScreenLabel(
                            (p1.first + p2.first) / 2f,
                            (p1.second + p2.second) / 2f,
                            UnitFormatter.formatLengthMeters(liveDistanceMeters.toDouble(), unitSystem),
                            isLivePreview = true
                        )
                    )
                }

                // Live Area polygon fill & badge preview
                if (currentSubMode == ArSubMode.AREA && activePts.size >= 2) {
                    val previewPoly = activePts + reticleTarget
                    lineRenderer.drawPolygonFill(vpMatrix, previewPoly, AREA_FILL_RGBA)
                    val area = MeasurementMath.polygonArea3D(previewPoly)
                    val centroid = averagePoint(previewPoly)
                    projectToScreen(centroid)?.let { (sx, sy) ->
                        screenLabels.add(
                            ScreenLabel(
                                sx, sy,
                                "Area ${UnitFormatter.formatAreaSqMeters(area.toDouble(), unitSystem)}",
                                isAreaBadge = true
                            )
                        )
                    }
                }
            }

            // Draw OpenGL lines & points
            lineRenderer.drawLines(vpMatrix, cyanSegments, CYAN_LINE_RGBA, lineWidth = 9f)
            lineRenderer.drawLines(vpMatrix, greenSegments, GREEN_LINE_RGBA, lineWidth = 9f)
            lineRenderer.drawPoints(vpMatrix, anchorPoints, WHITE_DOT_RGBA, pointSizePx = 28f)
            if (reticleTarget != null && activePts.isNotEmpty()) {
                lineRenderer.drawPoints(vpMatrix, listOf(reticleTarget), AMBER_DOT_RGBA, pointSizePx = 22f)
            }

            _binding?.arOverlayView?.updateOverlay(screenLabels, liveScreenSeg, reticleState)

            // Compute HUD summary text
            val (primaryText, secondaryText) = buildHudSummary(currentSubMode, activePts, reticleTarget, liveDistanceMeters)
            lastPrimarySummary = primaryText
            lastDetailsSummary = secondaryText
            updateHudThrottled(hitStatusText, reticleState, primaryText, secondaryText)

        } catch (_: Throwable) {
            // Avoid crashing the GL thread on transient ARCore lifecycle races
        }
    }

    private fun buildHudSummary(
        mode: ArSubMode,
        activePts: List<Vec3>,
        reticleTarget: Vec3?,
        liveDist: Float
    ): Pair<String, String> {
        if (activePts.isNotEmpty()) {
            return when (mode) {
                ArSubMode.LINE -> {
                    val existing = MeasurementMath.polylineLength3D(activePts)
                    val total = existing + liveDist
                    val primary = UnitFormatter.formatLengthMeters(liveDist.toDouble(), unitSystem)
                    val secondary = if (activePts.size > 1) {
                        "Chain total: ${UnitFormatter.formatLengthMeters(total.toDouble(), unitSystem)} · Tap ✓ to finish"
                    } else {
                        "Tap + to pin end point"
                    }
                    primary to secondary
                }
                ArSubMode.HEIGHT -> {
                    val primary = UnitFormatter.formatLengthMeters(liveDist.toDouble(), unitSystem)
                    primary to "Aim at object top & tap + to lock height"
                }
                ArSubMode.AREA -> {
                    val poly = if (reticleTarget != null) activePts + reticleTarget else activePts
                    if (poly.size >= 3) {
                        val area = MeasurementMath.polygonArea3D(poly)
                        val perim = MeasurementMath.polylineLength3D(poly, closed = true)
                        UnitFormatter.formatAreaSqMeters(area.toDouble(), unitSystem) to
                            "Perimeter: ${UnitFormatter.formatLengthMeters(perim.toDouble(), unitSystem)} · Tap ✓ to close"
                    } else {
                        UnitFormatter.formatLengthMeters(liveDist.toDouble(), unitSystem) to
                            "Add ${3 - activePts.size} more corner(s) for area"
                    }
                }
            }
        }

        val lastGroup = finishedGroups.lastOrNull()
        if (lastGroup != null) {
            val pts = lastGroup.anchors.filter { it.trackingState == TrackingState.TRACKING }.map { it.pose.toVec3() }
            if (pts.size >= 2) {
                return when (lastGroup.subMode) {
                    ArSubMode.HEIGHT -> {
                        val h = MeasurementMath.verticalHeight(pts[0], pts[1])
                        UnitFormatter.formatLengthMeters(h.toDouble(), unitSystem) to "Measured vertical height · Tap 📷 to save"
                    }
                    ArSubMode.AREA -> {
                        val area = MeasurementMath.polygonArea3D(pts)
                        val perim = MeasurementMath.polylineLength3D(pts, closed = true)
                        UnitFormatter.formatAreaSqMeters(area.toDouble(), unitSystem) to
                            "Perimeter: ${UnitFormatter.formatLengthMeters(perim.toDouble(), unitSystem)}"
                    }
                    ArSubMode.LINE -> {
                        val total = MeasurementMath.polylineLength3D(pts)
                        UnitFormatter.formatLengthMeters(total.toDouble(), unitSystem) to
                            "${pts.size - 1} segment(s) · Tap + to start next"
                    }
                }
            }
        }

        val hint = when (mode) {
            ArSubMode.LINE -> "Point at start & tap +"
            ArSubMode.HEIGHT -> "Point at base on floor & tap +"
            ArSubMode.AREA -> "Tap + at each corner (3+ points)"
        }
        return "0.0" to hint
    }

    private fun findBestHit(frame: Frame, x: Float, y: Float): Pair<Pose, ReticleState>? {
        val hit = findBestHitResult(frame, x, y) ?: return null
        val trackable = hit.trackable
        val quality = when (trackable) {
            is DepthPoint -> ReticleState.LOCKED
            is Plane -> ReticleState.LOCKED
            is Point -> ReticleState.LOCKED
            is InstantPlacementPoint -> ReticleState.INSTANT
            else -> ReticleState.INSTANT
        }
        return hit.hitPose to quality
    }

    private fun findBestHitResult(frame: Frame, x: Float, y: Float): com.google.ar.core.HitResult? {
        val hits = frame.hitTest(x, y)
        // Priority 1: Depth point (highest 3D accuracy on Depth API devices)
        hits.firstOrNull { it.trackable is DepthPoint }?.let { return it }
        // Priority 2: Plane inside detected polygon
        hits.firstOrNull { hit ->
            val p = hit.trackable as? Plane
            p != null && p.trackingState == TrackingState.TRACKING && p.isPoseInPolygon(hit.hitPose)
        }?.let { return it }
        // Priority 3: Oriented feature point
        hits.firstOrNull { hit ->
            val pt = hit.trackable as? Point
            pt != null && pt.orientationMode == Point.OrientationMode.ESTIMATED_SURFACE_NORMAL
        }?.let { return it }
        // Priority 4: Instant Placement fallback (1.5m approximate distance)
        return runCatching {
            frame.hitTestInstantPlacement(x, y, 1.5f).firstOrNull()
        }.getOrNull()
    }

    private fun projectToScreen(world: Vec3): Pair<Float, Float>? {
        val worldVec = floatArrayOf(world.x, world.y, world.z, 1f)
        val clip = FloatArray(4)
        Matrix.multiplyMV(clip, 0, vpMatrix, 0, worldVec, 0)
        if (clip[3] <= 0.01f) return null
        val ndcX = clip[0] / clip[3]
        val ndcY = clip[1] / clip[3]
        val sx = (ndcX * 0.5f + 0.5f) * surfaceWidth
        val sy = (0.5f - ndcY * 0.5f) * surfaceHeight
        return sx to sy
    }

    private fun addMidpointLabel(out: MutableList<ScreenLabel>, a: Vec3, b: Vec3, text: String) {
        val mid = Vec3((a.x + b.x) / 2f, (a.y + b.y) / 2f, (a.z + b.z) / 2f)
        projectToScreen(mid)?.let { (sx, sy) ->
            out.add(ScreenLabel(sx, sy, text))
        }
    }

    private fun averagePoint(pts: List<Vec3>): Vec3 {
        var sx = 0f; var sy = 0f; var sz = 0f
        for (p in pts) { sx += p.x; sy += p.y; sz += p.z }
        val inv = 1f / pts.size
        return Vec3(sx * inv, sy * inv, sz * inv)
    }

    private fun updateHudThrottled(
        status: String,
        reticle: ReticleState,
        primary: String,
        secondary: String
    ) {
        val now = System.currentTimeMillis()
        if (now - lastHudUpdateMs < 90L) return
        lastHudUpdateMs = now
        mainHandler.post {
            val b = _binding ?: return@post
            b.tvArStatus.text = status
            b.tvArPrimaryValue.text = primary
            b.tvArSecondaryValue.text = secondary
            b.statusDot.alpha = if (reticle == ReticleState.SEARCHING) 0.4f else 1.0f
        }
    }

    private fun captureAndSaveSnapshot() {
        val primary = lastPrimarySummary
        if (primary.isBlank() || primary == "0.0" || primary == "Scanning...") {
            Toast.makeText(requireContext(), "Place at least two points before saving", Toast.LENGTH_SHORT).show()
            return
        }

        val glView = binding.arSurfaceView
        val overlayView = binding.arOverlayView
        val w = glView.width.coerceAtLeast(1)
        val h = glView.height.coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)

        try {
            PixelCopy.request(glView, bitmap, { copyResult ->
                if (copyResult == PixelCopy.SUCCESS) {
                    val canvas = Canvas(bitmap)
                    overlayView.draw(canvas)
                    val uri = historyRepo.saveSnapshotToGallery(bitmap, "AR3D")
                    historyRepo.addRecord(
                        MeasurementRecord(
                            id = System.currentTimeMillis(),
                            timestampMs = System.currentTimeMillis(),
                            mode = "AR 3D",
                            subMode = subMode.name,
                            primaryLabel = primary,
                            details = if (uri != null) "$lastDetailsSummary · Photo saved" else lastDetailsSummary,
                            snapshotUri = uri?.toString()
                        )
                    )
                    Toast.makeText(requireContext(), "Saved $primary to History & Gallery", Toast.LENGTH_SHORT).show()
                } else {
                    saveRecordOnly(primary)
                }
                bitmap.recycle()
            }, mainHandler)
        } catch (_: Exception) {
            bitmap.recycle()
            saveRecordOnly(primary)
        }
    }

    private fun saveRecordOnly(primary: String) {
        historyRepo.addRecord(
            MeasurementRecord(
                id = System.currentTimeMillis(),
                timestampMs = System.currentTimeMillis(),
                mode = "AR 3D",
                subMode = subMode.name,
                primaryLabel = primary,
                details = lastDetailsSummary
            )
        )
        Toast.makeText(requireContext(), "Saved $primary to History", Toast.LENGTH_SHORT).show()
    }

    private fun Pose.toVec3() = Vec3(tx(), ty(), tz())

    companion object {
        private val CYAN_LINE_RGBA = floatArrayOf(0.0f, 0.90f, 1.0f, 0.95f)
        private val GREEN_LINE_RGBA = floatArrayOf(0.0f, 0.90f, 0.46f, 0.95f)
        private val WHITE_DOT_RGBA = floatArrayOf(1.0f, 1.0f, 1.0f, 1.0f)
        private val AMBER_DOT_RGBA = floatArrayOf(1.0f, 0.70f, 0.0f, 1.0f)
        private val AREA_FILL_RGBA = floatArrayOf(0.0f, 0.90f, 0.46f, 0.22f)
    }
}
