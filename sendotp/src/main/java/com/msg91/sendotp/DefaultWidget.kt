package com.msg91.sendotp

import android.app.Activity
import com.msg91.sendotp.widget.DefaultWidgetDialog

data class Country(
    val name: String,
    val code: String,
    val dialCode: String,
    val flag: String
) {
    companion object {
        @JvmField
        val INDIA = Country("India", "IN", "+91", "🇮🇳")
    }
}

data class DefaultWidgetOptions(
    val defaultCountry: Country = Country.INDIA,
    val defaultVerificationType: String? = null,
    val theme: String = "light",
    val primaryColor: String? = null,
    val primaryButtonTextColor: String? = null,
    val matchBorderToPrimaryColor: Boolean = true,
    val autoFocus: Boolean = true
)

data class DefaultWidgetResult(
    val success: Boolean,
    val identifier: String? = null,
    val message: String? = null
)

interface DefaultWidgetListener {
    fun onCompletion(result: DefaultWidgetResult)
    fun onClose()
}

/**
 * Ready-to-use OTP verification UI, matching the React Native Default Widget.
 *
 * Existing custom UI methods on [OTPWidget] stay unchanged.
 */
object DefaultWidget {
    @Volatile
    private var currentDialog: DefaultWidgetDialog? = null

    @JvmStatic
    @JvmOverloads
    fun show(
        activity: Activity,
        widgetId: String,
        tokenAuth: String,
        options: DefaultWidgetOptions = DefaultWidgetOptions(),
        listener: DefaultWidgetListener
    ) {
        if (activity.isFinishing) return
        dismiss()
        val dialog = DefaultWidgetDialog(activity, widgetId, tokenAuth, options, listener)
        currentDialog = dialog
        dialog.setOnDismissListener {
            if (currentDialog === dialog) {
                currentDialog = null
            }
        }
        dialog.show()
    }

    @JvmStatic
    fun dismiss() {
        currentDialog?.dismiss()
        currentDialog = null
    }
}
