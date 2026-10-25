
package app.lawnchair.util

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.util.Log
import org.xmlpull.v1.XmlPullParser

/**
 * Detects the app drawer column count, workspace grid, and hotseat count from the device's stock/default launcher.
 * - If the stock launcher has 4 columns (e.g. 4x5 or 4x6 on standard phones like Vivo, Oppo, Realme, Xiaomi, Samsung), returns 4 columns.
 * - If the stock launcher has 5 columns (or large displays), returns 5 columns.
 * - Enforces a minimum of 4 columns on smartphones so that 3 columns never occurs.
 */
object DefaultLauncherDetector {
    private const val TAG = "DefaultLauncherDetector"

    data class LauncherGrid(
        val drawerColumns: Int,
        val workspaceColumns: Int,
        val workspaceRows: Int,
        val hotseatColumns: Int
    )

    private var cachedGrid: LauncherGrid? = null

    @JvmStatic
    fun getGrid(context: Context): LauncherGrid {
        cachedGrid?.let { return it }

        val detected = detectFromSystem(context)
        val fallback = getDefaultGrid(context)
        val grid = detected ?: fallback

        // Smartphones should never have fewer than 4 columns in the app drawer or workspace,
        // and default to 5 hotseat (dock) icons as standard on Vivo and Android phones.
        val finalGrid = LauncherGrid(
            drawerColumns = grid.drawerColumns.coerceIn(4, 6),
            workspaceColumns = grid.workspaceColumns.coerceIn(4, 6),
            workspaceRows = grid.workspaceRows.coerceIn(4, 7),
            hotseatColumns = (if (grid.hotseatColumns in 4..6) grid.hotseatColumns else 5).coerceIn(4, 6)
        )
        Log.i(TAG, "Final stock launcher grid: $finalGrid (raw detected: $detected)")
        cachedGrid = finalGrid
        return finalGrid
    }

    @JvmStatic
    fun getDrawerColumns(context: Context): Int = getGrid(context).drawerColumns

    @JvmStatic
    fun getWorkspaceColumns(context: Context): Int = getGrid(context).workspaceColumns

    @JvmStatic
    fun getWorkspaceRows(context: Context): Int = getGrid(context).workspaceRows

    @JvmStatic
    fun getHotseatColumns(context: Context): Int = getGrid(context).hotseatColumns

    private fun getDefaultGrid(context: Context): LauncherGrid {
        val dm = context.resources.displayMetrics
        val sw = minOf(dm.widthPixels, dm.heightPixels) / dm.density
        return if (sw >= 400f) {
            // Large screens or phablets
            LauncherGrid(drawerColumns = 5, workspaceColumns = 5, workspaceRows = 5, hotseatColumns = 5)
        } else {
            // Standard phones (360dp - 392dp, such as Vivo, Oppo, Xiaomi, Samsung)
            LauncherGrid(drawerColumns = 4, workspaceColumns = 4, workspaceRows = 5, hotseatColumns = 5)
        }
    }

