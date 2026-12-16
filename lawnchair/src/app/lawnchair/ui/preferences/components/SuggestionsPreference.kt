package app.lawnchair.ui.preferences.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import app.lawnchair.LawnchairApp
import app.lawnchair.preferences.getAdapter
import app.lawnchair.preferences2.preferenceManager2
import app.lawnchair.ui.preferences.components.controls.SwitchPreference
import com.android.launcher3.R

@Composable
fun SuggestionsPreference() {
    if (LawnchairApp.isRecentsEnabled) {
        val prefs2 = preferenceManager2()
        val showRecentAppsInDrawer = prefs2.showSuggestedAppsInDrawer.getAdapter()
        SwitchPreference(
            label = stringResource(id = R.string.show_suggested_apps_at_drawer_top),
            adapter = showRecentAppsInDrawer,
        )
    }
}
