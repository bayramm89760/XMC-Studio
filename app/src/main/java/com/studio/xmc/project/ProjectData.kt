package com.studio.xmc.project

data class ProjectData(
    val format: String = "xmc.project",
    val version: Int = 2,
    var name: String = "Untitled",
    var created: Long = System.currentTimeMillis(),
    var modified: Long = System.currentTimeMillis(),
    var bpm: Float = 120f,
    var quantize: Int = 4,
    val tracks: MutableList<TrackData> = mutableListOf(),
    val clips: MutableList<ClipData> = mutableListOf()
)

data class TrackData(
    val id: Int,
    var name: String,
    var color: Int,
    var gain: Float = 0.75f,
    var pan: Float = 0f,
    var mute: Boolean = false,
    var solo: Boolean = false,
    val plugins: MutableList<PluginData> = mutableListOf()
)

data class PluginData(
    val instanceId: Int,
    val pluginId: String,
    var enabled: Boolean = true,
    val params: MutableMap<Int, Float> = mutableMapOf()
)

data class ClipData(
    val id: Int,
    val trackId: Int,
    var startBar: Float,
    var lengthBars: Float,
    var name: String,
    val notes: MutableList<NoteData> = mutableListOf()
)

data class NoteData(
    var pitch: Int,
    var startStep: Float,
    var lengthSteps: Float
)