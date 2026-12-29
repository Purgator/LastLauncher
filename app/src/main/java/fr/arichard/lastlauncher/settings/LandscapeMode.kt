package fr.arichard.lastlauncher.settings

import android.content.pm.ActivityInfo
import androidx.appcompat.app.AppCompatActivity

internal object LandscapeMode {

    fun apply(activity: AppCompatActivity) {
        activity.requestedOrientation = if (Prefs(activity).landscapeMode) {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        } else {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
    }
}