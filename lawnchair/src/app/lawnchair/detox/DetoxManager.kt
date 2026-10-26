package app.lawnchair.detox

import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import java.util.Calendar
import java.util.concurrent.TimeUnit
import kotlin.random.Random

object DetoxManager {

    private const val PREFS_NAME = "zenith_detox_prefs"

    // Preference keys
    private const val KEY_CHALLENGE_ACTIVE = "detox_challenge_active"
    private const val KEY_CHALLENGE_START_TIME = "detox_challenge_start_time"
    private const val KEY_CHALLENGE_DURATION_DAYS = "detox_challenge_duration_days"
    private const val KEY_BLOCKED_PACKAGES = "detox_blocked_packages"
    private const val KEY_APP_LIMIT_PREFIX = "detox_limit_"
    private const val KEY_FIRST_SETUP_COMPLETED = "detox_first_setup_completed"

    // Default 60-day challenge duration
    const val DEFAULT_CHALLENGE_DAYS = 60

    // Available time limit options in minutes (0 = Strictly Blocked / No Access)
    val TIME_LIMIT_OPTIONS = listOf(
        0,   // 0 min (Completely blocked)
        1,   // 1 minute (Micro limit / quick test)
        5,   // 5 minutes
        10,  // 10 minutes
        15,  // 15 minutes
        30,  // 30 minutes
        60,  // 1 hour
        120, // 2 hours
        180, // 3 hours
        240, // 4 hours
        300  // 5 hours
    )

    // Known social media, entertainment & doomscrolling app packages
    val SOCIAL_PACKAGES = setOf(
        "com.instagram.android",
        "com.zhiliaoapp.musically",
        "com.ss.android.ugc.trill",
        "com.facebook.katana",
        "com.facebook.orca",
        "com.facebook.lite",
        "com.snapchat.android",
        "com.twitter.android",
        "com.google.android.youtube",
        "com.reddit.frontpage",
        "com.whatsapp",
        "com.whatsapp.w4b",
        "com.pinterest",
        "com.netflix.mediaclient",
        "com.discord",
        "com.twitch.tv.android",
        "tv.twitch.android.app",
        "com.threads.android",
        "org.telegram.messenger",
        "org.thunderdog.challegram",
        "com.linkedin.android",
        "com.tumblr"
    )

    val DETOX_QUOTES = listOf(
        Pair("Disconnect to reconnect.", "Real life is happening right now, beyond the glass of your screen."),
        Pair("Reclaim your time.", "Your attention is your most precious currency. Spend it on what truly matters."),
        Pair("Mind over scrolling.", "Every time you resist picking up your phone, your focus muscle grows stronger."),
        Pair("Presence is a superpower.", "The secret of change is focusing your energy on building your future, not browsing others'."),
        Pair("Take a deep breath.", "Quiet your mind. You are in control of your digital life, not an algorithm."),
        Pair("Clarity over clutter.", "True productivity begins when distractions end."),
        Pair("One moment at a time.", "A 60-day commitment transforms self-control into a lifelong superpower."),
        Pair("Protect your peace.", "You don't need to know what everyone is doing right now. Be here today."),
        Pair("Invest in real moments.", "Memories are made in the real world with real people, not in digital feeds."),
        Pair("Stay disciplined.", "Self-discipline is choosing between what you want now and what you want most."),
        Pair("Clear mind, calm soul.", "Turn down the digital noise and listen to your own thoughts."),
        Pair("Focus is your freedom.", "When you control your impulses, you master your life.")
    )

    private fun getPrefs(context: Context): SharedPreferences {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    fun isFirstSetupCompleted(context: Context): Boolean {
        return getPrefs(context).getBoolean(KEY_FIRST_SETUP_COMPLETED, false)
    }

    fun setFirstSetupCompleted(context: Context, completed: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_FIRST_SETUP_COMPLETED, completed).apply()
    }

    fun isChallengeActive(context: Context): Boolean {
        return getPrefs(context).getBoolean(KEY_CHALLENGE_ACTIVE, true)
    }

