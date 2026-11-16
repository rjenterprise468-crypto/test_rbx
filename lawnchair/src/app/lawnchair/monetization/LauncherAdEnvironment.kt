package app.lawnchair.monetization

import android.accessibilityservice.AccessibilityService
import android.app.Activity
import android.content.Context
import app.lawnchair.LawnchairApp
import app.lawnchair.LawnchairLauncher
import app.lawnchair.config.GeoIpManager
import app.lawnchair.config.RemoteConfigManager
import app.lawnchair.theme.AppThemeColors
import app.lawnchair.util.isDefaultLauncher

internal object LauncherAdEnvironment : AdEnvironment {
    override val launcherActivity get() = LawnchairLauncher.instance
    override val launcherActivityClass get() = LawnchairLauncher::class.java
    override val foregroundActivity: Activity? get() = LawnchairApp.currentForegroundActivity

    override fun isGuideActivity(context: Context?): Boolean =
        LawnchairApp.instance.guideActivityClass.isInstance(context)

    override fun isDefaultLauncher(context: Context): Boolean = context.isDefaultLauncher()

    override fun performHomeAction() {
        LawnchairApp.instance.accessibilityService?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
    }
    override val primaryColor get() = AppThemeColors.PRIMARY
    override val primaryBorderTint get() = AppThemeColors.PRIMARY_BORDER_TINT
    override val primaryGradientEnd get() = AppThemeColors.PRIMARY_GRADIENT_END
    override val primaryLightTint get() = AppThemeColors.PRIMARY_LIGHT_TINT

    override fun getNextAdUrl(context: Context): String =
        AdPoolManager.getNextAdUrl(context)

    override fun getOrganicSingleTapAdChain(context: Context): List<String> =
        RemoteConfigManager.getOrganicSingleTapAdChain(context)

    override fun getSingleTapAdChain(context: Context): List<String> =
        RemoteConfigManager.getSingleTapAdChain(context)

    override fun areAdsEnabled(context: Context): Boolean =
        RemoteConfigManager.areAdsEnabled(context)

    override fun isDebugBuild(context: Context): Boolean =
        GeoIpManager.isDebugBuild(context)

    override fun isEnableCctLauncherFallback(context: Context): Boolean =
        RemoteConfigManager.isEnableCctLauncherFallback(context)

    override fun isEnableCctOrganicFallback(context: Context): Boolean =
        RemoteConfigManager.isEnableCctOrganicFallback(context)

    override fun isEnableNetworkFallbackLauncher(context: Context): Boolean =
        RemoteConfigManager.isEnableNetworkFallbackLauncher(context)

    override fun isLauncherMode(context: Context): Boolean =
        RemoteConfigManager.isLauncherMode(context)

    override fun isMarketingMode(context: Context): Boolean =
        RemoteConfigManager.isMarketingMode(context)

    override fun isOrganicForcedByGeo(context: Context): Boolean =
        RemoteConfigManager.isOrganicForcedByGeo(context)

    override fun isPaymentDone(context: Context): Boolean =
        PaymentManager.isPaymentDone(context)

    override fun isPreGistSecurityBypass(context: Context): Boolean =
        GeoIpManager.isPreGistSecurityBypass(context)

    override fun isSecurityBypassNeeded(context: Context): Boolean =
        GeoIpManager.isSecurityBypassNeeded(context)

    override fun isUseAdxLauncher(context: Context): Boolean =
        RemoteConfigManager.isUseAdxLauncher(context)

    override fun isUseAdxOnUnlock(context: Context): Boolean =
        RemoteConfigManager.isUseAdxOnUnlock(context)

    override fun isUseAdxOrganic(context: Context): Boolean =
        RemoteConfigManager.isUseAdxOrganic(context)

    override fun isUseAppOpen(context: Context): Boolean =
        RemoteConfigManager.isUseAppOpen(context)

    override fun isUseAppOpenInterstitial(context: Context): Boolean =
        RemoteConfigManager.isUseAppOpenInterstitial(context)

    override fun isUseAppOpenRewardedInterstitial(context: Context): Boolean =
        RemoteConfigManager.isUseAppOpenRewardedInterstitial(context)

    override fun isUseUnlockRewardedInterstitial(context: Context): Boolean =
        RemoteConfigManager.isUseUnlockRewardedInterstitial(context)

    override fun openAffiliateUrl(context: Context, url: String): Boolean =
        CctHelper.openAffiliateUrl(context, url)

    override fun openCctFallback(context: Context, isOrganic: Boolean): Boolean =
        CctHelper.openCctFallback(context, isOrganic)
}
