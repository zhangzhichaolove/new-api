package peak.chao.newapi.data

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

internal val authOptions = setOf(
    "PasswordLoginEnabled", "PasswordRegisterEnabled", "GitHubOAuthEnabled", "GitHubClientId", "LinuxDOOAuthEnabled", "LinuxDOClientId",
    "LinuxDOMinimumTrustLevel", "TelegramOAuthEnabled", "telegram.client_id", "WeChatAuthEnabled", "WeChatServerAddress", "WeChatAccountQRCodeImageURL",
    "TurnstileCheckEnabled", "discord.enabled", "discord.client_id", "oidc.enabled", "oidc.display_name", "oidc.client_id", "oidc.well_known",
    "oidc.authorization_endpoint", "oidc.token_endpoint", "oidc.user_info_endpoint", "passkey.enabled", "passkey.rp_display_name",
    "passkey.user_verification", "passkey.attachment_preference", "passkey.allow_insecure_origin",
)
internal val paymentOptions = setOf(
    "payment_setting.amount_options", "payment_setting.amount_discount", "payment_setting.epay_sign_type", "payment_setting.epay_platform_public_key",
    "EpayId", "StripeMinTopUp", "StripePriceId", "StripeUnitPrice", "StripePromotionCodesEnabled", "CreemProducts", "CreemTestMode",
    "WaffoEnabled", "WaffoPublicCert", "WaffoSandboxPublicCert", "WaffoSandbox", "WaffoMerchantId", "WaffoNotifyUrl", "WaffoReturnUrl",
    "WaffoSubscriptionReturnUrl", "WaffoCurrency", "WaffoUnitPrice", "WaffoMinTopUp", "WaffoPayMethods", "WaffoPancakeMerchantID",
    "WaffoPancakeReturnURL", "WaffoPancakeUnitPrice", "WaffoPancakeMinTopUp", "WaffoPancakeProductID", "WaffoPancakeStoreID",
)
internal val mailOptions = setOf("SMTPServer", "SMTPAccount", "SMTPFrom", "SMTPPort", "SMTPSSLEnabled", "SMTPStartTLSEnabled",
    "SMTPForceAuthLogin", "SMTPInsecureSkipVerify", "ResendFrom")

// The option API excludes credentials. Do not infer that a missing value should be cleared.
internal val writeOnlyOptions = setOf(
    "GitHubClientSecret", "LinuxDOClientSecret", "discord.client_secret", "oidc.client_secret", "telegram.client_secret", "TelegramBotToken",
    "WeChatServerToken", "TurnstileSiteKey", "TurnstileSecretKey", "SMTPToken", "ResendApiKey", "WorkerValidKey", "model_deployment.ionet.api_key",
    "EpayKey", "payment_setting.epay_merchant_private_key", "StripeApiSecret", "StripeWebhookSecret", "CreemApiKey", "CreemWebhookSecret",
    "WaffoApiKey", "WaffoPrivateKey", "WaffoSandboxApiKey", "WaffoSandboxPrivateKey", "WaffoPancakePrivateKey",
)
internal val oauthEndpoints = listOf("authorization_endpoint", "token_endpoint", "user_info_endpoint")
internal fun validHttpsEndpoint(value: String): Boolean {
    val url = value.toHttpUrlOrNull() ?: return false
    return url.isHttps && url.username.isEmpty() && url.password.isEmpty() && url.fragment == null && value.none { it.isWhitespace() || it.isISOControl() }
}

internal suspend fun Management.replaceSecret(key: String, value: String) {
    require(area == Area.OPTIONS && key in writeOnlyOptions && value.isNotBlank())
    call(method = "PUT", body = JSONObject().put("key", key).put("value", value))
}

internal val domainFields = listOf("rp_id", "legacy_rp_ids", "origins")
internal suspend fun Management.passkeyDomains(values: Map<String, String>, confirmation: String? = null): JSONObject {
    require(area == Area.OPTIONS && values.keys == domainFields.toSet())
    require(confirmation == null || confirmation.isNotBlank())
    val payload = JSONObject(values).put("preview", confirmation == null)
    if (confirmation != null) payload.put("removal_confirmation", confirmation)
    return call("api/option/passkey/domains", "PUT", body = payload).getJSONObject("data")
}
