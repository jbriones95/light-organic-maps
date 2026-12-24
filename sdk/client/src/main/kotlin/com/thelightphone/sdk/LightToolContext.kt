package com.thelightphone.sdk

import android.content.Context

/**
 * The application context behind a tool's [SealedLightContext].
 *
 * Used by tool infrastructure that needs to register receivers or bind to
 * other tools' exported services (for example the Light Car app protocol).
 */
val SealedLightContext.applicationContext: Context
    get() = androidContext.applicationContext
