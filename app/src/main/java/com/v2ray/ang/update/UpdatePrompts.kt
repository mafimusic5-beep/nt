package com.v2ray.ang.update

import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.core.content.FileProvider
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Update policy is unchanged; the shared card provides phone and D-pad navigation. */
internal class UpdatePrompts(private val activity: ComponentActivity) : DefaultLifecycleObserver {
    private var dialog: AlertDialog? = null
    private var visibleCode: Int? = null
    private var mandatory = false
    private var downloading = false
    private var latest: Offer? = null
    private var card: UpdateCard? = null

    override fun onCreate(owner: LifecycleOwner) {
        activity.lifecycleScope.launch {
            activity.repeatOnLifecycle(Lifecycle.State.STARTED) {
                AndroidUpdates.mandatory.collect { if (it) present(AndroidUpdates.latestRequired, true) }
            }
        }
    }

    override fun onStart(owner: LifecycleOwner) {
        refresh()
    }

    fun refresh() {
        if (AndroidUpdates.blocked(activity)) present(null, true)
        activity.lifecycleScope.launch {
            val offer = AndroidUpdates.check(activity)
            latest = offer
            if (!activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return@launch
            val locked = AndroidUpdates.blocked(activity)
            if (locked || (offer != null && offer.code !in AndroidUpdates.postponed)) present(offer, locked)
        }
    }

    override fun onResume(owner: LifecycleOwner) {
        if (AndroidUpdates.blocked(activity) && dialog?.isShowing != true) present(latest, true)
    }

    private fun present(offer: Offer?, locked: Boolean) {
        if (activity.isFinishing || activity.isDestroyed || downloading) return
        if (dialog?.isShowing == true && mandatory == locked && visibleCode == offer?.code) return
        dialog?.dismiss()
        visibleCode = offer?.code
        mandatory = locked
        val view = UpdateCard(activity)
        view.offer(offer?.version, locked, { install() }, {
            dialog?.dismiss()
            if (locked) activity.finishAndRemoveTask() else offer?.let { AndroidUpdates.postponed.add(it.code) }
        })
        card = view
        dialog = view.show(locked)
    }

    private fun install() {
        if (downloading) return
        downloading = true
        activity.lifecycleScope.launch {
            try {
                if (Build.VERSION.SDK_INT >= 26 && !activity.packageManager.canRequestPackageInstalls()) {
                    dialog?.dismiss()
                    activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + activity.packageName)))
                    return@launch
                }
                val view = requireNotNull(card)
                val progress = requireNotNull(dialog)
                progress.setCancelable(false)
                progress.setCanceledOnTouchOutside(false)
                view.downloading()
                val offer = requireNotNull(AndroidUpdates.check(activity))
                val apk = AndroidUpdates.download(activity, offer, onBytes = { bytes, total ->
                    activity.runOnUiThread { if (progress.isShowing) view.progress(bytes, total) }
                }) {}
                progress.dismiss()
                val uri = FileProvider.getUriForFile(activity, activity.packageName + ".cache", apk)
                activity.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                dialog?.dismiss()
                if (!activity.isFinishing && !activity.isDestroyed) {
                    dialog = AlertDialog.Builder(activity).setMessage("Не удалось получить или установить проверенный APK.")
                        .setCancelable(false).setPositiveButton("Закрыть") { _, _ ->
                            if (AndroidUpdates.blocked(activity)) present(null, true)
                        }.show()
                }
            } finally { downloading = false }
        }
    }

    override fun onDestroy(owner: LifecycleOwner) { dialog?.dismiss() }
}
