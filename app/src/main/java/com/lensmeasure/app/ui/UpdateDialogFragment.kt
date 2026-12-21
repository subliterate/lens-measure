package com.lensmeasure.app.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.button.MaterialButton
import com.lensmeasure.app.R
import com.lensmeasure.app.update.AppUpdateManager
import com.lensmeasure.app.update.DownloadResult
import com.lensmeasure.app.update.ReleaseInfo
import com.lensmeasure.app.update.UpdateCheckResult
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class UpdateDialogFragment : BottomSheetDialogFragment() {

    var preloadedRelease: ReleaseInfo? = null
    var onUpdateDismissedOrSkipped: (() -> Unit)? = null

    private lateinit var updateManager: AppUpdateManager
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val cancelFlag = AtomicBoolean(false)

    private var activeRelease: ReleaseInfo? = null
    private var downloadedApk: File? = null
    private var isDownloading = false

    private lateinit var tvTitle: TextView
    private lateinit var tvVersionBadge: TextView
    private lateinit var tvStatus: TextView
    private lateinit var notesContainer: View
    private lateinit var tvReleaseMeta: TextView
    private lateinit var tvReleaseNotes: TextView
    private lateinit var progressContainer: View
    private lateinit var pbProgress: ProgressBar
    private lateinit var tvProgressDetail: TextView
    private lateinit var btnPrimary: MaterialButton
    private lateinit var btnSkip: TextView
    private lateinit var btnGitHub: TextView
    private lateinit var btnClose: TextView

    private val unknownSourcesLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        val apk = downloadedApk
        if (apk != null && apk.exists() && updateManager.canRequestPackageInstalls()) {
            launchSystemInstaller(apk)
        } else if (apk != null) {
            Toast.makeText(
                requireContext(),
                "Enable 'Allow from this source' for LensMeasure, then tap Install Now",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        return inflater.inflate(R.layout.dialog_update, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        updateManager = AppUpdateManager(requireContext().applicationContext)

        tvTitle = view.findViewById(R.id.tvUpdateTitle)
        tvVersionBadge = view.findViewById(R.id.tvCurrentVersionBadge)
        tvStatus = view.findViewById(R.id.tvUpdateStatus)
        notesContainer = view.findViewById(R.id.updateNotesContainer)
        tvReleaseMeta = view.findViewById(R.id.tvReleaseMeta)
        tvReleaseNotes = view.findViewById(R.id.tvReleaseNotes)
        progressContainer = view.findViewById(R.id.updateProgressContainer)
        pbProgress = view.findViewById(R.id.pbUpdateProgress)
        tvProgressDetail = view.findViewById(R.id.tvProgressDetail)
        btnPrimary = view.findViewById(R.id.btnUpdatePrimary)
        btnSkip = view.findViewById(R.id.btnUpdateSkip)
        btnGitHub = view.findViewById(R.id.btnUpdateGitHub)
        btnClose = view.findViewById(R.id.btnUpdateClose)

        tvVersionBadge.text = "v${updateManager.currentVersionName}"

        btnClose.setOnClickListener {
            cancelFlag.set(true)
            dismiss()
        }

        btnGitHub.setOnClickListener {
            val url = activeRelease?.htmlUrl?.takeIf { it.isNotBlank() }
                ?: "https://github.com/${updateManager.repoSlug}/releases"
            runCatching {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            }
        }

        btnSkip.setOnClickListener {
            activeRelease?.let { rel ->
                updateManager.skipVersion(rel.tagName)
                onUpdateDismissedOrSkipped?.invoke()
                Toast.makeText(requireContext(), "Skipped ${rel.tagName}", Toast.LENGTH_SHORT).show()
                dismiss()
            }
        }

        btnPrimary.setOnClickListener {
            when {
                isDownloading -> {
                    cancelFlag.set(true)
                    tvProgressDetail.text = "Cancelling download..."
                }
                downloadedApk != null && downloadedApk!!.exists() -> {
                    requestInstall(downloadedApk!!)
                }
                activeRelease != null -> {
                    startDownload(activeRelease!!)
                }
                else -> {
                    runUpdateCheck()
                }
            }
        }

        val preload = preloadedRelease
        if (preload != null) {
            showReleaseAvailable(preload)
        } else {
            runUpdateCheck()
        }
    }

    private fun runUpdateCheck() {
        activeRelease = null
        downloadedApk = null
        notesContainer.visibility = View.GONE
        btnSkip.visibility = View.GONE
        progressContainer.visibility = View.VISIBLE
        pbProgress.isIndeterminate = true
        tvProgressDetail.text = "Checking github.com/${updateManager.repoSlug}..."
        tvStatus.text = "Checking for the latest release..."
        btnPrimary.isEnabled = false

        ioExecutor.execute {
            val result = updateManager.checkForUpdate()
            activity?.runOnUiThread {
                if (!isAdded) return@runOnUiThread
                progressContainer.visibility = View.GONE
                pbProgress.isIndeterminate = false
                btnPrimary.isEnabled = true

                when (result) {
                    is UpdateCheckResult.UpdateAvailable -> {
                        updateManager.clearSkippedVersion()
                        showReleaseAvailable(result.release)
                    }
                    is UpdateCheckResult.UpToDate -> {
                        tvTitle.text = "Up to Date ✓"
                        tvStatus.text = "You're running the latest version (v${result.currentVersion})."
                        btnPrimary.text = "Check Again"
                    }
                    is UpdateCheckResult.Error -> {
                        tvTitle.text = "Update Check"
                        tvStatus.text = result.message
                        btnPrimary.text = "Retry Check"
                    }
                }
            }
        }
    }

    private fun showReleaseAvailable(release: ReleaseInfo) {
        activeRelease = release
        tvTitle.text = "Update Available"
        tvStatus.text = "New version ${release.tagName} is ready (installed: v${updateManager.currentVersionName})."
        notesContainer.visibility = View.VISIBLE
        val sizeText = AppUpdateManager.formatBytes(release.apkSizeBytes)
        val shaTag = if (release.sha256DownloadUrl != null) " · SHA-256 verified" else ""
        tvReleaseMeta.text = "${release.releaseName}${if (sizeText.isNotBlank()) " · $sizeText" else ""}$shaTag"
        tvReleaseNotes.text = release.releaseNotes
        btnSkip.visibility = View.VISIBLE
        btnPrimary.text = "Download & Install ${release.tagName}"
        btnPrimary.isEnabled = true
    }

    private fun startDownload(release: ReleaseInfo) {
        isDownloading = true
        cancelFlag.set(false)
        progressContainer.visibility = View.VISIBLE
        pbProgress.isIndeterminate = false
        pbProgress.progress = 0
        tvProgressDetail.text = "Starting download..."
        btnPrimary.text = "Cancel Download"
        btnSkip.visibility = View.GONE

        ioExecutor.execute {
            val res = updateManager.downloadAndVerifyApk(release, cancelFlag) { prog ->
                activity?.runOnUiThread {
                    if (!isAdded) return@runOnUiThread
                    pbProgress.isIndeterminate = prog.totalBytes <= 0L
                    pbProgress.progress = prog.percent
                    val dlStr = AppUpdateManager.formatBytes(prog.bytesDownloaded)
                    val totStr = AppUpdateManager.formatBytes(prog.totalBytes)
                    tvProgressDetail.text = if (prog.totalBytes > 0L) {
                        "${prog.phase} ($dlStr / $totStr · ${prog.percent}%)"
                    } else {
                        prog.phase
                    }
                }
            }

            activity?.runOnUiThread {
                if (!isAdded) return@runOnUiThread
                isDownloading = false
                when (res) {
                    is DownloadResult.Success -> {
                        downloadedApk = res.apkFile
                        pbProgress.isIndeterminate = false
                        pbProgress.progress = 100
                        tvProgressDetail.text = if (res.sha256Verified) {
                            "Download complete · SHA-256 verified ✓"
                        } else {
                            "Download complete · Ready to install"
                        }
                        btnPrimary.text = "Install Now"
                        requestInstall(res.apkFile)
                    }
                    is DownloadResult.Cancelled -> {
                        progressContainer.visibility = View.GONE
                        tvStatus.text = res.reason
                        btnPrimary.text = "Download & Install ${release.tagName}"
                        btnSkip.visibility = View.VISIBLE
                    }
                    is DownloadResult.Error -> {
                        progressContainer.visibility = View.GONE
                        tvStatus.text = res.message
                        btnPrimary.text = "Retry Download"
                        btnSkip.visibility = View.VISIBLE
                    }
                }
            }
        }
    }

    private fun requestInstall(apkFile: File) {
        if (!updateManager.canRequestPackageInstalls()) {
            tvStatus.text = "Grant 'Install unknown apps' permission for LensMeasure to finish updating."
            unknownSourcesLauncher.launch(updateManager.createUnknownSourcesSettingsIntent())
            return
        }
        launchSystemInstaller(apkFile)
    }

    private fun launchSystemInstaller(apkFile: File) {
        try {
            startActivity(updateManager.createInstallApkIntent(apkFile))
        } catch (e: Exception) {
            Toast.makeText(
                requireContext(),
                "Could not launch Android installer: ${e.localizedMessage}",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        cancelFlag.set(true)
        ioExecutor.shutdownNow()
    }
}
