package com.studio.xmc.plugin.host

import android.content.Context
import android.util.Log
import org.androidaudioplugin.PluginInformation
import org.androidaudioplugin.hosting.AudioPluginHostHelper

object AapScanner {
    private const val TAG = "AapScanner"

    data class AapPluginInfo(
        val packageName: String,
        val appName: String,
        val serviceName: String,
        val pluginInfo: PluginInformation
    )

    fun scanAapPlugins(context: Context): List<AapPluginInfo> {
        return try {
            AudioPluginHostHelper.queryAudioPluginServices(context).flatMap { service ->
                service.plugins.mapNotNull { plugin ->
                    if (plugin.pluginId.isNullOrBlank()) {
                        Log.w(TAG, "Ignoring AAP plugin without a plugin ID: ${service.packageName}/${service.className}")
                        null
                    } else {
                        AapPluginInfo(
                            packageName = service.packageName,
                            appName = service.label,
                            serviceName = service.className,
                            pluginInfo = plugin
                        )
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "AAP service discovery failed", e)
            emptyList()
        }
    }
}
