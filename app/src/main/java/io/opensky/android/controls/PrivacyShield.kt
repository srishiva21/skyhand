package io.opensky.android.controls

import android.app.KeyguardManager
import android.content.Context

/**
 * Phase 2 Sensitive-App Privacy Shield:
 * Automatically pauses screen capture and live audio streaming whenever the lock screen,
 * a password manager, a 2FA authenticator, or a banking/UPI/crypto wallet is in the foreground.
 */
object PrivacyShield {
    private val PASSWORD_MANAGERS = Regex(
        "1password|onepassword|bitwarden|keepass|dashlane|lastpass|nordpass|proton\\.android\\.pass|enpass|roboform|keepersecurity",
        RegexOption.IGNORE_CASE
    )
    private val AUTHENTICATORS = Regex(
        "authenticator2|authy|azure\\.?authenticator|aegis|ente\\.auth|duo\\.?mobile|duosecurity\\.duomobile|okta\\.android\\.auth",
        RegexOption.IGNORE_CASE
    )
    private val BANKING_AND_WALLETS = Regex(
        "nbu\\.paisa|gpay|phonepe|paytm|paypal|venmo|cashapp|squareup\\.cash|walletnfcrel|samsung\\.android\\.spay|robinhood|(?:^|\\.)(?:upi|wise|chase)(?:\\.|$)|cred\\.club|bank|sbi\\.|hdfc|icici|axisbank|bofa|wellsfargo|citibank|revolut|metamask|coinbase|trustwallet|phantom\\.app|app\\.phantom|binance",
        RegexOption.IGNORE_CASE
    )

    data class ShieldVerdict(
        val blocked: Boolean,
        val reason: String? = null
    )

    fun evaluate(
        packageName: String?,
        isDeviceLocked: Boolean,
        shieldEnabled: Boolean = true,
        extraDeniedPackages: Set<String> = emptySet()
    ): ShieldVerdict {
        if (!shieldEnabled) return ShieldVerdict(false)
        if (isDeviceLocked) return ShieldVerdict(true, "Device is locked")
        val pkg = packageName?.trim().orEmpty()
        if (pkg.isEmpty()) return ShieldVerdict(false)
        if (extraDeniedPackages.any { it.equals(pkg, ignoreCase = true) }) {
            return ShieldVerdict(true, "Protected app ($pkg)")
        }
        return when {
            PASSWORD_MANAGERS.containsMatchIn(pkg) -> ShieldVerdict(true, "Password manager protected")
            AUTHENTICATORS.containsMatchIn(pkg) -> ShieldVerdict(true, "Authenticator app protected")
            BANKING_AND_WALLETS.containsMatchIn(pkg) -> ShieldVerdict(true, "Banking or wallet app protected")
            else -> ShieldVerdict(false)
        }
    }

    fun isKeyguardLocked(context: Context): Boolean {
        return try {
            val km = context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
            km.isKeyguardLocked
        } catch (_: Exception) {
            false
        }
    }
}
