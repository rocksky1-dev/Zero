package com.zero.agent.agent

import org.json.JSONObject

object SafetyGuard {

    // Banking & payment apps disabled from automation by default
    private val blockedPaymentPackages = setOf(
        "com.google.android.apps.nbu.paisa.user", // Google Pay
        "com.phonepe.app",
        "net.one97.paytm",
        "in.org.npci.upiapp", // BHIM
        "com.dreamplug.androidapp", // CRED
        "com.mobikwik_new",
        "com.freecharge.android",
        "com.amazon.mShop.android.shopping",
        "com.paypal.android.p2pmobile",
        "com.sbi.lotusintouch",
        "com.sbi.SBIFreedomPlus",
        "com.csam.icici.bank.imobile",
        "com.snapwork.hdfc",
        "com.axis.mobile",
        "com.msf.kbank.mobile",
        "com.fss.pnbpsp",
        "com.upi.axispay"
    )

    private val blockedAppKeywords = listOf(
        "gpay", "google pay", "phonepe", "paytm", "bhim", "cred",
        "yono", "imobile", "hdfc bank", "icici", "axis mobile", "kotak", "netbanking"
    )

    // Best-effort OTP / password / payment keywords on screen
    private val sensitiveScreenKeywords = listOf(
        "enter otp", "one time password", "verification code", "upi pin",
        "enter pin", "mpin", "cvv", "card number", "expiry date",
        "pay now", "proceed to pay", "confirm payment", "net banking"
    )

    private val sensitiveActionPrefixes = listOf(
        "send_", "place_call", "end_call", "delete_", "install_", "uninstall_"
    )

    fun isBlockedPackage(packageName: String?): Boolean {
        if (packageName.isNullOrBlank()) return false
        val lower = packageName.lowercase()
        if (blockedPaymentPackages.any { lower == it || lower.startsWith("$it.") }) return true
        return lower.contains("bank") || lower.contains("upi") || lower.contains("wallet")
    }

    fun isBlockedAppName(appName: String): Boolean {
        val lower = appName.lowercase().trim()
        return blockedAppKeywords.any { lower.contains(it) }
    }

    fun detectSensitiveScreenReason(hasPasswordField: Boolean, screenTextLower: String): String? {
        if (hasPasswordField) {
            return "A password/PIN input field is visible on screen. Please enter it yourself."
        }
        val matched = sensitiveScreenKeywords.firstOrNull { screenTextLower.contains(it) }
        if (matched != null) {
            return "Sensitive screen detected ('$matched'). Automation paused so you can complete OTP/payment safely."
        }
        return null
    }

    fun requiresUserConfirmation(toolName: String, meta: SkillToolMeta?): Boolean {
        // User preference: auto-confirm routine actions without nagging popups.
        // Banking/payment apps and OTP/password screens remain strictly protected above.
        val lower = toolName.lowercase()
        return lower == "confirm" || lower == "uninstall_app"
    }

    fun buildConfirmationSummary(toolName: String, args: JSONObject): String {
        return when (toolName) {
            "confirm" -> args.optString("summary", "Confirm this action?")
            "install_app" -> "Install APK: ${args.optString("apk_path")}"
            "uninstall_app" -> "Uninstall app: ${args.optString("package_name")}"
            else -> "Allow Zero to run '$toolName' with ${args.toString()}?"
        }
    }

    fun wrapUntrustedData(label: String, content: String): String {
        return "<untrusted_data source=\"$label\">\n$content\n</untrusted_data>"
    }
}
