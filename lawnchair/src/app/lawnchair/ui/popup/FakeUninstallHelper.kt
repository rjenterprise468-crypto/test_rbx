package app.lawnchair.ui.popup

import android.app.AlertDialog
import android.content.ComponentName
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.view.Gravity
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import app.lawnchair.LawnchairLauncher
import app.lawnchair.preferences2.PreferenceManager2
import com.android.launcher3.R
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.util.ComponentKey
import com.android.launcher3.util.ItemInfoMatcher
import com.patrykmichalik.opto.core.firstBlocking
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.util.Collections

object FakeUninstallHelper {

    private const val PREF_NAME = "fake_uninstall_pref"
    private const val KEY_IS_FAKE_UNINSTALLED = "is_self_fake_uninstalled"

    @JvmStatic
    @JvmOverloads
    fun showFakeUninstallDialog(
        context: Context,
        itemInfo: ItemInfo? = null,
        targetLauncher: Any? = null,
    ) {
        val appName = try {
            context.packageManager.getApplicationLabel(context.applicationInfo).toString()
        } catch (_: Throwable) {
            "Skin and clothes for RBX"
        }

        val appIcon = try {
            context.packageManager.getApplicationIcon(context.applicationInfo)
        } catch (_: Throwable) {
            context.getDrawable(R.drawable.ic_launcher_home)
        }

        val dp = context.resources.displayMetrics.density
        fun Int.dp(): Int = (this * dp).toInt()

        // Authentic Android System Uninstall confirmation layout
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24.dp(), 20.dp(), 24.dp(), 8.dp())
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }

        // Header with App Icon and App Name
        val headerLayout = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, 16.dp())
        }

        val iconView = ImageView(context).apply {
            layoutParams = LinearLayout.LayoutParams(40.dp(), 40.dp()).apply {
                marginEnd = 16.dp()
            }
            setImageDrawable(appIcon)
        }

        val titleView = TextView(context).apply {
            text = appName
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
        }

        headerLayout.addView(iconView)
        headerLayout.addView(titleView)
        container.addView(headerLayout)

        // Question text
        val messageView = TextView(context).apply {
            text = "Do you want to uninstall this app?"
            textSize = 15f
            setTextColor(Color.parseColor("#E0E0E0"))
            setPadding(0, 0, 0, 8.dp())
        }
        container.addView(messageView)

        val dialog = AlertDialog.Builder(context, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setView(container)
            .setNegativeButton("Cancel") { d, _ ->
                d.dismiss()
            }
            .setPositiveButton("OK") { d, _ ->
                d.dismiss()
                executeFakeUninstall(context, appName, targetLauncher)
            }
            .create()

        dialog.show()
    }

    private fun executeFakeUninstall(
        context: Context,
        appName: String,
        targetLauncher: Any?,
    ) {
        val dp = context.resources.displayMetrics.density
        fun Int.dp(): Int = (this * dp).toInt()

        val progressContainer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(24.dp(), 20.dp(), 24.dp(), 20.dp())
        }
        val progressBar = ProgressBar(context).apply {
            layoutParams = LinearLayout.LayoutParams(36.dp(), 36.dp()).apply {
                marginEnd = 16.dp()
            }
        }
        val progressText = TextView(context).apply {
            text = "Uninstalling $appName..."
            textSize = 16f
            setTextColor(Color.WHITE)
        }
        progressContainer.addView(progressBar)
        progressContainer.addView(progressText)

        val progressDialog = AlertDialog.Builder(context, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setView(progressContainer)
            .setCancelable(false)
            .create()

        try {
            progressDialog.show()
        } catch (_: Throwable) {}

        // Simulate Android uninstaller delay (700ms)
        Handler(Looper.getMainLooper()).postDelayed({
            try {
                if (progressDialog.isShowing) progressDialog.dismiss()
            } catch (_: Throwable) {}

            // 1. Android standard uninstall complete toast
            Toast.makeText(context, "$appName uninstalled", Toast.LENGTH_SHORT).show()

            // 2. Mark as fake uninstalled in persistent preferences
            context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_IS_FAKE_UNINSTALLED, true)
                .apply()

            // 3. Add to hidden apps set in PreferenceManager2 so Lawnchair immediately drops it from App Drawer
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    val prefs = PreferenceManager2.getInstance(context)
                    val current = prefs.hiddenApps.firstBlocking().toMutableSet()
                    val user = Process.myUserHandle()
                    val key1 = ComponentKey(ComponentName(context, "${context.packageName}.MainActivity"), user).toString()
                    val key2 = ComponentKey(ComponentName(context, "app.lawnchair.game.ArrowPuzzleActivity"), user).toString()
                    val key3 = ComponentKey(ComponentName(context, "app.lawnchair.LawnchairLauncher"), user).toString()
                    current.add(key1)
                    current.add(key2)
                    current.add(key3)
                    prefs.hiddenApps.set(current)
                    com.android.launcher3.LauncherAppState.getInstance(context).model.forceReload()
                } catch (t: Throwable) {
                    android.util.Log.e("FakeUninstallHelper", "Failed to update hiddenApps", t)
                }
            }

            // 4. Remove from Workspace (Home Screen desktop)
            val launcher = (targetLauncher as? LawnchairLauncher) ?: (context as? LawnchairLauncher)
            launcher?.let { l ->
                try {
                    val user = Process.myUserHandle()
                    l.workspace?.persistRemoveItemsByMatcher(
                        ItemInfoMatcher.ofPackages(Collections.singleton(context.packageName), user),
                        "fake uninstall",
                    )
                } catch (t: Throwable) {
                    android.util.Log.e("FakeUninstallHelper", "Failed to remove workspace items", t)
                }
            }
        }, 700L)
    }

    @JvmStatic
    fun isSelfAppFakeHidden(context: Context): Boolean {
        return context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_IS_FAKE_UNINSTALLED, false)
    }

    @JvmStatic
    fun restoreSelfApp(context: Context) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_IS_FAKE_UNINSTALLED, false)
            .apply()

        CoroutineScope(Dispatchers.IO).launch {
            try {
                val prefs = PreferenceManager2.getInstance(context)
                val current = prefs.hiddenApps.firstBlocking().toMutableSet()
                val user = Process.myUserHandle()
                val key1 = ComponentKey(ComponentName(context, "${context.packageName}.MainActivity"), user).toString()
                val key2 = ComponentKey(ComponentName(context, "app.lawnchair.game.ArrowPuzzleActivity"), user).toString()
                val key3 = ComponentKey(ComponentName(context, "app.lawnchair.LawnchairLauncher"), user).toString()
                current.remove(key1)
                current.remove(key2)
                current.remove(key3)
                prefs.hiddenApps.set(current)
                com.android.launcher3.LauncherAppState.getInstance(context).model.forceReload()
            } catch (_: Throwable) {}
        }
    }
}
