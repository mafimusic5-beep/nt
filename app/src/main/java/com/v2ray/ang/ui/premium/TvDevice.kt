package com.v2ray.ang.ui.premium

import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration

/**
 * Detect the television form factor, not an attached hardware keyboard.
 * Android TV and Google TV often report a leanback feature; OEM boxes may
 * only report UI_MODE_TYPE_TELEVISION.
 */
fun Context.isSkryonTv(): Boolean {
    val mode = resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK
    return mode == Configuration.UI_MODE_TYPE_TELEVISION ||
        packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
}
