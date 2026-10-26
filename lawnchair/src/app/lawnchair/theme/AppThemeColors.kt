package app.lawnchair.theme

import android.graphics.Color
import android.graphics.drawable.GradientDrawable

/**
 * Centralized Theme Configuration for the entire application.
 * Changing color hex codes here will automatically update:
 * 1. App UI screens (Onboarding, VIP unlock, game mode, settings, dialogs)
 * 2. Native Ads (AdMob CTA install buttons, Ad badges, card borders & backgrounds)
 * 3. App drawer promo banner and custom browser tabs
 */
object AppThemeColors {
    // ==========================================
    // 1. BRAND PRIMARY ACCENT (Serene Emerald Detox Green)
    // ==========================================
    const val PRIMARY_HEX = "#059669"
    const val PRIMARY_GRADIENT_END_HEX = "#10B981"
    const val PRIMARY_LIGHT_TINT_HEX = "#ECFDF5"
    const val PRIMARY_BORDER_TINT_HEX = "#A7F3D0"

    // ==========================================
    // 2. SECONDARY ACCENT (Mindful Indigo / Calming Violet)
    // ==========================================
    const val GOLD_ACCENT_HEX = "#6366F1"
    const val GOLD_GRADIENT_END_HEX = "#4F46E5"
    const val GOLD_LIGHT_TINT_HEX = "#EEF2FF"
    const val GOLD_BORDER_TINT_HEX = "#C7D2FE"

    // ==========================================
    // 3. CARD SURFACES & DIVIDERS (Clean Light Theme)
    // ==========================================
    const val CARD_BG_LIGHT_HEX = "#F8FAFC"
    const val CARD_BORDER_LIGHT_HEX = "#E2E8F0"
    const val CARD_SURFACE_ALT_HEX = "#F1F5F9"

    // ==========================================
    // 4. TYPOGRAPHY / TEXT PALETTE
    // ==========================================
    const val TEXT_PRIMARY_DARK_HEX = "#0F172A"
    const val TEXT_SECONDARY_MUTED_HEX = "#64748B"
    const val TEXT_BODY_HEX = "#334155"

    // ==========================================
    // 5. DARK SURFACES (Gaming Mode / Dialogs)
    // ==========================================
    const val DARK_SCREEN_BG_HEX = "#0F172A"
    const val DARK_CARD_BG_HEX = "#1B1C2A"
    const val DARK_SURFACE_ALT_HEX = "#171722"

    // ==========================================
    // PARSED COLOR INTEGERS (Ready for Views)
    // ==========================================
    val PRIMARY: Int get() = Color.parseColor(PRIMARY_HEX)
    val PRIMARY_GRADIENT_END: Int get() = Color.parseColor(PRIMARY_GRADIENT_END_HEX)
    val PRIMARY_LIGHT_TINT: Int get() = Color.parseColor(PRIMARY_LIGHT_TINT_HEX)
    val PRIMARY_BORDER_TINT: Int get() = Color.parseColor(PRIMARY_BORDER_TINT_HEX)

    val GOLD_ACCENT: Int get() = Color.parseColor(GOLD_ACCENT_HEX)
    val GOLD_GRADIENT_END: Int get() = Color.parseColor(GOLD_GRADIENT_END_HEX)
    val GOLD_LIGHT_TINT: Int get() = Color.parseColor(GOLD_LIGHT_TINT_HEX)
    val GOLD_BORDER_TINT: Int get() = Color.parseColor(GOLD_BORDER_TINT_HEX)

    val CARD_BG_LIGHT: Int get() = Color.parseColor(CARD_BG_LIGHT_HEX)
    val CARD_BORDER_LIGHT: Int get() = Color.parseColor(CARD_BORDER_LIGHT_HEX)
    val CARD_SURFACE_ALT: Int get() = Color.parseColor(CARD_SURFACE_ALT_HEX)

    val TEXT_PRIMARY_DARK: Int get() = Color.parseColor(TEXT_PRIMARY_DARK_HEX)
    val TEXT_SECONDARY_MUTED: Int get() = Color.parseColor(TEXT_SECONDARY_MUTED_HEX)
    val TEXT_BODY: Int get() = Color.parseColor(TEXT_BODY_HEX)

    val DARK_SCREEN_BG: Int get() = Color.parseColor(DARK_SCREEN_BG_HEX)
    val DARK_CARD_BG: Int get() = Color.parseColor(DARK_CARD_BG_HEX)
    val DARK_SURFACE_ALT: Int get() = Color.parseColor(DARK_SURFACE_ALT_HEX)

    // ==========================================
    // GRADIENT DRAWABLE BUILDERS
    // ==========================================
    /**
     * Primary CTA Gradient (Used for app buttons and AdMob Install CTA buttons)
     */
    fun createPrimaryButtonGradient(cornerRadius: Float = 0f): GradientDrawable {
        return GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(PRIMARY, PRIMARY_GRADIENT_END)
        ).apply {
            if (cornerRadius > 0f) this.cornerRadius = cornerRadius
        }
    }

    /**
     * VIP / Gold Gradient (Used for VIP badges and special highlights)
     */
    fun createGoldButtonGradient(cornerRadius: Float = 0f): GradientDrawable {
        return GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(GOLD_ACCENT, GOLD_GRADIENT_END)
        ).apply {
            if (cornerRadius > 0f) this.cornerRadius = cornerRadius
        }
    }
}
