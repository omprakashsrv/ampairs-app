package com.ampairs.auth.domain

import com.ampairs.common.config.AppConfig
import com.ampairs.common.config.Environment
import kotlin.test.Test
import kotlin.test.assertEquals

class AuthMethodTest {

    private fun config(environment: Environment, backendLogin: Boolean) =
        AppConfig("http://localhost", environment, backendLogin = backendLogin)

    @Test
    fun phonesLogInWithFirebase() {
        for (environment in Environment.entries) {
            assertEquals(AuthMethod.FIREBASE, authMethodFor(true, config(environment, backendLogin = false)))
        }
    }

    @Test
    fun aTestBuildLogsInWithTheBackend() {
        assertEquals(AuthMethod.BACKEND_API, authMethodFor(true, config(Environment.DEV, backendLogin = true)))
    }

    @Test
    fun productionNeverSwitchesAwayFromFirebase() {
        assertEquals(AuthMethod.FIREBASE, authMethodFor(true, config(Environment.PRODUCTION, backendLogin = true)))
    }

    @Test
    fun withoutFirebaseTheBackendIsUsed() {
        assertEquals(AuthMethod.BACKEND_API, authMethodFor(false, config(Environment.PRODUCTION, backendLogin = false)))
    }
}
