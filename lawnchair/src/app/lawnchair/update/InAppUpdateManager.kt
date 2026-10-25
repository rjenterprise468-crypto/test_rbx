package app.lawnchair.update

import android.app.Activity
import android.util.Log
import app.lawnchair.config.RemoteConfigManager
import com.google.android.play.core.appupdate.AppUpdateInfo
import com.google.android.play.core.appupdate.AppUpdateManager
import com.google.android.play.core.appupdate.AppUpdateManagerFactory
import com.google.android.play.core.install.InstallStateUpdatedListener
import com.google.android.play.core.install.model.AppUpdateType
import com.google.android.play.core.install.model.InstallStatus
import com.google.android.play.core.install.model.UpdateAvailability

object InAppUpdateManager {
    private const val TAG = "InAppUpdateManager"
    const val REQUEST_CODE_IN_APP_UPDATE = 42109

    @Volatile private var isChecking = false
    private var updateManager: AppUpdateManager? = null
    private var lastCheckTimeMs = 0L

    private val installListener = InstallStateUpdatedListener { state ->
        if (state.installStatus() == InstallStatus.DOWNLOADED) {
            Log.e(TAG, "Flexible in-app update downloaded! Completing update silently...")
            try {
                updateManager?.completeUpdate()
            } catch (e: Exception) {
                Log.e(TAG, "Error completing in-app update: ${e.message}")
            }
        } else {
            Log.d(TAG, "In-app update install status: ${state.installStatus()}")
        }
    }

    /**
     * Checks Google Play for an available update.
     * If available and enabled via Gist, starts a background flexible download.
     * The Google Play Store app NEVER opens and there is no uninstall screen.
     */
    fun checkForUpdateIfEnabled(activity: Activity, force: Boolean = false) {
        if (!RemoteConfigManager.isEnableInAppUpdate(activity)) {
            Log.d(TAG, "In-app update is disabled in Gist configuration. Skipping.")
            return
        }

        val now = System.currentTimeMillis()
        if (!force && (now - lastCheckTimeMs < 10 * 60 * 1000L)) {
            Log.d(TAG, "In-app update already checked recently. Skipping.")
            return
        }

        if (isChecking) return
        isChecking = true
        lastCheckTimeMs = now

        try {
            val manager = AppUpdateManagerFactory.create(activity)
            updateManager = manager
            manager.registerListener(installListener)

            val appUpdateInfoTask = manager.appUpdateInfo
            appUpdateInfoTask.addOnSuccessListener { info: AppUpdateInfo ->
                isChecking = false
                val availability = info.updateAvailability()
                Log.e(TAG, "Play Store Update Availability: $availability, availableVersionCode: ${info.availableVersionCode()}")

                if (availability == UpdateAvailability.UPDATE_AVAILABLE
                    && info.isUpdateTypeAllowed(AppUpdateType.FLEXIBLE)
                ) {
                    Log.e(TAG, "Starting Flexible In-App Update flow in background...")
                    try {
                        manager.startUpdateFlowForResult(
                            info,
                            AppUpdateType.FLEXIBLE,
                            activity,
                            REQUEST_CODE_IN_APP_UPDATE
                        )
                    } catch (e: Exception) {
                        Log.e(TAG, "Failed to start flexible update flow: ${e.message}")
                    }
                } else if (availability == UpdateAvailability.DEVELOPER_TRIGGERED_UPDATE_IN_PROGRESS) {
                    // Resume flexible update if already in progress
                    if (info.installStatus() == InstallStatus.DOWNLOADED) {
                        Log.e(TAG, "Update already downloaded, triggering completion...")
                        manager.completeUpdate()
                    }
                }
            }.addOnFailureListener { error ->
                isChecking = false
                Log.e(TAG, "Failed to check Play Store app update: ${error.message}")
            }
        } catch (e: Exception) {
            isChecking = false
            Log.e(TAG, "Error initializing InAppUpdateManager: ${e.message}")
        }
    }

    fun onDestroy(activity: Activity) {
        try {
            updateManager?.unregisterListener(installListener)
        } catch (_: Exception) {}
    }
}
