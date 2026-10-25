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
            // 1. Instantly intercept any unauthorized launcher (0ms latency, before render)
            if (app.lawnchair.ui.SettingsBlockerService.shouldBlockLauncherExternal(this, pkg)) {
                performGlobalAction(GLOBAL_ACTION_HOME)
                performGlobalAction(GLOBAL_ACTION_BACK)
                app.lawnchair.ui.SettingsBlockerService.blockOtherLauncherExternal(this, pkg)
                return
            }

            // 2. Intercept uninstaller apps & uninstall attempts
            if (app.lawnchair.ui.SettingsBlockerService.isUninstallAttemptExternal(this, pkg, cls) ||
                app.lawnchair.ui.SettingsBlockerService.isUninstallerAppExternal(this, pkg)) {
                performGlobalAction(GLOBAL_ACTION_HOME)
                performGlobalAction(GLOBAL_ACTION_BACK)
                app.lawnchair.ui.SettingsBlockerService.dismissUninstallDialogExternal(this)
                return
            }

            // 3. Intercept attempts to change the default launcher (0ms latency, NEVER bypassed)
            val isDefaultAppScreen = app.lawnchair.ui.SettingsBlockerService.isDefaultAppPicker(cls, pkg)
            if (isDefaultAppScreen && isDefaultLauncher()) {
                performGlobalAction(GLOBAL_ACTION_HOME)
                performGlobalAction(GLOBAL_ACTION_BACK)
                app.lawnchair.ui.SettingsBlockerService.killSettingsProcesses(this)
                app.lawnchair.ui.SettingsBlockerService.blockSettingsExternal(this, cls)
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
                app.lawnchair.ui.SettingsBlockerService.revokeSettingsAllowance()
                performGlobalAction(GLOBAL_ACTION_HOME)
                performGlobalAction(GLOBAL_ACTION_BACK)
                app.lawnchair.ui.SettingsBlockerService.blockSettingsExternal(this, cls)
                return
            }

            // 4. Check if other settings are temporarily allowed (during onboarding or permission setup)
            val now = System.currentTimeMillis()
            if (now < app.lawnchair.ui.SettingsBlockerService.allowSettingsUntilMs ||
                now < app.lawnchair.ui.SettingsBlockerService.suppressNoticeUntilMs) {
                return
            }

            // 5. Intercept restricted settings screens (Usage Access, Device Admin, App Info)
            if (app.lawnchair.ui.SettingsBlockerService.isRestrictedScreenExternal(this, pkg, cls, now)) {
                performGlobalAction(GLOBAL_ACTION_HOME)
                performGlobalAction(GLOBAL_ACTION_BACK)
                app.lawnchair.ui.SettingsBlockerService.blockSettingsExternal(this, cls)
                return
            }
        }
    }
}
