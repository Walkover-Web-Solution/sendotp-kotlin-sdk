package com.msg91.sendotp

import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.ComponentActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import kotlinx.coroutines.*
import org.json.JSONObject

class MainActivity : ComponentActivity() {
    private lateinit var identifierEditText: EditText
    private lateinit var otpEditText: EditText

    private lateinit var openDefaultWidgetButton: MaterialButton
    private lateinit var checkTruecallerButton: MaterialButton
    private lateinit var verifyTruecallerButton: MaterialButton
    private lateinit var checkOneTapButton: MaterialButton
    private lateinit var sendOTPButton: MaterialButton
    private lateinit var verifyOTPButton: MaterialButton
    private lateinit var retrySMSButton: MaterialButton
    private lateinit var retryVoiceButton: MaterialButton
    private lateinit var retryEmailButton: MaterialButton
    private lateinit var retryWhatsappButton: MaterialButton


    private lateinit var getWidgetProcessButton: MaterialButton
    private lateinit var resultTextView: TextView
    private lateinit var loadingProgressBar: ProgressBar

    private lateinit var authTokenEditText: EditText
    private lateinit var widgetIdEditText: TextInputEditText

    var reqId = ""

    val defaultWidgetId = ""
    val defaultAuthToken = ""

    private val coroutineScope = CoroutineScope(Dispatchers.Main)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        identifierEditText = findViewById(R.id.identifierEditText)
        otpEditText = findViewById(R.id.otpEditText)
        openDefaultWidgetButton = findViewById(R.id.openDefaultWidgetButton)
        checkTruecallerButton = findViewById(R.id.checkTruecallerButton)
        verifyTruecallerButton = findViewById(R.id.verifyTruecallerButton)
        checkOneTapButton = findViewById(R.id.checkOneTapButton)
        sendOTPButton = findViewById(R.id.sendOTPButton)
        verifyOTPButton = findViewById(R.id.verifyOTPButton)

        retrySMSButton = findViewById(R.id.retrySMSButton)
        retryVoiceButton = findViewById(R.id.retryVoiceButton)
        retryEmailButton = findViewById(R.id.retryEmailButton)
        retryWhatsappButton = findViewById(R.id.retryWhatsappButton)

        getWidgetProcessButton = findViewById(R.id.getWidgetProcessButton)
        resultTextView = findViewById(R.id.resultTextView)
        loadingProgressBar = findViewById(R.id.loadingProgressBar)

        authTokenEditText = findViewById(R.id.authTokenEditText)
        widgetIdEditText = findViewById(R.id.widgetIdEditText)

        authTokenEditText.setText(defaultAuthToken)
        widgetIdEditText.setText(defaultWidgetId)

        openDefaultWidgetButton.setOnClickListener { openDefaultWidget() }
        checkTruecallerButton.setOnClickListener { checkTruecaller() }
        verifyTruecallerButton.setOnClickListener { verifyWithTruecaller() }
        checkOneTapButton.setOnClickListener { checkOneTap() }
        sendOTPButton.setOnClickListener { sendOTP() }
        verifyOTPButton.setOnClickListener { verifyOTP() }

        retrySMSButton.setOnClickListener { retryOnSms() }
        retryVoiceButton.setOnClickListener { retryOnVoice() }
        retryEmailButton.setOnClickListener { retryOnEmail() }
        retryWhatsappButton.setOnClickListener { retryOnWhatsapp() }

        getWidgetProcessButton.setOnClickListener { getWidgetProcess() }