    private fun detectFromSystem(context: Context): LauncherGrid? {
        try {
            val pm = context.packageManager
            val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            val homeActivities = pm.queryIntentActivities(homeIntent, PackageManager.MATCH_ALL)

            // Prioritize system/stock launchers over 3rd party apps
            val sortedActivities = homeActivities.sortedByDescending {
                val appInfo = it.activityInfo?.applicationInfo
                if (appInfo != null && (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0) 1 else 0
            }

            for (resolveInfo in sortedActivities) {
                val pkg = resolveInfo.activityInfo?.packageName ?: continue
                if (pkg == context.packageName) continue

                // 1. Try reading device_profiles.xml from stock launcher
                val gridFromXml = extractGridFromPackageXml(context, pkg)
                if (gridFromXml != null) {
                    Log.i(TAG, "Successfully extracted grid from $pkg: $gridFromXml")
                    return gridFromXml
                }

                // 2. Try OEM integer resources
                val gridFromRes = extractGridFromPackageResources(context, pkg)
                if (gridFromRes != null) {
                    Log.i(TAG, "Successfully extracted grid from OEM resources of $pkg: $gridFromRes")
                    return gridFromRes
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Failed detecting from stock launcher: ", t)
        }
        return null
    }

    private fun extractGridFromPackageXml(context: Context, pkg: String): LauncherGrid? {
        try {
            val foreignContext = context.createPackageContext(pkg, Context.CONTEXT_IGNORE_SECURITY)
            val res = foreignContext.resources
            val xmlId = res.getIdentifier("device_profiles", "xml", pkg)
            if (xmlId == 0) return null

            val dm = context.resources.displayMetrics
            val sw = minOf(dm.widthPixels, dm.heightPixels) / dm.density
            val parser = res.getXml(xmlId)
            var eventType = parser.eventType

            var currentCols = -1
            var currentRows = -1
            var currentAllAppsCols: Int? = null
            var currentHotseatCols: Int? = null

            var bestFitMinWidth = -1f
            var bestGrid: LauncherGrid? = null
            var defaultCandidateGrid: LauncherGrid? = null

            while (eventType != XmlPullParser.END_DOCUMENT) {
                if (eventType == XmlPullParser.START_TAG) {
                    when (parser.name) {
                        "grid-option" -> {
                            currentCols = -1
                            currentRows = -1
                            currentAllAppsCols = null
                            currentHotseatCols = null

                            for (i in 0 until parser.attributeCount) {
                                val attrName = parser.getAttributeName(i)
                                when (attrName) {
                                    "numColumns" -> currentCols = parser.getAttributeIntValue(i, -1)
                                    "numRows" -> currentRows = parser.getAttributeIntValue(i, -1)
                                    "numAllAppsColumns" -> {
                                        val v = parser.getAttributeIntValue(i, -1)
                                        if (v > 0) currentAllAppsCols = v
                                    }
                                    "numHotseatIcons" -> {
                                        val v = parser.getAttributeIntValue(i, -1)
                                        if (v > 0) currentHotseatCols = v
                                    }
                                }
                            }
                            if (currentCols >= 4 && defaultCandidateGrid == null) {
                                defaultCandidateGrid = LauncherGrid(
                                    drawerColumns = currentAllAppsCols ?: currentCols,
                                    workspaceColumns = currentCols,
                                    workspaceRows = if (currentRows > 0) currentRows else 5,
                                    hotseatColumns = currentHotseatCols ?: 5
                                )
                            }
                        }
                        "display-option" -> {
                            var minWidthDps = 0f
                            var canBeDefault = false
                            for (i in 0 until parser.attributeCount) {
                                val attrName = parser.getAttributeName(i)
                                when (attrName) {
                                    "minWidthDps" -> minWidthDps = parser.getAttributeFloatValue(i, 0f)
                                    "canBeDefault" -> canBeDefault = parser.getAttributeBooleanValue(i, false)
                                }
                            }

                            // A display-option matches if it fits within the device width with a small tolerance
                            if (minWidthDps > 0f && minWidthDps <= sw + 15f && currentCols > 0) {
                                if (minWidthDps > bestFitMinWidth) {
                                    bestFitMinWidth = minWidthDps
                                    bestGrid = LauncherGrid(
                                        drawerColumns = currentAllAppsCols ?: currentCols,
                                        workspaceColumns = currentCols,
                                        workspaceRows = if (currentRows > 0) currentRows else 5,
                                        hotseatColumns = currentHotseatCols ?: 5
                                    )
                                }
                            }
                        }
                    }
                }
                eventType = parser.next()
            }

            return bestGrid ?: defaultCandidateGrid
        } catch (t: Throwable) {
            Log.w(TAG, "Could not extract grid from $pkg: ${t.message}")
        }
        return null
    }

    private fun extractGridFromPackageResources(context: Context, pkg: String): LauncherGrid? {
        try {
            val foreignContext = context.createPackageContext(pkg, Context.CONTEXT_IGNORE_SECURITY)
            val res = foreignContext.resources

            val colKeys = listOf(
                "all_apps_columns", "apps_grid_columns", "drawer_columns",
                "workspace_cell_count_x", "cell_layout_cells_x", "config_cell_count_x", "num_columns"
            )
            val rowKeys = listOf(
                "workspace_cell_count_y", "cell_layout_cells_y", "config_cell_count_y", "num_rows"
            )

            var cols: Int? = null
            for (key in colKeys) {
                val id = res.getIdentifier(key, "integer", pkg)
                if (id != 0) {
                    val v = res.getInteger(id)
                    if (v in 4..6) {
                        cols = v
                        break
                    }
                }
            }

            var rows: Int? = null
            for (key in rowKeys) {
                val id = res.getIdentifier(key, "integer", pkg)
                if (id != 0) {
                    val v = res.getInteger(id)
                    if (v in 4..7) {
                        rows = v
                        break
                    }
                }
            }

            if (cols != null) {
                val finalRows = rows ?: 5
                return LauncherGrid(
                    drawerColumns = cols,
                    workspaceColumns = cols,
                    workspaceRows = finalRows,
                    hotseatColumns = 5
                )
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Could not extract OEM resources from $pkg: ${t.message}")
        }
        return null
    }
}


