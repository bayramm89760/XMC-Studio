package com.studio.xmc.plugin

enum class PluginCategory {
    INSTRUMENT,
    EFFECT,
    MIDI
}

enum class PluginSource {
    STOCK,
    ASV1
}

data class PluginInfo(
    val id: String,
    val name: String,
    val vendor: String,
    val category: PluginCategory,
    val source: PluginSource,
    val description: String = ""
)