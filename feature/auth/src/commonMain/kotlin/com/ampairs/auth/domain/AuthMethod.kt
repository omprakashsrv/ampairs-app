package com.ampairs.auth.domain

import com.ampairs.common.config.AppConfig
import com.ampairs.common.config.Environment

/**
 * Defines the authentication method used for login
 */
enum class AuthMethod {
    /**
     * Backend API authentication using phone + OTP
     */
    BACKEND_API,

    /**
     * Firebase authentication using phone number
     * Supported on Android and iOS
     */
    FIREBASE
}

/** Firebase wherever the platform has it, except in a development build made for a test backend. */
fun authMethodFor(firebaseSupported: Boolean, config: AppConfig): AuthMethod {
    val testBuild = config.backendLogin && config.environment == Environment.DEV
    return if (firebaseSupported && !testBuild) AuthMethod.FIREBASE else AuthMethod.BACKEND_API
}
