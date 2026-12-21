package com.example.jobwidget.updater

import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.example.jobwidget.databinding.DialogAppDownloadBinding
import com.example.jobwidget.databinding.DialogAppUpdateBinding
import kotlinx.coroutines.launch
import java.util.Locale

object AppUpdateDialogHelper {

    fun showUpdateDialog(
        activity: AppCompatActivity,
        release: ReleaseInfo,
        onNeedInstallPermission: (ReleaseInfo) -> Unit
    ) {
        val currentVer = AppUpdateManager.getCurrentVersionName(activity)
        val notes = release.notes.takeIf { it.isNotBlank() }
            ?: "• Bug fixes and performance improvements"
        val sizePart = if (release.apkSizeBytes > 0L) {
            String.format(Locale.ENGLISH, " • %.1f MB", release.apkSizeBytes / (1024f * 1024f))
        } else {
            ""
        }

        val dialogBinding = DialogAppUpdateBinding.inflate(activity.layoutInflater)
        dialogBinding.tvUpdateTagPill.text = release.tagName
        dialogBinding.tvUpdateMeta.text = "v$currentVer → ${release.tagName}$sizePart"
        dialogBinding.tvUpdateNotes.text = notes

        val dialog = AlertDialog.Builder(activity)
            .setView(dialogBinding.root)
            .create()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        dialogBinding.btnUpdateLater.setOnClickListener { dialog.dismiss() }
        dialogBinding.btnUpdateNow.setOnClickListener {
            dialog.dismiss()
            if (AppUpdateManager.canRequestPackageInstalls(activity)) {
                startUpdateDownload(activity, release)
            } else {
                onNeedInstallPermission(release)
            }
        }
        dialog.show()
    }

    fun startUpdateDownload(activity: AppCompatActivity, release: ReleaseInfo) {
        val sizePart = if (release.apkSizeBytes > 0L) {
            String.format(Locale.ENGLISH, " • %.1f MB", release.apkSizeBytes / (1024f * 1024f))
        } else {
            ""
        }
        val dialogBinding = DialogAppDownloadBinding.inflate(activity.layoutInflater)
        dialogBinding.tvDownloadMeta.text = "${release.tagName}$sizePart"
        dialogBinding.tvDownloadPercent.text = "0%"
        dialogBinding.progressDownload.progress = 0
        dialogBinding.tvDownloadStatus.text = "Connecting…"

        val progressDialog = AlertDialog.Builder(activity)
            .setView(dialogBinding.root)
            .setCancelable(false)
            .create()
        progressDialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        progressDialog.show()

        activity.lifecycleScope.launch {
            val result = AppUpdateManager.downloadAndInstallUpdate(
                context = activity,
                release = release,
                onProgress = { pct ->
                    dialogBinding.progressDownload.progress = pct
                    dialogBinding.tvDownloadPercent.text = "$pct%"
                    dialogBinding.tvDownloadStatus.text = if (pct >= 100) {
                        "Preparing installer…"
                    } else {
                        "Downloading APK…"
                    }
                }
            )
            if (!activity.isFinishing && !activity.isDestroyed) {
                progressDialog.dismiss()
            }
            result.onFailure { err ->
                Toast.makeText(
                    activity,
                    "Update failed: ${err.message ?: "Download error"}",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }
}