    fun setChallengeActive(context: Context, active: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_CHALLENGE_ACTIVE, active).apply()
    }

    fun getChallengeStartTime(context: Context): Long {
        var start = getPrefs(context).getLong(KEY_CHALLENGE_START_TIME, 0L)
        if (start == 0L) {
            start = System.currentTimeMillis()
            getPrefs(context).edit().putLong(KEY_CHALLENGE_START_TIME, start).apply()
        }
        return start
    }

    fun getChallengeDurationDays(context: Context): Int {
        return getPrefs(context).getInt(KEY_CHALLENGE_DURATION_DAYS, DEFAULT_CHALLENGE_DAYS)
    }

    fun setChallengeDurationDays(context: Context, days: Int) {
        getPrefs(context).edit().putInt(KEY_CHALLENGE_DURATION_DAYS, days).apply()
    }

    fun getCurrentChallengeDay(context: Context): Int {
        val start = getChallengeStartTime(context)
        val elapsed = System.currentTimeMillis() - start
        val day = (TimeUnit.MILLISECONDS.toDays(elapsed) + 1).toInt()
        val total = getChallengeDurationDays(context)
        return day.coerceIn(1, total)
    }

    fun getBlockedPackages(context: Context): Set<String> {
        return getPrefs(context).getStringSet(KEY_BLOCKED_PACKAGES, null) ?: emptySet()
    }

    fun setBlockedPackages(context: Context, packages: Set<String>) {
        getPrefs(context).edit().putStringSet(KEY_BLOCKED_PACKAGES, packages).apply()
    }

    fun addBlockedPackage(context: Context, pkg: String, limitMinutes: Int = 0) {
        val current = getBlockedPackages(context).toMutableSet()
        current.add(pkg)
        setBlockedPackages(context, current)
        setAppDailyLimitMinutes(context, pkg, limitMinutes)
    }

    fun removeBlockedPackage(context: Context, pkg: String) {
        val current = getBlockedPackages(context).toMutableSet()
        current.remove(pkg)
        setBlockedPackages(context, current)
    }

    fun getAppDailyLimitMinutes(context: Context, pkg: String): Int {
        // Default is 0 minutes (Completely blocked during the 60-day challenge)
        return getPrefs(context).getInt(KEY_APP_LIMIT_PREFIX + pkg, 0)
    }

    fun setAppDailyLimitMinutes(context: Context, pkg: String, minutes: Int) {
        getPrefs(context).edit().putInt(KEY_APP_LIMIT_PREFIX + pkg, minutes).apply()
    }

    fun formatLimitText(minutes: Int): String {
        return when (minutes) {
            0 -> "🚫 Blocked (0m)"
            in 1..59 -> "⏱️ ${minutes}m limit"
            60 -> "⏱️ 1 hr limit"
            120 -> "⏱️ 2 hrs limit"
            180 -> "⏱️ 3 hrs limit"
            240 -> "⏱️ 4 hrs limit"
            300 -> "⏱️ 5 hrs limit"
            else -> "⏱️ ${minutes / 60}h ${minutes % 60}m"
        }
    }

    fun getTodayUsageMillis(context: Context, pkg: String): Long {
        try {
            val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager ?: return 0L
            val cal = Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            val startOfDay = cal.timeInMillis
            val endOfDay = System.currentTimeMillis()

            val stats = usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, startOfDay, endOfDay)
            val appStat = stats?.firstOrNull { it.packageName == pkg }
            return appStat?.totalTimeInForeground ?: 0L
        } catch (_: Exception) {
            return 0L
        }
    }

    fun getTodayUsageMinutes(context: Context, pkg: String): Int {
        val millis = getTodayUsageMillis(context, pkg)
        return TimeUnit.MILLISECONDS.toMinutes(millis).toInt()
    }

    /**
     * Checks if the given package should be blocked right now.
     * Returns true if:
     * - Package is in blocked set
     * - AND either daily limit is 0 (Strict Block)
     * - OR today's usage has reached/exceeded the daily limit.
     */
    fun isAppBlocked(context: Context, pkg: String): Boolean {
        if (!isChallengeActive(context)) return false
        val blocked = getBlockedPackages(context)
        if (!blocked.contains(pkg)) return false

        val limitMinutes = getAppDailyLimitMinutes(context, pkg)
        // 0 minutes = Strict mode: completely blocked for the 60-day challenge!
        if (limitMinutes <= 0) {
            return true
        }

        // Custom time limit (e.g. 1m, 5m, 10m, 1h): check today's actual usage
        val usedMinutes = getTodayUsageMinutes(context, pkg)
        return usedMinutes >= limitMinutes
    }

    data class AppInfoItem(
        val packageName: String,
        val appName: String,
        val icon: Drawable?,
        val isSocial: Boolean,
        var isSelected: Boolean,
        var limitMinutes: Int
    )

    fun getInstalledApps(context: Context): List<AppInfoItem> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolveList = pm.queryIntentActivities(intent, 0)
        val myPkg = context.packageName

        val blockedSet = getBlockedPackages(context)
        val isFirstSetup = !isFirstSetupCompleted(context)

        val items = mutableListOf<AppInfoItem>()
        val seen = mutableSetOf<String>()

        for (ri in resolveList) {
            val pkg = ri.activityInfo?.packageName ?: continue
            if (pkg == myPkg || seen.contains(pkg)) continue
            seen.add(pkg)

            val name = try {
                ri.loadLabel(pm).toString()
            } catch (_: Exception) {
                pkg
            }

            val icon = try {
                ri.loadIcon(pm)
            } catch (_: Exception) {
                null
            }

            val isSocial = SOCIAL_PACKAGES.contains(pkg) ||
                    pkg.contains("instagram") ||
                    pkg.contains("tiktok") ||
                    pkg.contains("facebook") ||
                    pkg.contains("snapchat") ||
                    pkg.contains("twitter") ||
                    pkg.contains("youtube") ||
                    pkg.contains("reddit")

            // Default on first setup: All social media are checked with 0m (strictly blocked)
            val isSelected = if (isFirstSetup) {
                isSocial
            } else {
                blockedSet.contains(pkg)
            }

            val limit = getAppDailyLimitMinutes(context, pkg)

            items.add(
                AppInfoItem(
                    packageName = pkg,
                    appName = name,
                    icon = icon,
                    isSocial = isSocial,
                    isSelected = isSelected,
                    limitMinutes = limit
                )
            )
        }

        // Sort: Social media apps first, then alphabetical by app name
        return items.sortedWith(
            compareByDescending<AppInfoItem> { it.isSocial }
                .thenBy { it.appName.lowercase() }
        )
    }

    fun getRandomQuote(): Pair<String, String> {
        val index = Random.nextInt(DETOX_QUOTES.size)
        return DETOX_QUOTES[index]
    }
}
