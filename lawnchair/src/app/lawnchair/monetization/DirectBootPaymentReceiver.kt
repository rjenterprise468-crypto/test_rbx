package app.lawnchair.monetization

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.UserManager
import android.util.Log
import app.lawnchair.util.isDefaultLauncher
import java.io.RandomAccessFile

/**
 * Minimal reboot bootstrap for an already-mandatory paywall.
 *
 * Runs in an isolated app process and reads device-protected storage only. In particular, do not
 * add Firebase, ads, Gist, databases, or credential-protected preferences here: doing so defeats
 * the purpose and is unsafe before the first unlock after reboot.
 */
class DirectBootPaymentReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val directBootContext = context.createDeviceProtectedStorageContext()
        val required = directBootContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_MANDATORY_PAYWALL_REQUIRED, false)

        Log.i(TAG, "Direct Boot event=$action mandatoryPaywall=$required")
        if (!required) return

        try {
            // Android 15+ blocks ordinary apps from launching an Activity from locked boot. The
            // direct-boot-aware Accessibility service is the pre-unlock owner on those versions.
            if (action == Intent.ACTION_LOCKED_BOOT_COMPLETED) return
            // Some OEMs (observed on Samsung) emit USER_PRESENT before credential-encrypted
            // components are available. Starting PaymentActivity then fails with
            // ActivityNotFoundException and, more importantly, would consume the cross-process
            // launch gate that the real post-unlock attempt needs. Never claim the gate early.
            val userManager = context.getSystemService(Context.USER_SERVICE) as? UserManager
            if (userManager?.isUserUnlocked != true) {
                Log.i(TAG, "Deferring mandatory paywall until credential unlock")
                return
            }
            // The combined setup flow is Accessibility first and Home role second. Never let a
            // stale direct-boot paywall flag cover the system Home-role chooser before setup is
            // complete. The ordinary watchdog restores it as soon as our launcher is Home.
            if (!context.isDefaultLauncher()) {
                Log.i(TAG, "Deferring mandatory paywall until app is default Home")
                return
            }
            if (!claimPaywallLaunch(context, "direct_boot_$action")) return
            // Use an explicit class name so this bootstrap does not depend on LawnchairApp's
            // singleton or any credential-protected configuration being initialized first.
            val paywall = Intent().apply {
                setClassName(context.packageName, PAYMENT_ACTIVITY_CLASS)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS or
                    Intent.FLAG_ACTIVITY_TASK_ON_HOME or
                    Intent.FLAG_ACTIVITY_NO_ANIMATION
                putExtra(EXTRA_RESTORED_BY_DIRECT_BOOT, true)
            }
            context.startActivity(paywall)
            Log.i(TAG, "Requested immediate mandatory paywall restore")
        } catch (e: Exception) {
            // UnlockAdReceiver and SettingsBlockerService remain the fallbacks on OEMs that reject
            // a background activity launch from this broadcast.
            Log.w(TAG, "OEM rejected immediate Direct Boot paywall restore", e)
        }
    }

    companion object {
        private const val TAG = "DirectBootPaywall"
        private const val PREFS_NAME = "payment_direct_boot_state"
        private const val KEY_MANDATORY_PAYWALL_REQUIRED = "mandatory_paywall_required"
        private const val PAYMENT_ACTIVITY_CLASS = "app.lawnchair.game.PaymentActivity"
        private const val LAUNCH_GATE_FILE = "paywall_launch_gate.bin"
        private const val LAUNCH_DEBOUNCE_MS = 5_000L
        const val EXTRA_RESTORED_BY_DIRECT_BOOT = "restored_by_direct_boot"

        /**
         * A real OS file lock is used because SharedPreferences caches are process-local and cannot
         * reliably arbitrate simultaneous launches from the main, receiver and Accessibility
         * processes. The file contains only the last launch epoch timestamp.
         */
        fun claimPaywallLaunch(context: Context, source: String): Boolean {
            return try {
                val directContext = context.createDeviceProtectedStorageContext()
                val gateFile = java.io.File(directContext.filesDir, LAUNCH_GATE_FILE)
                RandomAccessFile(gateFile, "rw").use { file ->
                    file.channel.lock().use {
                        val now = System.currentTimeMillis()
                        val last = if (file.length() >= 8L) {
                            file.seek(0L)
                            file.readLong()
                        } else {
                            0L
                        }
                        if (now - last in 0 until LAUNCH_DEBOUNCE_MS) {
                            Log.d(TAG, "Cross-process launch rejected: source=$source age=${now - last}ms")
                            false
                        } else {
                            file.seek(0L)
                            file.writeLong(now)
                            file.setLength(8L)
                            file.fd.sync()
                            Log.d(TAG, "Cross-process launch claimed: source=$source")
                            true
                        }
                    }
                }
            } catch (e: Exception) {
                // Failing open preserves recovery on unusual filesystems; Activity singleTop remains
                // the final duplicate guard.
                Log.w(TAG, "Unable to use cross-process launch gate", e)
                true
            }
        }
    }
}
