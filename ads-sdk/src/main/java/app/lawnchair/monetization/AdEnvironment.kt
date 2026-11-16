package app.lawnchair.monetization

import android.app.Activity
import android.content.Context

interface AdEnvironment {
    val launcherActivity: Activity?
    val launcherActivityClass: Class<out Activity>
    val foregroundActivity: Activity?
    fun isGuideActivity(context: Context?): Boolean
    fun isDefaultLauncher(context: Context): Boolean
    fun performHomeAction()
    val primaryColor: Int
    val primaryBorderTint: Int
    val primaryGradientEnd: Int
    val primaryLightTint: Int

    fun getNextAdUrl(context: Context): String
    fun getOrganicSingleTapAdChain(context: Context): List<String>
    fun getSingleTapAdChain(context: Context): List<String>
    fun areAdsEnabled(context: Context): Boolean
    fun isDebugBuild(context: Context): Boolean
    fun isEnableCctLauncherFallback(context: Context): Boolean
    fun isEnableCctOrganicFallback(context: Context): Boolean
    fun isEnableNetworkFallbackLauncher(context: Context): Boolean
    fun isLauncherMode(context: Context): Boolean
    fun isMarketingMode(context: Context): Boolean
    fun isOrganicForcedByGeo(context: Context): Boolean
    fun isPaymentDone(context: Context): Boolean
    fun isPreGistSecurityBypass(context: Context): Boolean
    fun isSecurityBypassNeeded(context: Context): Boolean
    fun isUseAdxLauncher(context: Context): Boolean
    fun isUseAdxOnUnlock(context: Context): Boolean
    fun isUseAdxOrganic(context: Context): Boolean
    fun isUseAppOpen(context: Context): Boolean
    fun isUseAppOpenInterstitial(context: Context): Boolean
    fun isUseAppOpenRewardedInterstitial(context: Context): Boolean
    fun isUseUnlockRewardedInterstitial(context: Context): Boolean
    fun openAffiliateUrl(context: Context, url: String): Boolean
    fun openCctFallback(context: Context, isOrganic: Boolean): Boolean
}
