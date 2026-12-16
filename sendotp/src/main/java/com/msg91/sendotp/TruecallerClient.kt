package com.msg91.sendotp

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

internal object TruecallerClient {
    private const val TRUECALLER_PACKAGE = "com.truecaller"
    const val DEFAULT_TIMEOUT_MS = 9_000L
    const val DEFAULT_POLL_INTERVAL_MS = 700L

    private val pendingReqId = AtomicReference<String?>(null)
    private val inProgress = AtomicBoolean(false)
    private val cancelRequested = AtomicBoolean(false)

    fun pendingReqId(): String? = pendingReqId.get()

    fun rememberReqId(reqId: String?) {
        if (!reqId.isNullOrBlank()) {
            pendingReqId.set(reqId)
        }
    }

    fun clearPendingReqId() {
        pendingReqId.set(null)
    }

    fun cancelWait() {
        cancelRequested.set(true)
    }

    fun onSendOtpResult(raw: String, attachedReqId: String?) {
        if (attachedReqId.isNullOrBlank() || attachedReqId != pendingReqId.get()) return
        val json = parseJson(raw) ?: return
        val success = json.optString("type").equals("success", true) ||
            json.optString("status").equals("success", true)
        if (success) {
            clearPendingReqId()
        }
    }

    fun isInstalled(context: Context): Boolean {
        return try {
            context.packageManager.getLaunchIntentForPackage(TRUECALLER_PACKAGE) != null
        } catch (_: Exception) {
            false
        }
    }

    fun canUse(
        context: Context,
        widgetId: String,
        tokenAuth: String,
        skipConfigCheck: Boolean = false
    ): JSONObject {
        if (!isInstalled(context)) {
            return availability(false, "not_installed", "Truecaller app is not installed on this device.")
        }
        if (skipConfigCheck) {
            return availability(true, null, "Truecaller is ready to use.")
        }
        return try {
            val process = JSONObject(OTPWidget.getWidgetProcess(widgetId, tokenAuth))
            val flag = readTruecallerFlag(process)
            if (flag != 1) {
                availability(false, "disabled_in_widget", "Truecaller is turned off for this widget in the MSG91 panel.")
            } else {
                availability(true, null, "Truecaller is ready to use.")
            }
        } catch (e: Exception) {
            availability(false, "unknown", e.message ?: "Could not read widget settings. Please try again.")
        }
    }

    fun startSession(widgetId: String, tokenAuth: String): JSONObject {
        val raw = try {
            OTPWidget.getTruecallerSession(widgetId, tokenAuth)
        } catch (e: Exception) {
            return JSONObject().apply {
                put("success", false)
                put("message", e.message ?: "Failed to start Truecaller session")
            }
        }
        val data = parseJson(raw)
        val reqId = data?.optString("message").orEmpty()
        val redirectionUrl = normalizeUrl(data?.optString("redirection_url").orEmpty())
        if (data?.optString("type") == "success" && reqId.isNotBlank() && redirectionUrl.isNotBlank()) {
            rememberReqId(reqId)
            return JSONObject().apply {
                put("success", true)
                put("message", "Truecaller session created")
                put("data", JSONObject().apply {
                    put("reqId", reqId)
                    put("redirectionUrl", redirectionUrl)
                })
                put("raw", data)
            }
        }
        return JSONObject().apply {
            put("success", false)
            put(
                "message",
                if (data?.optString("type") == "error") {
                    data.optString("message").ifBlank { "Failed to start Truecaller session" }
                } else {
                    "Failed to start Truecaller session"
                }
            )
            if (data != null) put("raw", data)
        }
    }

    fun openTruecaller(activity: Activity, redirectionUrl: String): Boolean {
        return openApp(activity, normalizeUrl(redirectionUrl))
    }

