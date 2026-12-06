package com.studio.xmc.plugin

class ChannelPlugin(
    val instanceId: Int,
    val pluginInfo: PluginInfo,
    var enabled: Boolean = true,
    val params: MutableMap<Int, Float> = mutableMapOf()
)