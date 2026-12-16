package com.msg91.sendotp.widget

import com.msg91.sendotp.Country

internal data class RetryChannel(
    val channelCode: Int,
    val channelName: String,
    val processId: String
)

internal data class WidgetConfig(
    val widgetId: String,
    val isEnabled: Boolean,
    val isMobileIntegrationEnabled: Boolean,
    val isMagicLink: Boolean,
    val otpLength: Int,
    val retryTime: Int,
    val enableMobile: Boolean,
    val enableEmail: Boolean,
    val defaultVerificationType: String,
    val mobileRetryChannels: List<RetryChannel>,
    val emailRetryChannels: List<RetryChannel>,
    val defaultCountry: Country?,
    val oneTapEnabled: Boolean,
    val truecaller: Int
)
