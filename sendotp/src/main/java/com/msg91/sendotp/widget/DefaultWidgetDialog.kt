package com.msg91.sendotp.widget

import android.app.Activity
import android.app.Dialog
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.text.InputFilter
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import com.msg91.sendotp.Country
import com.msg91.sendotp.DefaultWidgetListener
import com.msg91.sendotp.DefaultWidgetOptions
import com.msg91.sendotp.DefaultWidgetResult
import com.msg91.sendotp.OTPWidget
import com.msg91.sendotp.TruecallerClient
import org.json.JSONObject
import java.util.concurrent.Executors

internal class DefaultWidgetDialog(
    private val activity: Activity,
    private val widgetId: String,
    private val tokenAuth: String,
    private val options: DefaultWidgetOptions,
    private val listener: DefaultWidgetListener
) : Dialog(activity) {

    private enum class Step { LOADING, ERROR, WEB_ONLY, MOBILE, EMAIL, OTP, MAGIC_LINK }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()
    private val colors = WidgetTheme.resolve(activity, options)

    private lateinit var root: FrameLayout
    private lateinit var card: LinearLayout
    private lateinit var content: LinearLayout

    private var step = Step.LOADING
    private var config: WidgetConfig? = null
    private var configError: String = "Failed to load widget configuration"
    private var verificationType = "mobile"
    private var selectedCountry = options.defaultCountry
    private var mobile = ""
    private var email = ""
    private var otp = ""
    private var reqId = ""
    private var truecallerReqId = ""
    private var loadingMessage = "Loading..."
    private var message = ""
    private var messageIsError = false
    private var busy = false
    private var resending = false
    private var resendSeconds = 0
    private var completed = false
    private var closedNotified = false
    private var timerView: TextView? = null
    private var oneTapPolling = false

    private val timerTick = object : Runnable {
        override fun run() {
            if (resendSeconds <= 0) return
            resendSeconds -= 1
            if (resendSeconds <= 0) {
                if (step == Step.OTP || step == Step.MAGIC_LINK) {
                    render()
                }
                return
            }
            timerView?.text = "Resend in ${resendSeconds}s"
            mainHandler.postDelayed(this, 1000)
        }
    }

    override fun show() {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        super.show()
        window?.apply {
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setBackgroundDrawableResource(android.R.color.transparent)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        setCancelable(true)
        setCanceledOnTouchOutside(false)
        buildChrome()
        setContentView(root)
        setOnCancelListener { notifyClose() }
        loadConfig()
    }

    override fun dismiss() {
        stopOneTapPolling()
        mainHandler.removeCallbacksAndMessages(null)
        executor.shutdownNow()
        hideKeyboard()
        super.dismiss()
        notifyClose()
    }

    private fun notifyClose() {
        if (closedNotified) return
        closedNotified = true
        if (!completed) {
            listener.onClose()
        }
    }

    private fun buildChrome() {
        root = FrameLayout(activity).apply {
            setBackgroundColor(colors.backdrop)
            setOnClickListener { hideKeyboard() }
        }
        val scroll = ScrollView(activity).apply {
            isFillViewport = true
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        val center = FrameLayout(activity).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            setPadding(dp(20), dp(32), dp(20), dp(32))
        }
        card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = WidgetTheme.rounded(colors.background, dp(24).toFloat())
            elevation = dp(12).toFloat()
            setPadding(dp(24), dp(28), dp(24), dp(20))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.CENTER
            }
            setOnClickListener { /* keep clicks inside card */ }
        }
        val close = TextView(activity).apply {
            text = "✕"
            gravity = Gravity.CENTER
            setTextColor(colors.textSecondary)
            textSize = 16f
            background = WidgetTheme.rounded(colors.backgroundSecondary, dp(16).toFloat())
            layoutParams = LinearLayout.LayoutParams(dp(32), dp(32)).apply {
                gravity = Gravity.END
            }
            setOnClickListener { dismiss() }
        }
        content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        card.addView(close)
        card.addView(content)
        center.addView(card)
        scroll.addView(center)
        root.addView(scroll)
    }

    private fun loadConfig() {
        step = Step.LOADING
        render()
        executor.execute {
            val result = try {
                WidgetConfigParser.parseProcessResponse(OTPWidget.getWidgetProcess(widgetId, tokenAuth))
            } catch (e: Exception) {
                null to (e.message ?: "Failed to load widget configuration")
            }
            mainHandler.post {
                if (!isShowing) return@post
                val parsed = result.first
                if (parsed == null) {
                    configError = result.second ?: "Failed to load widget configuration"
                    step = Step.ERROR
                    render()
                    return@post
                }
                config = parsed
                if (!parsed.isMobileIntegrationEnabled) {
                    step = Step.WEB_ONLY
                    render()
                    return@post
                }
                selectedCountry = parsed.defaultCountry
                    ?: CountryStore.findByCode(activity, options.defaultCountry.code)
                    ?: options.defaultCountry
                verificationType = when {
                    !parsed.enableMobile && parsed.enableEmail -> "email"
                    parsed.enableMobile && !parsed.enableEmail -> "mobile"
                    options.defaultVerificationType == "email" && parsed.enableEmail -> "email"
                    else -> parsed.defaultVerificationType
                }
                if (parsed.truecaller == 1 && OTPWidget.isTruecallerInstalled(activity)) {
                    startTruecallerFlow()
                    return@post
                }
                showIdentifierStep()
            }
        }
    }

    private fun startTruecallerFlow() {
        loadingMessage = "Waiting for Truecaller verification..."
        step = Step.LOADING
        render()
        executor.execute {
            val result = TruecallerClient.verify(
                activity = activity,
                widgetId = widgetId,
                tokenAuth = tokenAuth,
                shouldContinue = { isShowing }
            )
            mainHandler.post {
                if (!isShowing) return@post
                if (result.optBoolean("success") && result.optString("status") == "verified") {
                    completeSuccess(
                        result.optString("identifier"),
                        result.optString("accessToken").ifBlank { result.optString("message") }
                    )
                    return@post
                }
                truecallerReqId = result.optString("reqId")
                loadingMessage = "Loading..."
                showIdentifierStep()
            }
        }
    }

    private fun showIdentifierStep() {
        step = if (verificationType == "email") Step.EMAIL else Step.MOBILE
        render()
    }

    private fun render() {
        content.removeAllViews()
        timerView = null
        when (step) {
            Step.LOADING -> renderLoading()
            Step.ERROR -> renderError()
            Step.WEB_ONLY -> renderWebOnly()
            Step.MOBILE -> renderMobile()
            Step.EMAIL -> renderEmail()
            Step.OTP -> renderOtp()
            Step.MAGIC_LINK -> renderMagicLink()
        }
        addFooter()
    }

    private fun renderLoading() {
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(0, dp(24), 0, dp(24))
        }
        box.addView(ProgressBar(activity))
        box.addView(label(loadingMessage, colors.textSecondary, 14f, false).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, 0)
        })
        content.addView(box)
    }

    private fun renderError() {
        content.addView(title("Unable to Load"))
        content.addView(label(configError, colors.textSecondary, 14f, false).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, dp(16))
        })
        content.addView(primaryButton("Try Again", false) { loadConfig() })
        content.addView(secondaryButton("Close") { dismiss() })
    }

    private fun renderWebOnly() {
        content.addView(title("Web Only"))
        content.addView(
            label(
                "This widget is configured for web only. Mobile integration is not enabled.",
                colors.textSecondary,
                14f,
                false
            ).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(8), 0, dp(16))
            }
        )
        content.addView(secondaryButton("Close") { dismiss() })
    }

    private fun renderMobile() {
        val cfg = config ?: return
        content.addView(title(if (cfg.isMagicLink) "Magic Link Verification" else "OTP Verification"))
        if (cfg.enableMobile && cfg.enableEmail) {
            content.addView(typeSelector())
        }
        content.addView(
            label(
                if (!cfg.isEnabled) "Widget is currently disabled" else "Please enter your Valid Mobile Number",
                if (!cfg.isEnabled) colors.error else colors.textSecondary,
                14f,
                false
            ).apply {
                gravity = Gravity.CENTER
                setPadding(0, 0, 0, dp(16))
            }
        )
        content.addView(mobileInput())
        val status = mobileStatus()
        if (status != null) {
            content.addView(status)
        }
        val buttonTitle = when {
            !cfg.isEnabled -> "Widget Disabled"
            cfg.isMagicLink -> "Send Magic Link"
            else -> "Send OTP"
        }
        content.addView(primaryButton(buttonTitle, busy, !cfg.isEnabled) { sendOtp() })
    }

    private fun renderEmail() {
        val cfg = config ?: return
        content.addView(title(if (cfg.isMagicLink) "Magic Link Verification" else "OTP Verification"))
        if (cfg.enableMobile && cfg.enableEmail) {
            content.addView(typeSelector())
        }
        content.addView(
            label(
                if (!cfg.isEnabled) "Widget is currently disabled" else "Please enter your registered email id",
                if (!cfg.isEnabled) colors.error else colors.textSecondary,
                14f,
                false
            ).apply {
                gravity = Gravity.CENTER
                setPadding(0, 0, 0, dp(16))
            }
        )
        content.addView(emailInput())
        val status = emailStatus()
        if (status != null) {
            content.addView(status)
        }
        val buttonTitle = when {
            !cfg.isEnabled -> "Widget Disabled"
            cfg.isMagicLink -> "Send Magic Link"
            else -> "Send OTP"
        }
        content.addView(primaryButton(buttonTitle, busy, !cfg.isEnabled) { sendOtp() })
    }

    private fun renderOtp() {
        val cfg = config ?: return
        val destination = if (verificationType == "mobile") {
            "${selectedCountry.dialCode} $mobile"
        } else {
            email
        }
        content.addView(title("Verify OTP"))
        content.addView(
            label("We've sent a ${cfg.otpLength}-digit code to\n$destination", colors.textSecondary, 14f, false).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(4), 0, dp(16))
            }
        )
        content.addView(otpInput(cfg.otpLength))
        val status = otpStatus(cfg.otpLength)
        if (status != null) content.addView(status)
        content.addView(primaryButton("Verify OTP", busy) { verifyOtp() })
        content.addView(resendBlock(cfg, magic = false))
        content.addView(linkButton("Back") { goBackToIdentifier() })
    }

    private fun renderMagicLink() {
        val cfg = config ?: return
        val destination = if (verificationType == "mobile") {
            "${selectedCountry.dialCode} $mobile"
        } else {
            email
        }
        content.addView(title("Magic Link Verification"))
        content.addView(label("Magic Link Sent!", colors.textPrimary, 20f, true).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, dp(8))
        })
        content.addView(label("We've sent a magic link to", colors.textSecondary, 14f, false).apply {
            gravity = Gravity.CENTER
        })
        content.addView(label(destination, colors.primary, 16f, true).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, dp(12))
        })
        if (message.isNotBlank()) {
            content.addView(label(message, if (messageIsError) colors.error else colors.success, 13f, false).apply {
                gravity = Gravity.CENTER
            })
        }
        content.addView(resendBlock(cfg, magic = true))
        content.addView(linkButton("Back") { goBackToIdentifier() })
    }

    private fun mobileStatus(): View? {
        if (messageIsError && message.isNotBlank()) {
            return statusLabel(message, colors.error)
        }
        if (busy) return statusLabel("Sending OTP...", colors.textSecondary)
        if (mobile.isEmpty()) return null
        if (mobile.length < 6) return statusLabel("Please enter valid mobile number", colors.error)
        return statusLabel("${selectedCountry.dialCode}$mobile", colors.textSecondary)
    }

    private fun emailStatus(): View? {
        if (messageIsError && message.isNotBlank()) {
            return statusLabel(message, colors.error)
        }
        if (busy) return statusLabel("Sending OTP...", colors.textSecondary)
        if (email.isEmpty()) return null
        if (!isValidEmail(email)) return statusLabel("Please enter a valid email address", colors.error)
        return null
    }

    private fun otpStatus(otpLength: Int): View? {
        if (busy) return statusLabel("Verifying OTP...", colors.textSecondary)
        if (message == "OTP sent successfully") return statusLabel(message, colors.success)
        if (messageIsError && message.isNotBlank()) return statusLabel(message, colors.error)
        if (otp.isEmpty()) return statusLabel("Please enter $otpLength-digit OTP", colors.textSecondary)
        if (otp.length < otpLength) return statusLabel("OTP must be $otpLength digits", colors.error)
        return null
    }

    private fun sendOtp() {
        val cfg = config ?: return
        if (busy || !cfg.isEnabled) return
        if (verificationType == "mobile") {
            if (mobile.length < 6) {
                message = "Please enter a valid mobile number"
                messageIsError = true
                render()
                return
            }
        } else if (!isValidEmail(email)) {
            message = "Please enter a valid email address"
            messageIsError = true
            render()
            return
        }

        busy = true
        messageIsError = false
        render()
        val identifier = currentIdentifier()
        executor.execute {
            val raw = try {
                OTPWidget.sendOTP(widgetId, tokenAuth, identifier, truecallerReqId.ifBlank { null })
            } catch (e: Exception) {
                mainHandler.post {
                    busy = false
                    message = e.message ?: "Failed to send OTP. Please try again"
                    messageIsError = true
                    render()
                }
                return@execute
            }
            mainHandler.post {
                if (!isShowing) return@post
                busy = false
                val json = parseJson(raw)
                if (json != null && WidgetConfigParser.isApiSuccess(json)) {
                    if (WidgetConfigParser.isInvisibleVerified(json)) {
                        completeSuccess(identifier, WidgetConfigParser.accessToken(json))
                        return@post
                    }
                    reqId = json.optString("message")
                    truecallerReqId = ""
                    message = ""
                    messageIsError = false
                    startResendTimer(cfg.retryTime)
                    step = if (cfg.isMagicLink) Step.MAGIC_LINK else Step.OTP
                    render()
                    if (cfg.oneTapEnabled) {
                        startOneTapPolling()
                    }
                } else {
                    message = json?.let { WidgetConfigParser.apiMessage(it, "Failed to send OTP. Please try again") }
                        ?: "Failed to send OTP. Please try again"
                    messageIsError = true
                    render()
                }
            }
        }
    }

    private fun verifyOtp() {
        val cfg = config ?: return
        if (busy) return
        if (otp.length != cfg.otpLength) {
            message = "OTP must be ${cfg.otpLength} digits"
            messageIsError = true
            render()
            return
        }
        if (reqId.isBlank()) {
            message = "Session expired. Please request a new OTP"
            messageIsError = true
            render()
            return
        }
        stopOneTapPolling()
        busy = true
        render()
        executor.execute {
            val raw = try {
                OTPWidget.verifyOTP(widgetId, tokenAuth, reqId, otp)
            } catch (e: Exception) {
                mainHandler.post {
                    busy = false
                    message = e.message ?: "Verification failed. Please try again"
                    messageIsError = true
                    render()
                }
                return@execute
            }
            mainHandler.post {
                if (!isShowing) return@post
                busy = false
                val json = parseJson(raw)
                if (json != null && WidgetConfigParser.isApiSuccess(json)) {
                    stopOneTapPolling()
                    completeSuccess(currentIdentifier(), WidgetConfigParser.accessToken(json))
                } else {
                    message = json?.let { WidgetConfigParser.apiMessage(it, "Verification failed. Please try again") }
                        ?: "Verification failed. Please try again"
                    messageIsError = true
                    render()
                }
            }
        }
    }

    private fun retryOtp(channelCode: Int) {
        if (resendSeconds > 0 || resending || reqId.isBlank()) return
        resending = true
        otp = ""
        message = "Resending OTP..."
        messageIsError = false
        render()
        executor.execute {
            val raw = try {
                OTPWidget.retryOTP(widgetId, tokenAuth, reqId, channelCode)
            } catch (e: Exception) {
                mainHandler.post {
                    resending = false
                    message = e.message ?: "Failed to resend OTP. Please try again"
                    messageIsError = true
                    render()
                }
                return@execute
            }
            mainHandler.post {
                if (!isShowing) return@post
                resending = false
                val json = parseJson(raw)
                if (json != null && WidgetConfigParser.isApiSuccess(json)) {
                    val newReqId = json.optString("message")
                    if (newReqId.isNotBlank()) reqId = newReqId
                    message = if (config?.isMagicLink == true) "Magic Link sent successfully" else "OTP sent successfully"
                    messageIsError = false
                    startResendTimer(config?.retryTime ?: 30)
                    render()
                } else {
                    message = json?.let { WidgetConfigParser.apiMessage(it, "Failed to resend OTP. Please try again") }
                        ?: "Failed to resend OTP. Please try again"
                    messageIsError = true
                    render()
                }
            }
        }
    }

    private fun completeSuccess(identifier: String, token: String) {
        completed = true
        listener.onCompletion(
            DefaultWidgetResult(success = true, identifier = identifier, message = token)
        )
        dismiss()
    }

    private fun goBackToIdentifier() {
        stopOneTapPolling()
        reqId = ""
        otp = ""
        message = ""
        messageIsError = false
        resendSeconds = 0
        mainHandler.removeCallbacks(timerTick)
        step = if (verificationType == "email") Step.EMAIL else Step.MOBILE
        render()
    }

    private fun startOneTapPolling() {
        if (oneTapPolling || reqId.isBlank()) return
        oneTapPolling = true
        pollOneTapOnce()
    }

    private fun stopOneTapPolling() {
        oneTapPolling = false
        mainHandler.removeCallbacks(oneTapTick)
    }

    private val oneTapTick = Runnable { pollOneTapOnce() }

    private fun pollOneTapOnce() {
        if (!oneTapPolling || !isShowing || reqId.isBlank()) return
        val requestId = reqId
        executor.execute {
            val raw = try {
                OTPWidget.checkOneTapAuthenticated(requestId, tokenAuth)
            } catch (_: Exception) {
                mainHandler.post {
                    if (oneTapPolling && isShowing) {
                        mainHandler.postDelayed(oneTapTick, 2000)
                    }
                }
                return@execute
            }
            mainHandler.post {
                if (!oneTapPolling || !isShowing) return@post
                val json = parseJson(raw)
                if (json != null && json.optString("type").equals("success", true) && isOneTapVerified(json)) {
                    stopOneTapPolling()
                    completeSuccess(currentIdentifier(), json.optString("message"))
                    return@post
                }
                if (json != null && json.optString("type").equals("error", true)) {
                    stopOneTapPolling()
                    message = WidgetConfigParser.apiMessage(json, "One Tap Verification failed")
                    messageIsError = true
                    render()
                    return@post
                }
                mainHandler.postDelayed(oneTapTick, 2000)
            }
        }
    }

    private fun isOneTapVerified(json: JSONObject): Boolean {
        if (json.optBoolean("verified")) return true
        return json.optString("verified").equals("true", ignoreCase = true)
    }

    private fun startResendTimer(seconds: Int) {
        resendSeconds = seconds
        mainHandler.removeCallbacks(timerTick)
        mainHandler.postDelayed(timerTick, 1000)
    }

    private fun currentIdentifier(): String {
        return if (verificationType == "mobile") {
            selectedCountry.dialCode.replace("+", "") + mobile
        } else {
            email
        }
    }

    private fun typeSelector(): View {
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(16))
        }
        row.addView(typeOption("Mobile", verificationType == "mobile") {
            verificationType = "mobile"
            step = Step.MOBILE
            message = ""
            messageIsError = false
            render()
        })
        row.addView(View(activity).apply {
            layoutParams = LinearLayout.LayoutParams(dp(24), 1)
        })
        row.addView(typeOption("Email", verificationType == "email") {
            verificationType = "email"
            step = Step.EMAIL
            message = ""
            messageIsError = false
            render()
        })
        return row
    }

    private fun typeOption(text: String, selected: Boolean, onClick: () -> Unit): View {
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setOnClickListener { if (!busy) onClick() }
        }
        val radio = View(activity).apply {
            layoutParams = LinearLayout.LayoutParams(dp(20), dp(20))
            background = WidgetTheme.rounded(
                colors.inputBackground,
                dp(10).toFloat(),
                if (selected) colors.primary else colors.border,
                dp(2)
            )
        }
        val label = label(text, if (selected) colors.textPrimary else colors.textSecondary, 15f, selected).apply {
            setPadding(dp(8), 0, 0, 0)
        }
        row.addView(radio)
        row.addView(label)
        return row
    }

    private fun mobileInput(): View {
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = WidgetTheme.rounded(
                colors.inputBackground,
                dp(14).toFloat(),
                if (messageIsError) colors.error else colors.borderFocused,
                dp(2)
            )
            setPadding(dp(10), dp(4), dp(10), dp(4))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        }
        val country = label("${selectedCountry.flag} ${selectedCountry.dialCode} ▾", colors.textPrimary, 15f, true).apply {
            setPadding(dp(4), dp(10), dp(8), dp(10))
            setOnClickListener { if (!busy) showCountryPicker() }
        }
        val input = EditText(activity).apply {
            setText(mobile)
            hint = "Mobile Number"
            setHintTextColor(colors.placeholder)
            setTextColor(colors.textPrimary)
            textSize = 16f
            background = null
            inputType = InputType.TYPE_CLASS_PHONE
            filters = arrayOf(InputFilter.LengthFilter(15))
            isEnabled = !busy && config?.isEnabled != false
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addTextChangedListener(simpleWatcher { value ->
                val digits = value.filter { it.isDigit() }
                if (digits != value) {
                    setText(digits)
                    setSelection(digits.length)
                    return@simpleWatcher
                }
                mobile = digits
            })
        }
        row.addView(country)
        row.addView(input)
        if (options.autoFocus && config?.isEnabled != false) {
            input.post {
                input.requestFocus()
                showKeyboard(input)
            }
        }
        return row
    }

    private fun emailInput(): View {
        return EditText(activity).apply {
            setText(email)
            hint = "user@example.com"
            setHintTextColor(colors.placeholder)
            setTextColor(colors.textPrimary)
            textSize = 16f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
            background = WidgetTheme.rounded(
                colors.inputBackground,
                dp(14).toFloat(),
                if (messageIsError) colors.error else colors.borderFocused,
                dp(2)
            )
            setPadding(dp(14), dp(14), dp(14), dp(14))
            isEnabled = !busy && config?.isEnabled != false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
            addTextChangedListener(simpleWatcher { value -> email = value.trim() })
            if (options.autoFocus && config?.isEnabled != false) {
                post {
                    requestFocus()
                    showKeyboard(this)
                }
            }
        }
    }

    private fun otpInput(length: Int): View {
        return EditText(activity).apply {
            setText(otp)
            hint = "• ".repeat(length).trim()
            setHintTextColor(colors.placeholder)
            setTextColor(colors.textPrimary)
            textSize = 24f
            gravity = Gravity.CENTER
            letterSpacing = 0.2f
            inputType = InputType.TYPE_CLASS_NUMBER
            filters = arrayOf(InputFilter.LengthFilter(length))
            background = WidgetTheme.rounded(
                colors.inputBackground,
                dp(14).toFloat(),
                if (messageIsError) colors.error else colors.borderFocused,
                dp(2)
            )
            setPadding(dp(14), dp(14), dp(14), dp(14))
            isEnabled = !busy
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
            addTextChangedListener(simpleWatcher { value ->
                otp = value.filter { it.isDigit() }
            })
            post {
                requestFocus()
                showKeyboard(this)
            }
        }
    }

    private fun showCountryPicker() {
        val countries = CountryStore.all(activity)
        val dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val layout = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(colors.background)
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        val search = EditText(activity).apply {
            hint = "Search country"
            setHintTextColor(colors.placeholder)
            setTextColor(colors.textPrimary)
            background = WidgetTheme.rounded(colors.inputBackground, dp(10).toFloat(), colors.border, dp(1))
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(360)
            )
            addView(list)
        }
        fun fill(query: String) {
            list.removeAllViews()
            countries.filter {
                query.isBlank() ||
                    it.name.contains(query, true) ||
                    it.dialCode.contains(query) ||
                    it.code.contains(query, true)
            }.forEach { country ->
                list.addView(label("${country.flag}  ${country.name}  ${country.dialCode}", colors.textPrimary, 15f, false).apply {
                    setPadding(dp(8), dp(12), dp(8), dp(12))
                    setOnClickListener {
                        selectedCountry = country
                        dialog.dismiss()
                        render()
                    }
                })
            }
        }
        fill("")
        search.addTextChangedListener(simpleWatcher { fill(it) })
        layout.addView(search)
        layout.addView(scroll)
        dialog.setContentView(layout)
        dialog.window?.setLayout(
            (activity.resources.displayMetrics.widthPixels * 0.9).toInt(),
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        dialog.show()
    }

    private fun resendBlock(cfg: WidgetConfig, magic: Boolean): View {
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(0, dp(16), 0, 0)
        }
        box.addView(
            label(
                if (magic) "Didn't receive the link?" else "Didn't receive OTP?",
                colors.textSecondary,
                13f,
                false
            ).apply { gravity = Gravity.CENTER }
        )
        if (resendSeconds > 0) {
            timerView = label("Resend in ${resendSeconds}s", colors.textMuted, 13f, true).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(4), 0, 0)
            }
            box.addView(timerView)
            return box
        }
        val channels = if (verificationType == "mobile") cfg.mobileRetryChannels else cfg.emailRetryChannels
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, 0)
        }
        val prefix = if (magic) "Resend Magic Link via " else "Resend OTP via "
        row.addView(label(prefix, colors.textSecondary, 13f, false))
        if (channels.isEmpty()) {
            row.addView(channelLink("SMS", 11))
        } else {
            channels.forEachIndexed { index, channel ->
                row.addView(channelLink(displayChannel(channel.channelName), channel.channelCode))
                if (index < channels.lastIndex) {
                    row.addView(label(" OR ", colors.textMuted, 13f, false))
                }
            }
        }
        box.addView(row)
        return box
    }

    private fun channelLink(name: String, code: Int): TextView {
        return label(if (resending) "Sending..." else name, colors.primary, 13f, true).apply {
            setOnClickListener { retryOtp(code) }
        }
    }

    private fun displayChannel(name: String): String {
        return if (name.equals("VOICE", true)) "Call" else name
    }

    private fun addFooter() {
        val footer = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(20), 0, 0)
        }
        footer.addView(label("Secured by ", colors.textMuted, 12f, false))
        footer.addView(label("MSG91", colors.textMuted, 12f, true))
        content.addView(footer)
    }

    private fun title(text: String): TextView {
        return label(text, colors.textPrimary, 24f, true).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, dp(12))
        }
    }

    private fun statusLabel(text: String, color: Int): TextView {
        return label(text, color, 13f, false).apply {
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(12))
        }
    }

    private fun primaryButton(text: String, loading: Boolean, disabled: Boolean = false, onClick: () -> Unit): View {
        return TextView(activity).apply {
            this.text = if (loading) "Please wait..." else text
            gravity = Gravity.CENTER
            setTextColor(colors.primaryButtonText)
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            background = WidgetTheme.rounded(colors.primary, dp(14).toFloat())
            setPadding(dp(16), dp(14), dp(16), dp(14))
            alpha = if (loading || disabled) 0.7f else 1f
            isEnabled = !loading && !disabled
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
            setOnClickListener { onClick() }
        }
    }

    private fun secondaryButton(text: String, onClick: () -> Unit): View {
        return TextView(activity).apply {
            this.text = text
            gravity = Gravity.CENTER
            setTextColor(colors.textSecondary)
            textSize = 15f
            background = WidgetTheme.rounded(colors.backgroundSecondary, dp(14).toFloat())
            setPadding(dp(16), dp(12), dp(16), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
            setOnClickListener { onClick() }
        }
    }

    private fun linkButton(text: String, onClick: () -> Unit): View {
        return label(text, colors.primary, 14f, true).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(16), 0, 0)
            setOnClickListener { onClick() }
        }
    }

    private fun label(text: String, color: Int, size: Float, bold: Boolean): TextView {
        return TextView(activity).apply {
            this.text = text
            setTextColor(color)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
            if (bold) typeface = Typeface.DEFAULT_BOLD
        }
    }

    private fun parseJson(raw: String): JSONObject? {
        return try {
            JSONObject(raw)
        } catch (_: Exception) {
            null
        }
    }

    private fun isValidEmail(value: String): Boolean {
        return android.util.Patterns.EMAIL_ADDRESS.matcher(value).matches()
    }

    private fun simpleWatcher(onChange: (String) -> Unit): android.text.TextWatcher {
        return object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                onChange(s?.toString().orEmpty())
            }
            override fun afterTextChanged(s: android.text.Editable?) {}
        }
    }

    private fun dp(value: Int): Int = WidgetTheme.dp(root.takeIf { this::root.isInitialized } ?: card.takeIf { this::card.isInitialized } ?: activity.window.decorView, value)

    private fun hideKeyboard() {
        val imm = activity.getSystemService(Activity.INPUT_METHOD_SERVICE) as InputMethodManager
        val view = currentFocus ?: root
        imm.hideSoftInputFromWindow(view.windowToken, 0)
    }

    private fun showKeyboard(view: View) {
        val imm = activity.getSystemService(Activity.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.showSoftInput(view, InputMethodManager.SHOW_IMPLICIT)
    }
}