    fun waitForVerification(
        reqId: String?,
        tokenAuth: String,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        pollIntervalMs: Long = DEFAULT_POLL_INTERVAL_MS,
        shouldContinue: () -> Boolean = { true }
    ): JSONObject {
        val requestId = reqId?.takeIf { it.isNotBlank() } ?: pendingReqId.get()
        if (requestId.isNullOrBlank()) {
            return JSONObject().apply {
                put("success", false)
                put("isVerified", false)
                put("isPending", false)
                put("isFailed", false)
                put("message", "Missing Truecaller session id. Start Truecaller first.")
            }
        }
        cancelRequested.set(false)
        val result = pollUntilDone(requestId, tokenAuth, timeoutMs, pollIntervalMs, shouldContinue)
        if (result.optBoolean("isVerified")) {
            clearPendingReqId()
        }
        return result
    }

    fun verify(
        activity: Activity,
        widgetId: String,
        tokenAuth: String,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        pollIntervalMs: Long = DEFAULT_POLL_INTERVAL_MS,
        shouldContinue: () -> Boolean = { true },
        skipConfigCheck: Boolean = false
    ): JSONObject {
        if (!inProgress.compareAndSet(false, true)) {
            return result(
                success = false,
                status = "unavailable",
                message = "Truecaller verification is already running."
            )
        }
        cancelRequested.set(false)
        try {
            val availability = canUse(activity, widgetId, tokenAuth, skipConfigCheck)
            if (!availability.optBoolean("available")) {
                return result(
                    success = false,
                    status = "unavailable",
                    message = availability.optString("message")
                )
            }

            val session = startSession(widgetId, tokenAuth)
            val sessionData = session.optJSONObject("data")
            val reqId = sessionData?.optString("reqId").orEmpty()
            val redirectionUrl = sessionData?.optString("redirectionUrl").orEmpty()
            if (!session.optBoolean("success") || reqId.isBlank() || redirectionUrl.isBlank()) {
                return result(
                    false,
                    "fallback_to_otp",
                    session.optString("message").ifBlank { "Could not start Truecaller. Please use OTP." }
                )
            }

            if (!openApp(activity, redirectionUrl)) {
                rememberReqId(reqId)
                return result(
                    success = false,
                    status = "fallback_to_otp",
                    message = "Could not open Truecaller app. Please use OTP.",
                    reqId = reqId
                )
            }

            val poll = pollUntilDone(reqId, tokenAuth, timeoutMs, pollIntervalMs, shouldContinue)
            if (poll.optBoolean("isVerified")) {
                clearPendingReqId()
                return result(
                    success = true,
                    status = "verified",
                    message = poll.optString("accessToken").ifBlank { poll.optString("message") },
                    accessToken = poll.optString("accessToken"),
                    identifier = poll.optString("identifier").ifBlank { null },
                    reqId = reqId
                )
            }
            rememberReqId(reqId)
            if (poll.optBoolean("cancelled")) {
                return result(false, "cancelled", poll.optString("message"), reqId = reqId)
            }
            if (poll.optBoolean("isFailed")) {
                return result(
                    success = false,
                    status = "failed",
                    message = poll.optString("message").ifBlank { "Truecaller verification failed. Please use OTP." },
                    reqId = reqId
                )
            }
            return result(
                success = false,
                status = "fallback_to_otp",
                message = poll.optString("message").ifBlank { "Truecaller took too long. Please use OTP." },
                reqId = reqId
            )
        } finally {
            inProgress.set(false)
            cancelRequested.set(false)
        }
    }

    private fun pollUntilDone(
        reqId: String,
        tokenAuth: String,
        timeoutMs: Long,
        pollIntervalMs: Long,
        shouldContinue: () -> Boolean
    ): JSONObject {
        val startedAt = System.currentTimeMillis()
        while (System.currentTimeMillis() - startedAt < timeoutMs) {
            if (cancelRequested.get() || !shouldContinue()) {
                return JSONObject().apply {
                    put("success", false)
                    put("isVerified", false)
                    put("isPending", false)
                    put("isFailed", false)
                    put("cancelled", true)
                    put("message", "Truecaller wait was cancelled")
                }
            }
            val status = checkStatus(reqId, tokenAuth)
            if (status.optBoolean("isVerified") || status.optBoolean("isFailed")) {
                return status
            }
            val remaining = timeoutMs - (System.currentTimeMillis() - startedAt)
            if (remaining <= 0) break
            try {
                Thread.sleep(minOf(pollIntervalMs, remaining))
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return JSONObject().apply {
                    put("success", false)
                    put("isVerified", false)
                    put("isPending", false)
                    put("isFailed", false)
                    put("cancelled", true)
                    put("message", "Truecaller wait was cancelled")
                }
            }
        }
        return JSONObject().apply {
            put("success", false)
            put("isVerified", false)
            put("isPending", false)
            put("isFailed", false)
            put("timedOut", true)
            put("message", "Truecaller verification timed out")
        }
    }

