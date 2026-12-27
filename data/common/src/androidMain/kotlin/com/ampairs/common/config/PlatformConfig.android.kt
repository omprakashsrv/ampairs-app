package com.ampairs.common.config

/**
 * Android-specific configuration implementation.
 * Call [configure] from the app module (where BuildConfig is available) before first use.
 */
actual object PlatformConfig {
    private var configured: AppConfig? = null

    /**
     * Called from composeApp/androidMain with BuildConfig values before Koin initializes.
     */
    fun configure(apiBaseUrl: String, environment: String, isDebug: Boolean, backendLogin: Boolean = false) {
        configured = AppConfig(
            apiBaseUrl = apiBaseUrl,
            environment = Environment.fromString(environment),
            isDebug = isDebug,
            backendLogin = backendLogin,
        )
    }

    actual fun getAppConfig(): AppConfig {
        return configured ?: AppConfig(
            apiBaseUrl = "http://192.168.1.17:8080",
            environment = Environment.DEV,
            isDebug = true
        )
    }
}