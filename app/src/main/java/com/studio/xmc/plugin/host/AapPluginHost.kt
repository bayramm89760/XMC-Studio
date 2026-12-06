package com.studio.xmc.plugin.host

import android.content.Context
import com.studio.xmc.audio.AudioEngine
import org.androidaudioplugin.PluginInformation
import org.androidaudioplugin.hosting.AudioPluginClientBase
import org.androidaudioplugin.hosting.AudioPluginExtensionsBom
import org.androidaudioplugin.hosting.AudioPluginHostHelper
import org.androidaudioplugin.hosting.NativeRemotePluginInstance
import org.androidaudioplugin.hosting.InstanceState
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class AapPluginHost(
    context: Context,
    private val audioEngine: AudioEngine? = null,
    private val channelIndex: Int? = null,
    private val isEffect: Boolean = false,
    private val effectSlot: Int = 0,
    private val onAudioError: (Exception) -> Unit = {}
) : AutoCloseable {
    private val client = Client(context.applicationContext)
    private val lifecycleMutex = Mutex()
    @Volatile
    private var instance: NativeRemotePluginInstance? = null
    private var audioRenderer: AapPluginAudioRenderer? = null
    @Volatile
    private var connectedPackage: String? = null
    private var supportsStateExtension = false
    @Volatile
    var currentPluginId: String? = null
        private set
    val currentPackageName: String?
        get() = connectedPackage
    val currentInstanceId: Int?
        get() = instance?.instanceId

    fun snapshotInstance(): NativeRemotePluginInstance? = instance
    val isAudioProcessing: Boolean
        get() = audioRenderer?.isRunning == true
    private var closed = false

    suspend fun instantiate(
        plugin: PluginInformation,
        initialState: ByteArray? = null
    ): NativeRemotePluginInstance = lifecycleMutex.withLock {
        check(!closed) { "AAP host is already closed" }
        if (plugin.pluginId.isNullOrBlank())
            throw IllegalArgumentException("AAP plugin metadata does not contain a plugin ID")

        val hasStateExtension = plugin.extensions.any {
            it.uri == AudioPluginExtensionsBom.AAP_STATE_EXTENSION_URI_V4
        }
        if (currentPluginId == plugin.pluginId && connectedPackage == plugin.packageName) {
            if (initialState != null && initialState.isNotEmpty()) {
                check(hasStateExtension) { "Saved AAP state cannot be restored: the plugin does not declare the state extension" }
                restoreState(requireNotNull(instance), initialState)
            }
            return@withLock requireNotNull(instance)
        }

        destroyCurrentInstance()
        client.connectToPluginService(plugin)
        var created: NativeRemotePluginInstance? = null
        var renderer: AapPluginAudioRenderer? = null
        try {
            created = client.instantiateNativePlugin(plugin)
            if (initialState != null && initialState.isNotEmpty()) {
                check(hasStateExtension) { "Saved AAP state cannot be restored: the plugin does not declare the state extension" }
                restoreState(created, initialState)
            }
            renderer = AapPluginAudioRenderer(created, onAudioError, audioEngine, channelIndex, isEffect, effectSlot)
            renderer.start()
            instance = created
            audioRenderer = renderer
            connectedPackage = plugin.packageName
            currentPluginId = plugin.pluginId
            supportsStateExtension = hasStateExtension
            created
        } catch (e: Exception) {
            try {
                renderer?.close()
            } finally {
                created?.destroy()
                client.disconnectPluginService(plugin.packageName)
            }
            throw e
        }
    }

    private fun destroyCurrentInstance() {
        val packageName = connectedPackage
        try {
            try {
                audioRenderer?.close()
            } finally {
                audioRenderer = null
                instance?.destroy()
            }
        } finally {
            instance = null
            connectedPackage = null
            currentPluginId = null
            supportsStateExtension = false
            packageName?.let(client::disconnectPluginService)
        }
    }

    suspend fun captureState(): ByteArray? = lifecycleMutex.withLock {
        val activeInstance = instance ?: return@withLock null
        if (!supportsStateExtension) return@withLock null
        check(activeInstance.state != InstanceState.ERROR && activeInstance.state != InstanceState.DESTROYED) {
            "AAP plugin is unavailable while saving its state"
        }
        val size = activeInstance.getStateSize()
        check(activeInstance.state != InstanceState.ERROR) { "AAP plugin failed to report its state size" }
        require(size in 0..MAX_STATE_SIZE_BYTES) {
            "AAP plugin state is too large to save ($size bytes)"
        }
        ByteArray(size).also { state ->
            activeInstance.getState(state)
            check(activeInstance.state != InstanceState.ERROR) { "AAP plugin failed to provide its state" }
        }
    }

    private fun restoreState(target: NativeRemotePluginInstance, state: ByteArray) {
        require(state.size <= MAX_STATE_SIZE_BYTES) {
            "Saved AAP plugin state is too large to restore (${state.size} bytes)"
        }
        target.setState(state)
        check(target.state != InstanceState.ERROR) { "AAP plugin failed to restore its saved state" }
    }

    fun noteOn(note: Int, velocity: Float) {
        audioRenderer?.noteOn(note, velocity)
    }

    fun noteOff(note: Int) {
        audioRenderer?.noteOff(note)
    }

    fun pitchBend(semitones: Float) {
        audioRenderer?.pitchBend(semitones)
    }

    fun allNotesOff() {
        audioRenderer?.allNotesOff()
    }

    override fun close() = runBlocking {
        lifecycleMutex.withLock {
            if (closed) return@withLock
            try {
                destroyCurrentInstance()
            } finally {
                try {
                    client.dispose()
                } finally {
                    closed = true
                }
            }
        }
    }

    private companion object {
        const val MAX_STATE_SIZE_BYTES = 16 * 1024 * 1024
    }

    private class Client(private val appContext: Context) : AudioPluginClientBase(appContext) {
        suspend fun connectToPluginService(plugin: PluginInformation) {
            val service = AudioPluginHostHelper.queryAudioPluginServices(appContext)
                .firstOrNull { it.packageName == plugin.packageName && it.className == plugin.localName }
                ?: throw IllegalStateException("AAP service is no longer available: ${plugin.packageName}/${plugin.localName}")
            serviceConnector.bindAudioPluginService(service)
        }
    }
}