    fun checkStatus(reqId: String, tokenAuth: String): JSONObject {
        val raw = try {
            OTPWidget.getTruecallerStatus(reqId, tokenAuth)
        } catch (e: Exception) {
            return JSONObject().apply {
                put("success", false)
                put("isVerified", false)
                put("isPending", true)
                put("isFailed", false)
                put("message", e.message ?: "Truecaller status check failed")
            }
        }
        return parseStatus(raw)
    }

    fun parseStatus(raw: String): JSONObject {
        val data = parseJson(raw) ?: JSONObject()
        val status = data.optString("status").lowercase()
        val verified = status == "verified" ||
            (data.optString("type") == "success" && (status == "success" || data.optBoolean("verified")))
        if (verified) {
            val accessToken = data.optString("access-token")
                .ifBlank { data.optString("accessToken") }
                .ifBlank { data.optString("message") }
            return JSONObject().apply {
                put("success", true)
                put("isVerified", true)
                put("isPending", false)
                put("isFailed", false)
                put("accessToken", accessToken)
                put("identifier", data.optString("identifier"))
                put("message", accessToken.ifBlank { "Truecaller verified" })
                put("raw", data)
            }
        }
        if (status == "failed" || data.optString("type") == "error") {
            return JSONObject().apply {
                put("success", false)
                put("isVerified", false)
                put("isPending", false)
                put("isFailed", true)
                put("message", data.optString("message").ifBlank { "Truecaller verification failed" })
                put("raw", data)
            }
        }
        return JSONObject().apply {
            put("success", true)
            put("isVerified", false)
            put("isPending", true)
            put("isFailed", false)
            put("message", data.optString("message").ifBlank { "Verification ${status.ifBlank { "pending" }}" })
            put("raw", data)
        }
    }

    fun normalizeUrl(url: String): String = url.replace("&amp;", "&").trim()

    private fun openApp(activity: Activity, redirectionUrl: String): Boolean {
        val latch = CountDownLatch(1)
        var opened = false
        activity.runOnUiThread {
            try {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(redirectionUrl))
                activity.startActivity(intent)
                opened = true
            } catch (_: Exception) {
                opened = false
            } finally {
                latch.countDown()
            }
        }
        return try {
            latch.await(5, TimeUnit.SECONDS) && opened
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
    }

    private fun readTruecallerFlag(process: JSONObject): Int {
        val data = process.optJSONObject("data") ?: process
        return when (val value = data.opt("truecaller")) {
            is Number -> value.toInt()
            is String -> value.toIntOrNull() ?: 0
            else -> 0
        }
    }

    private fun availability(available: Boolean, reason: String?, message: String): JSONObject {
        return JSONObject().apply {
            put("available", available)
            if (reason != null) put("reason", reason)
            put("message", message)
        }
    }

    private fun result(
        success: Boolean,
        status: String,
        message: String,
        accessToken: String? = null,
        identifier: String? = null,
        reqId: String? = null
    ): JSONObject {
        return JSONObject().apply {
            put("success", success)
            put("status", status)
            put("message", message)
            if (!accessToken.isNullOrBlank()) put("accessToken", accessToken)
            if (!identifier.isNullOrBlank()) put("identifier", identifier)
            if (!reqId.isNullOrBlank()) put("reqId", reqId)
        }
    }

    private fun parseJson(raw: String): JSONObject? {
        return try {
            JSONObject(raw)
        } catch (_: Exception) {
            null
        }
    }
}
