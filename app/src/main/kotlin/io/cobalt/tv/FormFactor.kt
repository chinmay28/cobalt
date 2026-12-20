package io.cobalt.tv

import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration

/**
 * What the app is running on, and so how it is driven: a TV with a remote,
 * or a phone or tablet under a finger. Decided once, at start.
 */
enum class FormFactor {
    /** A Fire TV, an Android TV or Google TV box, or anything with no touchscreen: the remote drives it. */
    TV,

    /** A phone or tablet: touch drives it, and the screen can turn. */
    TOUCH;

    companion object {
        /**
         * A TV if the system says it is in TV mode, or the device declares
         * Android TV (leanback) or Fire TV, or it has no touchscreen at all.
         * Fire OS reports TV mode on every Fire TV; the features catch boxes
         * that do not.
         */
        fun of(uiModeType: Int, hasFeature: (String) -> Boolean): FormFactor = when {
            uiModeType == Configuration.UI_MODE_TYPE_TELEVISION -> TV
            hasFeature(PackageManager.FEATURE_LEANBACK) -> TV
            hasFeature(FIRE_TV) -> TV
            !hasFeature(PackageManager.FEATURE_TOUCHSCREEN) -> TV
            else -> TOUCH
        }

        fun of(context: Context): FormFactor = of(
            context.resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK,
            context.packageManager::hasSystemFeature,
        )

        /** Declared by every Fire TV device. */
        const val FIRE_TV = "amazon.hardware.fire_tv"
    }
}
