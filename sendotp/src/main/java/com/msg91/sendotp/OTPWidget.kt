package com.msg91.sendotp

import android.app.Activity
import android.content.Context
import org.json.JSONObject
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

object OTPWidget {

    @JvmStatic
    fun sendOTP(widgetId: String, tokenAuth: String, identifier: String): String {
        return sendOTP(widgetId, tokenAuth, identifier, null)
    }

    @JvmStatic
    fun sendOTP(widgetId: String, tokenAuth: String, identifier: String, reqId: String?): String {
        val attachedReqId = reqId?.takeIf { it.isNotBlank() } ?: TruecallerClient.pendingReqId()

        val payload = JSONObject().apply {
            put("widgetId", widgetId)
            put("tokenAuth", tokenAuth)
            put("identifier", identifier)
            if (!attachedReqId.isNullOrBlank()) {
                put("reqId", attachedReqId)
            }
        }

        val response = NetworkUtils.post(ApiUrls.sendOTP, payload.toString())
        TruecallerClient.onSendOtpResult(response, attachedReqId)
        return response
    }

    @JvmStatic
    fun verifyOTP(widgetId: String, tokenAuth: String, reqId: String, otp: String): String {

        val payload = JSONObject().apply {
            put("widgetId", widgetId)
            put("tokenAuth", tokenAuth)
            put("otp", otp)
            put("reqId", reqId)
        }

        return NetworkUtils.post(ApiUrls.verifyOTP, payload.toString())
    }

    @JvmStatic
    fun retryOTP(widgetId: String, tokenAuth: String, reqId: String, retryChannel: Number? = null): String {

        val payload = JSONObject().apply {
            put("widgetId", widgetId)
            put("tokenAuth", tokenAuth)
            put("reqId", reqId)
            retryChannel?.let {
                put("retryChannel", it)
            }
        }

        return NetworkUtils.post(ApiUrls.retryOTP, payload.toString())
    }

    @JvmStatic
    fun getWidgetProcess(widgetId: String, tokenAuth: String): String {

        val url = ApiUrls.getWidgetProcess
            .replace(":widgetId", URLEncoder.encode(widgetId, StandardCharsets.UTF_8.name()))
            .replace(":tokenAuth", URLEncoder.encode(tokenAuth, StandardCharsets.UTF_8.name()))

        return NetworkUtils.get(url)
    }

    @JvmStatic
    fun isTruecallerInstalled(context: Context): Boolean {
        return TruecallerClient.isInstalled(context)
    }

    @JvmStatic
    @JvmOverloads
    fun canUseTruecaller(
        context: Context,
        widgetId: String,
        tokenAuth: String,
        skipConfigCheck: Boolean = false
    ): String {
        return TruecallerClient.canUse(context, widgetId, tokenAuth, skipConfigCheck).toString()
    }

    @JvmStatic
    fun getTruecallerSession(widgetId: String, tokenAuth: String): String {
        val url = ApiUrls.truecallerSession
            .replace(":widgetId", URLEncoder.encode(widgetId, StandardCharsets.UTF_8.name()))
        val response = NetworkUtils.get(
            url,
            mapOf(
                "Content-Type" to "application/json",
                "tokenAuth" to tokenAuth
            )
        )
        try {
            val json = JSONObject(response)
            if (json.optString("type").equals("success", true)) {
                TruecallerClient.rememberReqId(json.optString("message"))
            }
        } catch (_: Exception) {
        }
        return response
    }

    /**
     * Advanced Truecaller helper. Stores the session reqId for OTP fallback.
     */
    @JvmStatic
    fun startTruecallerSession(widgetId: String, tokenAuth: String): String {
        return TruecallerClient.startSession(widgetId, tokenAuth).toString()
    }

    /**
     * Open the Truecaller app with a session redirection URL.
     */
    @JvmStatic
    fun openTruecaller(activity: Activity, redirectionUrl: String): Boolean {
        return TruecallerClient.openTruecaller(activity, redirectionUrl)
    }

    @JvmStatic
    fun getTruecallerStatus(reqId: String, tokenAuth: String): String {
        val requestId = reqId.ifBlank { TruecallerClient.pendingReqId().orEmpty() }
        if (requestId.isBlank()) {
            return JSONObject().apply {
                put("type", "error")
                put("message", "Missing Truecaller session id. Start Truecaller first.")
            }.toString()
        }
        val url = ApiUrls.truecallerStatus
            .replace(":reqId", URLEncoder.encode(requestId, StandardCharsets.UTF_8.name()))
        val response = NetworkUtils.get(
            url,
            mapOf(
                "Content-Type" to "application/json",
                "tokenAuth" to tokenAuth
            )
        )
        if (TruecallerClient.parseStatus(response).optBoolean("isVerified")) {
            TruecallerClient.clearPendingReqId()
        }
        return response
    }

    /**
     * Poll Truecaller status until verified, failed, cancelled, or timeout.
     * Call off the main thread.
     */
    @JvmStatic
    @JvmOverloads
    fun waitForTruecallerVerification(
        tokenAuth: String,
        reqId: String? = null,
        timeoutMs: Long = TruecallerClient.DEFAULT_TIMEOUT_MS,
        pollIntervalMs: Long = TruecallerClient.DEFAULT_POLL_INTERVAL_MS
    ): String {
        return TruecallerClient.waitForVerification(reqId, tokenAuth, timeoutMs, pollIntervalMs).toString()
    }

    /**
     * One-call Truecaller flow for custom UI.
     * Call off the main thread. If status is not verified, continue with OTP.
     * On fallback, the Truecaller reqId is kept and attached to the next sendOTP().
     */
    @JvmStatic
    @JvmOverloads
    fun verifyWithTruecaller(
        activity: Activity,
        widgetId: String,
        tokenAuth: String,
        timeoutMs: Long = TruecallerClient.DEFAULT_TIMEOUT_MS,
        pollIntervalMs: Long = TruecallerClient.DEFAULT_POLL_INTERVAL_MS,
        skipConfigCheck: Boolean = false
    ): String {
        return TruecallerClient.verify(
            activity,
            widgetId,
            tokenAuth,
            timeoutMs,
            pollIntervalMs,
            skipConfigCheck = skipConfigCheck
        ).toString()
    }

    /**
     * Stop an in-progress verifyWithTruecaller / waitForTruecallerVerification wait.
     */
    @JvmStatic
    fun cancelTruecallerVerification(): String {
        TruecallerClient.cancelWait()
        return JSONObject().apply {
            put("success", true)
            put("message", "Truecaller wait cancel requested")
        }.toString()
    }

    /**
     * Pending Truecaller reqId used for OTP fallback, or empty if none.
     */
    @JvmStatic
    fun getPendingTruecallerReqId(): String {
        return TruecallerClient.pendingReqId().orEmpty()
    }

    /**
     * Clear the stored Truecaller session id.
     * Call when the custom screen closes without sending OTP.
     */
    @JvmStatic
    fun clearTruecallerSession(): String {
        TruecallerClient.clearPendingReqId()
        return JSONObject().apply {
            put("success", true)
            put("message", "Truecaller session cleared")
        }.toString()
    }

    /**
     * Check One Tap verification status for a sendOTP request id.
     * Success + verified=true means the user completed One Tap; message is the access token.
     */
    @JvmStatic
    fun checkOneTapAuthenticated(requestId: String, tokenAuth: String): String {
        val payload = JSONObject().apply {
            put("requestId", requestId)
            put("tokenAuth", tokenAuth)
        }
        return NetworkUtils.post(ApiUrls.isOneTapAuthenticated, payload.toString())
    }
}