package com.msg91.sendotp.widget

import com.msg91.sendotp.Country
import org.json.JSONArray
import org.json.JSONObject

internal object WidgetConfigParser {
    fun parseProcessResponse(raw: String): Pair<WidgetConfig?, String?> {
        val json = try {
            JSONObject(raw)
        } catch (_: Exception) {
            return null to "Failed to load widget configuration"
        }

        if (json.optString("type").equals("error", ignoreCase = true)) {
            return null to json.optString("message", "Failed to load widget configuration")
        }

        val status = json.optString("status")
        val data = json.optJSONObject("data")
        if (!status.equals("success", ignoreCase = true) || data == null) {
            val message = json.optString("message")
            return null to message.ifBlank { "Failed to load widget configuration" }
        }

        return parseConfig(data) to null
    }

    fun parseConfig(data: JSONObject): WidgetConfig {
        val processType = data.optJSONObject("processType")?.optString("value").orEmpty()
        val enableMobile = processType == "1" || processType == "2" || processType.isBlank()
        val enableEmail = processType == "1" || processType == "3"
        val defaultType = if (!enableMobile && enableEmail) "email" else "mobile"

        val mobileRetry = mutableListOf<RetryChannel>()
        val emailRetry = mutableListOf<RetryChannel>()
        val processes = data.optJSONArray("processes") ?: JSONArray()
        for (i in 0 until processes.length()) {
            val process = processes.optJSONObject(i) ?: continue
            val processVia = process.optJSONObject("processVia")?.optString("value")
            if (processVia != "5") continue
            val channelObj = process.optJSONObject("channel") ?: continue
            val channelValue = channelObj.optString("value")
            val channel = RetryChannel(
                channelCode = channelValue.toIntOrNull() ?: 0,
                channelName = channelObj.optString("name"),
                processId = process.optString("processId")
            )
            if (channelValue == "11" || channelValue == "4" || channelValue == "12") {
                mobileRetry.add(channel)
            }
            if (channelValue == "3") {
                emailRetry.add(channel)
            }
        }

        val defaultCountryJson = data.optJSONObject("defaultCountry")
        val defaultCountry = if (defaultCountryJson != null) {
            val iso2 = defaultCountryJson.optString("iso2").uppercase()
            val dial = defaultCountryJson.optString("dialCode")
            Country(
                name = defaultCountryJson.optString("name"),
                code = iso2,
                dialCode = if (dial.startsWith("+")) dial else "+$dial",
                flag = iso2ToFlag(iso2)
            )
        } else {
            null
        }

        val oneTap = data.optJSONObject("oneTapVerification")
        val oneTapEnabled = oneTap?.optBoolean("isEnabled") == true
        val truecaller = when (val value = data.opt("truecaller")) {
            is Number -> value.toInt()
            is String -> value.toIntOrNull() ?: 0
            else -> 0
        }

        return WidgetConfig(
            widgetId = data.optString("widgetId").ifBlank { data.optString("widget_id") },
            isEnabled = data.optJSONObject("status")?.optString("value") != "0",
            isMobileIntegrationEnabled = data.optInt("mobileIntegration", 1) == 1,
            isMagicLink = data.optString("verificationType") == "2",
            otpLength = data.optInt("otpLength", 4).coerceAtLeast(1),
            retryTime = data.optInt("retryTime", 30).coerceAtLeast(1),
            enableMobile = enableMobile,
            enableEmail = enableEmail,
            defaultVerificationType = defaultType,
            mobileRetryChannels = mobileRetry,
            emailRetryChannels = emailRetry,
            defaultCountry = defaultCountry,
            oneTapEnabled = oneTapEnabled,
            truecaller = truecaller
        )
    }

    fun isApiSuccess(json: JSONObject): Boolean {
        return json.optString("type").equals("success", ignoreCase = true)
    }

    fun apiMessage(json: JSONObject, fallback: String): String {
        return json.optString("message").ifBlank { fallback }
    }

    fun isInvisibleVerified(json: JSONObject): Boolean {
        if (json.optBoolean("invisibleVerified", false)) return true
        if (json.optString("invisibleVerified").equals("true", ignoreCase = true)) return true
        return json.optString("access-token").isNotBlank()
    }

    fun accessToken(json: JSONObject): String {
        return json.optString("access-token").ifBlank { json.optString("message") }
    }

    fun iso2ToFlag(iso2: String): String {
        if (iso2.length != 2) return ""
        val offset = 127397
        return iso2.uppercase().map { char ->
            String(Character.toChars(char.code + offset))
        }.joinToString("")
    }
}
