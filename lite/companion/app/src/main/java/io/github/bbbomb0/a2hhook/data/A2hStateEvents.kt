// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.bbbomb0.a2hhook.data

import android.content.Context
import android.content.Intent

object A2hStateEvents {
    const val ACTION = "io.github.bbbomb0.a2hhook.ACTION_STATE_CHANGED"

    @JvmStatic
    fun notifyChanged(context: Context) {
        context.sendBroadcast(Intent(ACTION).setPackage(context.packageName))
    }
}
