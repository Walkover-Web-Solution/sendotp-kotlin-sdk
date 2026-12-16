package com.msg91.sendotp.widget

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.View
import com.msg91.sendotp.DefaultWidgetOptions

internal data class WidgetColors(
    val primary: Int,
    val primaryButtonText: Int,
    val textPrimary: Int,
    val textSecondary: Int,
    val textMuted: Int,
    val success: Int,
    val error: Int,
    val errorLight: Int,
    val warning: Int,
    val warningLight: Int,
    val background: Int,
    val backgroundSecondary: Int,
    val backdrop: Int,
    val border: Int,
    val borderFocused: Int,
    val inputBackground: Int,
    val placeholder: Int
)

internal object WidgetTheme {
    fun resolve(context: Context, options: DefaultWidgetOptions): WidgetColors {
        val dark = when (options.theme.lowercase()) {
            "dark" -> true
            "system" -> {
                val night = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
                night == Configuration.UI_MODE_NIGHT_YES
            }
            else -> false
        }
        val primary = parseColor(options.primaryColor, if (dark) 0xFF6366F1.toInt() else 0xFF4F46E5.toInt())
        val buttonText = parseColor(options.primaryButtonTextColor, Color.WHITE)
        val borderFocused = if (options.matchBorderToPrimaryColor) primary else if (dark) 0xFF4B5563.toInt() else 0xFFE5E7EB.toInt()

        return if (dark) {
            WidgetColors(
                primary = primary,
                primaryButtonText = buttonText,
                textPrimary = 0xFFF9FAFB.toInt(),
                textSecondary = 0xFFD1D5DB.toInt(),
                textMuted = 0xFF9CA3AF.toInt(),
                success = 0xFF10B981.toInt(),
                error = 0xFFEF4444.toInt(),
                errorLight = 0xFF7F1D1D.toInt(),
                warning = 0xFFF59E0B.toInt(),
                warningLight = 0xFF78350F.toInt(),
                background = 0xFF060721.toInt(),
                backgroundSecondary = 0xFF374151.toInt(),
                backdrop = 0xCC000000.toInt(),
                border = 0xFF4B5563.toInt(),
                borderFocused = borderFocused,
                inputBackground = 0xFF374151.toInt(),
                placeholder = 0xFF6B7280.toInt()
            )
        } else {
            WidgetColors(
                primary = primary,
                primaryButtonText = buttonText,
                textPrimary = 0xFF1F2937.toInt(),
                textSecondary = 0xFF6B7280.toInt(),
                textMuted = 0xFF9CA3AF.toInt(),
                success = 0xFF10B981.toInt(),
                error = 0xFFEF4444.toInt(),
                errorLight = 0xFFFEE2E2.toInt(),
                warning = 0xFFF59E0B.toInt(),
                warningLight = 0xFFFEF3C7.toInt(),
                background = Color.WHITE,
                backgroundSecondary = 0xFFF3F4F6.toInt(),
                backdrop = 0x99000000.toInt(),
                border = 0xFFE5E7EB.toInt(),
                borderFocused = borderFocused,
                inputBackground = Color.WHITE,
                placeholder = 0xFF9CA3AF.toInt()
            )
        }
    }

    fun parseColor(value: String?, fallback: Int): Int {
        if (value.isNullOrBlank()) return fallback
        return try {
            Color.parseColor(value)
        } catch (_: Exception) {
            fallback
        }
    }

    fun rounded(color: Int, radiusPx: Float, strokeColor: Int? = null, strokePx: Int = 0): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(color)
            cornerRadius = radiusPx
            if (strokeColor != null && strokePx > 0) {
                setStroke(strokePx, strokeColor)
            }
        }
    }

    fun dp(view: View, value: Int): Int {
        return (value * view.resources.displayMetrics.density).toInt()
    }
}
