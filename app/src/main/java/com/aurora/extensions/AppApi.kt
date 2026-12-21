/*
 * SPDX-FileCopyrightText: 2026 Aurora OSS
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

@file:Suppress("DEPRECATION")

package com.aurora.extensions

import android.util.Log
import com.aurora.gplayapi.PlayException
import com.aurora.gplayapi.api.AppApi
import com.aurora.gplayapi.model.App
import com.aurora.gplayapi.model.InstalledApp

private const val FALLBACK_TAG = "AppApiFallback"

/**
 * Set once `/fdfe/getItems` has refused a request, so later calls go straight to
 * `/fdfe/details` for the rest of the process instead of paying a failed round trip first.
 */
@Volatile
private var getItemsRejected = false

/**
 * Play currently answers some account sessions' `/fdfe/getItems` with HTTP 400 or 500
 * ("DF-DFERH-01") while `/fdfe/details` serves the same session fine. These wrap
 * [AppApi.details] and fall back to the classic endpoints when getItems fails that way.
 *
 * The fallback only works for a Google-account session: for an anonymous one
 * [AppApi.fdfeDetails] throws [PlayException.RequiresAccount], and the original getItems
 * error is rethrown instead.
 *
 * What the fallback loses: [installed] is ignored, so Play sends no patch and update sizes are
 * full sizes; the bulk variant omits apps Play restricts in the account's region and carries
 * no description, screenshots or release date.
 */
suspend fun AppApi.detailsWithFallback(packageName: String, installed: InstalledApp? = null): App {
    if (getItemsRejected) {
        try {
            return fdfeDetails(packageName)
        } catch (_: PlayException.RequiresAccount) {
            // Anonymous session: only getItems can serve it, so try that below.
        }
    }
    return try {
        details(packageName, installed = installed)
    } catch (exception: PlayException) {
        if (!exception.isGetItemsRejection()) throw exception
        Log.w(
            FALLBACK_TAG,
            "getItems rejected $packageName, falling back to /fdfe/details",
            exception
        )
        try {
            fdfeDetails(packageName).also { getItemsRejected = true }
        } catch (_: PlayException.RequiresAccount) {
            throw exception
        }
    }
}

suspend fun AppApi.detailsWithFallback(
    packageNames: List<String>,
    installed: List<InstalledApp> = emptyList()
): List<App> {
    if (packageNames.isEmpty()) return emptyList()
    if (getItemsRejected) {
        try {
            return fdfeBulkDetails(packageNames)
        } catch (_: PlayException.RequiresAccount) {
            // Anonymous session: only getItems can serve it, so try that below.
        }
    }
    return try {
        details(packageNames, installed = installed)
    } catch (exception: PlayException) {
        if (!exception.isGetItemsRejection()) throw exception
        Log.w(
            FALLBACK_TAG,
            "getItems rejected bulk request, falling back to /fdfe/bulkDetails",
            exception
        )
        try {
            fdfeBulkDetails(packageNames).also { getItemsRejected = true }
        } catch (_: PlayException.RequiresAccount) {
            throw exception
        }
    }
}

/**
 * Whether a getItems failure is worth retrying on the classic endpoints: an HTTP 4xx the library
 * has no specific [PlayException] for, or a server error. Play has answered "DF-DFERH-01" both
 * ways. If Play is genuinely down the retry fails too and its error is what the caller sees.
 */
fun PlayException.isGetItemsRejection(): Boolean = when (this) {
    is PlayException.Unknown -> code in 400..499
    is PlayException.ServerError -> true
    else -> false
}
