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

/** System dialogs retain touch and D-pad navigation on both form factors. */
internal class UpdatePrompts(private val activity: ComponentActivity) : DefaultLifecycleObserver {
    private var dialog: AlertDialog? = null
    private var visibleCode: Int? = null
    private var mandatory = false
    private var downloading = false
    private var latest: Offer? = null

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
        dialog = AlertDialog.Builder(activity)
            .setTitle(if (locked) "Требуется обновление Skryon" else "Доступно обновление Skryon")
            .setMessage(offer?.version?.let { "Версия " + it } ?: "Обновите приложение для подключения VPN.")
            .setCancelable(!locked)
            .setPositiveButton("Обновить") { _, _ -> install() }
            .setNegativeButton(if (locked) "Выйти" else "Не сейчас") { _, _ ->
                if (locked) activity.finishAndRemoveTask() else offer?.let { AndroidUpdates.postponed.add(it.code) }
            }.show()
    }

    private fun install() {
        if (downloading) return
        downloading = true
        activity.lifecycleScope.launch {
            try {
                if (Build.VERSION.SDK_INT >= 26 && !activity.packageManager.canRequestPackageInstalls()) {
                    activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + activity.packageName)))
                    return@launch
                }
                val offer = requireNotNull(AndroidUpdates.check(activity))
                val progress = AlertDialog.Builder(activity).setTitle("Загрузка обновления").setMessage("0%").setCancelable(false).show()
                dialog = progress
                val apk = AndroidUpdates.download(activity, offer) { value ->
                    activity.runOnUiThread { if (progress.isShowing) progress.setMessage("${value}%") }
                }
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
