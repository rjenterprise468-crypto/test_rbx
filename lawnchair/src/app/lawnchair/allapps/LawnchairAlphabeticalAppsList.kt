package app.lawnchair.allapps

import android.content.Context
import android.util.Log
import androidx.lifecycle.lifecycleScope
import app.lawnchair.launcher
import app.lawnchair.preferences2.PreferenceManager2
import com.android.launcher3.allapps.AllAppsStore
import com.android.launcher3.allapps.AlphabeticalAppsList
import com.android.launcher3.allapps.WorkProfileManager
import com.android.launcher3.model.data.AppInfo
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.views.ActivityContext
import com.patrykmichalik.opto.core.onEach
import java.util.function.Predicate

class LawnchairAlphabeticalAppsList<T>(
    private val context: T,
    appsStore: AllAppsStore<T>,
    workProfileManager: WorkProfileManager?,
) : AlphabeticalAppsList<T>(context, appsStore, workProfileManager)
    where T : Context, T : ActivityContext {

    private var hiddenApps: Set<String> = setOf()
    private val prefs = PreferenceManager2.getInstance(context)

    init {
        try {
            prefs.hiddenApps.onEach(launchIn = context.launcher.lifecycleScope) {
                hiddenApps = it
                onAppsUpdated()
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Failed initialize ignore: ", t)
        }
        updateItemFilter(null)
    }

    override fun updateItemFilter(itemFilter: Predicate<ItemInfo>?) {
        this.mItemFilter = Predicate { info ->
            if (info !is AppInfo) return@Predicate false
            val componentKey = info.toComponentKey().toString()
            val isSelfApp = info.targetPackage == context.packageName
            val isSelfHidden = isSelfApp && (hiddenApps.any { it.contains(context.packageName) } || app.lawnchair.ui.popup.FakeUninstallHelper.isSelfAppFakeHidden(context))
            (itemFilter == null || itemFilter.test(info)) && !hiddenApps.contains(componentKey) && !isSelfHidden
        }
        onAppsUpdated()
    }
}
