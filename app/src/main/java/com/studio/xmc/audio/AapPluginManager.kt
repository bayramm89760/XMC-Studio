package com.studio.xmc.audio

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.util.Log

class AapPluginManager(private val context: Context) {
    companion object {
        private const val TAG = "AapPluginManager"
        const val AAP_SERVICE_ACTION = "org.androidaudioplugin.AudioPluginService"
    }

    data class PluginConnection(
        val packageName: String,
        val serviceName: String,
        var isConnected: Boolean = false,
        var binder: IBinder? = null
    )

    private val connections = mutableMapOf<Int, PluginConnection>()

    fun connect(channel: Int, packageName: String, serviceName: String): Boolean {
        Log.d(TAG, "Connecting to AAP: ch=$channel, pkg=$packageName, svc=$serviceName")

        val intent = Intent(AAP_SERVICE_ACTION).apply {
            setPackage(packageName)
            component = ComponentName(packageName, serviceName)
        }

        val connection = PluginConnection(packageName, serviceName)

        val serviceConnection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                Log.d(TAG, "✅ AAP service connected: ch=$channel")
                connection.isConnected = true
                connection.binder = service
                // TODO: AAP AIDL interface ile audio processing başlat
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                Log.d(TAG, "❌ AAP service disconnected: ch=$channel")
                connection.isConnected = false
                connection.binder = null
            }
        }

        return try {
            context.bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
            connections[channel] = connection
            true
        } catch (e: Exception) {
            Log.e(TAG, "bindService failed", e)
            false
        }
    }

    fun disconnect(channel: Int) {
        connections.remove(channel)
        Log.d(TAG, "Disconnected AAP: ch=$channel")
    }

    fun isConnected(channel: Int): Boolean {
        return connections[channel]?.isConnected == true
    }
}