package com.thelightphone.sdk.car

/**
 * Limits the exported Light Car app endpoint to the Light Car host app.
 *
 * The SDK development signing key is shared and public, so package identity is
 * checked instead of a signature-level permission.
 */
internal object LightCarCallerPolicy {
    const val HOST_PACKAGE = "dev.jbrio.lightcar"

    fun isAllowed(
        callingUid: Int,
        ownUid: Int,
        packagesForUid: (Int) -> Array<String>?,
    ): Boolean {
        if (callingUid == ownUid) return true
        if (callingUid <= 0) return false
        return packagesForUid(callingUid)?.contains(HOST_PACKAGE) == true
    }
}
