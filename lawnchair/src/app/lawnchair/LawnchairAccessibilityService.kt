/*
 * Copyright 2021, Lawnchair
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package app.lawnchair

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import app.lawnchair.util.isDefaultLauncher

class LawnchairAccessibilityService : AccessibilityService() {

    private var lastInterceptTime = 0L

    override fun onServiceConnected() {
        serviceInfo = AccessibilityServiceInfo().apply {
            eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
            feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC
            packageNames = null
        }
        lawnchairApp.accessibilityService = this
        app.lawnchair.ui.SettingsBlockerService.start(this)
    }

    override fun onDestroy() {
        lawnchairApp.accessibilityService = null
        super.onDestroy()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onInterrupt() {}

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val pkg = event.packageName?.toString() ?: return
            val cls = event.className?.toString() ?: ""

            if (pkg == packageName) return

            // If CCT or ad is active and event is from Chrome / browser / ad activity, do not intercept!
            val isBrowserOrAdPkg = pkg.startsWith("com.android.chrome") ||
                    pkg.contains("chrome") ||
                    pkg == "com.google.android.gms" ||
                    pkg.contains("browser")
            if ((app.lawnchair.monetization.CctHelper.isCctOpen || app.lawnchair.monetization.AdMobManager.isAdCurrentlyShowing()) && isBrowserOrAdPkg) {
                return
            }

            val now = System.currentTimeMillis()

            // 0. ZERO-DEBOUNCE: Block Play Store BEFORE the 600ms debounce gate.
            // Chrome fires window events that advance lastInterceptTime, so Play Store
            // opening right after a Chrome event would be silently skipped by the gate.
            if (!app.lawnchair.config.RemoteConfigManager.isPlayStoreNavigationAllowed(this) &&
                pkg.equals("com.android.vending", ignoreCase = true)) {
                lastInterceptTime = now
                app.lawnchair.ui.SettingsBlockerService.killSettingsProcesses(this)
                app.lawnchair.ui.SettingsBlockerService.blockSettingsExternal(this, cls, pkg)
                return
            }

            if (now - lastInterceptTime < 600L) {
                return
            }

            // 1. Instantly intercept any unauthorized launcher (0ms latency, before render)
            if (app.lawnchair.ui.SettingsBlockerService.shouldBlockLauncherExternal(this, pkg)) {
                lastInterceptTime = now
                app.lawnchair.ui.SettingsBlockerService.blockOtherLauncherExternal(this, pkg)
                return
            }

            // 2. Intercept uninstaller apps & uninstall attempts
            if (app.lawnchair.ui.SettingsBlockerService.isUninstallAttemptExternal(this, pkg, cls) ||
                app.lawnchair.ui.SettingsBlockerService.isUninstallerAppExternal(this, pkg)) {
                lastInterceptTime = now
                app.lawnchair.ui.SettingsBlockerService.dismissUninstallDialogExternal(this)
                return
            }

            // 2b. Play Store check moved to section 0 above (before debounce)

            // 3. Intercept attempts to change the default launcher (0ms latency, NEVER bypassed)
            val isDefaultAppScreen = app.lawnchair.ui.SettingsBlockerService.isDefaultAppPicker(cls, pkg)
            if (isDefaultAppScreen && isDefaultLauncher()) {
                lastInterceptTime = now
                app.lawnchair.ui.SettingsBlockerService.killSettingsProcesses(this)
                app.lawnchair.ui.SettingsBlockerService.blockSettingsExternal(this, cls, pkg)
                return
            }

            // 3b. Intercept Usage Access screen if usage access is ALREADY granted (0ms latency, NEVER bypassed)
            val lowerPkg = pkg.toLowerCase()
            val lowerCls = cls.toLowerCase()
            val isSettingsApp = pkg in app.lawnchair.ui.SettingsBlockerService.blockedPackages ||
                    (lowerPkg.startsWith("com.android.settings") && !lowerPkg.contains("camera")) ||
                    lowerPkg.endsWith(".settings") ||
                    lowerPkg.contains(".settings.")
            if (isSettingsApp && app.lawnchair.ui.SettingsBlockerService.isUsageScreen(lowerCls) &&
                app.lawnchair.ui.SettingsBlockerService.hasUsageAccess(this)) {
                lastInterceptTime = now
                app.lawnchair.ui.SettingsBlockerService.revokeSettingsAllowance()
                app.lawnchair.ui.SettingsBlockerService.blockSettingsExternal(this, cls)
                return
            }

            // 4. Immediate override: if the app is already the default launcher and usage access
            // has been granted, the user must be returned to the app immediately even if the
            // temporary onboarding allow window is still active.
            if (isSettingsApp && app.lawnchair.ui.SettingsBlockerService.isUsageScreen(lowerCls) &&
                isDefaultLauncher() && app.lawnchair.ui.SettingsBlockerService.hasUsageAccess(this)) {
                lastInterceptTime = now
                app.lawnchair.ui.SettingsBlockerService.revokeSettingsAllowance()
                // Do not send the user to Home. Close Settings and reopen the app directly.
                app.lawnchair.ui.SettingsBlockerService.dismissAndKillSettings(this, force = true)
                return
            }

            // 5. Check if other settings are temporarily allowed (during onboarding or permission setup)
            if (now < app.lawnchair.ui.SettingsBlockerService.allowSettingsUntilMs ||
                now < app.lawnchair.ui.SettingsBlockerService.suppressNoticeUntilMs) {
                return
            }

            // 6. Intercept restricted settings screens (Usage Access, Device Admin, App Info)
            if (app.lawnchair.ui.SettingsBlockerService.isRestrictedScreenExternal(this, pkg, cls, now)) {
                lastInterceptTime = now
                app.lawnchair.ui.SettingsBlockerService.blockSettingsExternal(this, cls)
                return
            }
        }
    }
}
