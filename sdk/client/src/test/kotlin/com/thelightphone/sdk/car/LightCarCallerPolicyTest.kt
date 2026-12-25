package com.thelightphone.sdk.car

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LightCarCallerPolicyTest {
    private val ownUid = 10_100

    @Test
    fun `own uid is allowed`() {
        assertTrue(
            LightCarCallerPolicy.isAllowed(
                callingUid = ownUid,
                ownUid = ownUid,
                packagesForUid = { null },
            ),
        )
    }

    @Test
    fun `Light Car uid is allowed even in a shared uid group`() {
        assertTrue(
            LightCarCallerPolicy.isAllowed(
                callingUid = 10_200,
                ownUid = ownUid,
                packagesForUid = { arrayOf("com.example.shared", "dev.jbrio.lightcar") },
            ),
        )
    }

    @Test
    fun `other packages and unknown uids are rejected`() {
        assertFalse(
            LightCarCallerPolicy.isAllowed(
                callingUid = 10_300,
                ownUid = ownUid,
                packagesForUid = { arrayOf("com.example.other") },
            ),
        )
        assertFalse(
            LightCarCallerPolicy.isAllowed(
                callingUid = 10_400,
                ownUid = ownUid,
                packagesForUid = { null },
            ),
        )
        assertFalse(
            LightCarCallerPolicy.isAllowed(
                callingUid = 0,
                ownUid = ownUid,
                packagesForUid = { arrayOf(LightCarCallerPolicy.HOST_PACKAGE) },
            ),
        )
    }
}