        setupUI(findViewById(R.id.rootLayout))  // Add this line to setup touch listener
    }

    private fun getAuthToken(): String {
        val authToken = authTokenEditText.text.toString()
        return if (authToken.isNotEmpty()) authToken else defaultAuthToken
    }

    private fun getOTPWidgetId(): String {
        val widgetId = widgetIdEditText.text.toString()
        return if (widgetId.isNotEmpty()) widgetId else defaultWidgetId
    }

    private fun openDefaultWidget() {
        val tokenAuth = getAuthToken()
        val widgetId = getOTPWidgetId()
        DefaultWidget.show(
            activity = this,
            widgetId = widgetId,
            tokenAuth = tokenAuth,
            options = DefaultWidgetOptions(),
            listener = object : DefaultWidgetListener {
                override fun onCompletion(result: DefaultWidgetResult) {
                    resultTextView.text = "Default Widget success\nidentifier: ${result.identifier}\ntoken: ${result.message}"
                }

                override fun onClose() {
                    if (resultTextView.text.isNullOrBlank() || resultTextView.text == "Result will be shown here.") {
                        resultTextView.text = "Default Widget closed"
                    }
                }
            }
        )
    }

    private fun checkTruecaller() {
        showLoading()
        val tokenAuth = getAuthToken()
        val widgetId = getOTPWidgetId()
        coroutineScope.launch {
            try {
                val installed = OTPWidget.isTruecallerInstalled(this@MainActivity)
                val result = withContext(Dispatchers.IO) {
                    OTPWidget.canUseTruecaller(this@MainActivity, widgetId, tokenAuth)
                }
                resultTextView.text = "Truecaller installed: $installed\n$result"
            } catch (e: Exception) {
                resultTextView.text = "Error: ${e.message}"
            } finally {
                hideLoading()
            }
        }
    }

    private fun verifyWithTruecaller() {
        showLoading()
        val tokenAuth = getAuthToken()
        val widgetId = getOTPWidgetId()
        coroutineScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    OTPWidget.verifyWithTruecaller(this@MainActivity, widgetId, tokenAuth)
                }
                resultTextView.text = result
            } catch (e: Exception) {
                resultTextView.text = "Error: ${e.message}"
            } finally {
                hideLoading()
            }
        }
    }

    private fun checkOneTap() {
        if (reqId.isBlank()) {
            resultTextView.text = "Send OTP first to get a reqId, then check One Tap."
            return
        }
        showLoading()
        val tokenAuth = getAuthToken()
        coroutineScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    OTPWidget.checkOneTapAuthenticated(reqId, tokenAuth)
                }
                resultTextView.text = result
            } catch (e: Exception) {
                resultTextView.text = "Error: ${e.message}"
            } finally {
                hideLoading()
            }
        }
    }

    private fun sendOTP() {
        showLoading()
        val identifier = identifierEditText.text.toString()
        val tokenAuth = getAuthToken()
        val widgetId = getOTPWidgetId()
        coroutineScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    OTPWidget.sendOTP(widgetId, tokenAuth, identifier)
                }
                val jsonObject = JSONObject(result)
                val message = jsonObject.optString("message")
                val success = jsonObject.optString("type").equals("success", true)
                val invisibleVerified = jsonObject.optString("invisibleVerified") == "true"

                println("invisibleVerified : $invisibleVerified")
                reqId = if (success && !invisibleVerified) message else ""

                println("SendOTP Success Message: $message")
                resultTextView.text = result

            } catch (e: Exception) {
                println(e)
                resultTextView.text = "Error: ${e.message}"
            } finally {
                hideLoading()
            }
        }
    }

    private fun verifyOTP() {
        showLoading()
        val otp = otpEditText.text.toString()
        val tokenAuth = getAuthToken()
        val widgetId = getOTPWidgetId()
        coroutineScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    OTPWidget.verifyOTP(widgetId, tokenAuth, reqId, otp)
                }
                val jsonObject = JSONObject(result)
                val responseType = jsonObject.getString("type")
                val message = jsonObject.getString("message")

                if (responseType != "error") {
                    reqId = message
                }

                println("VerifyOTP Success Message: $message")
                resultTextView.text = result
            } catch (e: Exception) {
                resultTextView.text = "Error: ${e.message}"
            } finally {
                hideLoading()
            }
        }
    }

    private fun retryOTP(channel: Number) {
        showLoading()
        val tokenAuth = getAuthToken()
        val widgetId = getOTPWidgetId()
        coroutineScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    OTPWidget.retryOTP(widgetId, tokenAuth, reqId, channel)
                }
                resultTextView.text = result
            } catch (e: Exception) {
                resultTextView.text = "Error: ${e.message}"
            } finally {
                hideLoading()
            }
        }
    }

    private fun getWidgetProcess() {
        showLoading()
        val tokenAuth = getAuthToken()
        val widgetId = getOTPWidgetId()
        coroutineScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    OTPWidget.getWidgetProcess(widgetId, tokenAuth)
                }
                resultTextView.text = result
            } catch (e: Exception) {
                resultTextView.text = "Error: ${e.message}"
            } finally {
                hideLoading()
            }
        }
    }

    private fun retryOnSms() {
        retryOTP(11)
    }
    private fun retryOnVoice() {
        retryOTP(4)
    }
    private fun retryOnEmail() {
        retryOTP(3)
    }
    private fun retryOnWhatsapp() {
        retryOTP(12)
    }

    override fun onDestroy() {
        super.onDestroy()
        coroutineScope.cancel()
    }

    private fun showLoading() {
        loadingProgressBar.visibility = View.VISIBLE
    }

    private fun hideLoading() {
        loadingProgressBar.visibility = View.GONE
    }

    // Add this function to set up touch listener
    private fun setupUI(view: View) {
        // Set up touch listener for non-text box views to hide keyboard.
        if (view !is EditText) {
            view.setOnTouchListener { v, _ ->
                hideKeyboard(v)
                view.clearFocus()
                false
            }
        }

        // If a layout container, iterate over children and set up touch listener for non-text box views.
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                val innerView = view.getChildAt(i)
                setupUI(innerView)
            }
        }
    }

    // Function to hide the keyboard
    private fun hideKeyboard(view: View) {
        val inputMethodManager = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        inputMethodManager.hideSoftInputFromWindow(view.windowToken, 0)
    }
}