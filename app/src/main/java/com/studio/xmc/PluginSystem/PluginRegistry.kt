package com.studio.xmc.plugin

object PluginRegistry {

    /** Dahili (stock) plugin'ler */
    private val stockPlugins: List<PluginInfo> = listOf(
        // Instruments
        PluginInfo(
            id = "stock.synth.simple",
            name = "Simple Synth",
            vendor = "XMC Studio",
            category = PluginCategory.INSTRUMENT,
            source = PluginSource.STOCK,
            description = "Wavetable morph, vibrato, mono/slide, and ADSR"
        ),
        PluginInfo(
            id = "stock.synth.analog",
            name = "Analog Synth",
            vendor = "XMC Studio",
            category = PluginCategory.INSTRUMENT,
            source = PluginSource.STOCK,
            description = "Dual-oscillator virtual analog with resonant filter"
        ),
        PluginInfo(
            id = "stock.sampler",
            name = "Sampler",
            vendor = "XMC Studio",
            category = PluginCategory.INSTRUMENT,
            source = PluginSource.STOCK,
            description = "WAV sample player"
        ),
        PluginInfo(
            id = "stock.soundfont",
            name = "SoundFont",
            vendor = "XMC Studio",
            category = PluginCategory.INSTRUMENT,
            source = PluginSource.STOCK,
            description = ".sf2 soundfont player"
        ),
        PluginInfo(
            id = "stock.sfz",
            name = "SFZ Player",
            vendor = "XMC Studio",
            category = PluginCategory.INSTRUMENT,
            source = PluginSource.STOCK,
            description = ".sfz sampler (sfizz engine)"
        ),
        PluginInfo(
            id = "stock.drums",
            name = "Drum Machine",
            vendor = "XMC Studio",
            category = PluginCategory.INSTRUMENT,
            source = PluginSource.STOCK,
            description = "Kick/Snare/Hat"
        ),
        PluginInfo(
            id = "stock.drums.rack",
            name = "Drum Pads",
            vendor = "XMC Studio",
            category = PluginCategory.INSTRUMENT,
            source = PluginSource.STOCK,
            description = "16-pad sample rack; drag and drop WAV files"
        ),

        // Effects
        PluginInfo(
            id = "stock.effect.reverb",
            name = "Reverb",
            vendor = "XMC Studio",
            category = PluginCategory.EFFECT,
            source = PluginSource.STOCK,
            description = "Simple FDN reverb"
        ),
        PluginInfo(
            id = "stock.effect.delay",
            name = "Delay",
            vendor = "XMC Studio",
            category = PluginCategory.EFFECT,
            source = PluginSource.STOCK,
            description = "Tempo-sync delay"
        ),
        PluginInfo(
            id = "stock.effect.eq",
            name = "Equalizer",
            vendor = "XMC Studio",
            category = PluginCategory.EFFECT,
            source = PluginSource.STOCK,
            description = "3-band EQ"
        ),
        PluginInfo(
            id = "stock.effect.compressor",
            name = "Compressor",
            vendor = "XMC Studio",
            category = PluginCategory.EFFECT,
            source = PluginSource.STOCK,
            description = "Threshold, ratio, attack, release, knee, and makeup"
        ),
        PluginInfo(
            id = "stock.effect.distortion",
            name = "Distortion",
            vendor = "XMC Studio",
            category = PluginCategory.EFFECT,
            source = PluginSource.STOCK,
            description = "Drive, tone and wet/dry overdrive"
        ),
        PluginInfo(
            id = "stock.effect.chorus",
            name = "Chorus",
            vendor = "XMC Studio",
            category = PluginCategory.EFFECT,
            source = PluginSource.STOCK,
            description = "Modulated delay chorus"
        ),
        PluginInfo(
            id = "stock.effect.flanger",
            name = "Flanger",
            vendor = "XMC Studio",
            category = PluginCategory.EFFECT,
            source = PluginSource.STOCK,
            description = "Feedback modulated flanger"
        ),
        PluginInfo(
            id = "stock.synth.fender",
            name = "Fender",
            vendor = "XMC Studio",
            category = PluginCategory.INSTRUMENT,
            source = PluginSource.STOCK,
            description = "Clean guitar"
        ),
    )

    fun getAll(): List<PluginInfo> = stockPlugins

    fun getByCategory(cat: PluginCategory): List<PluginInfo> =
        getAll().filter { it.category == cat }

    fun findById(id: String): PluginInfo? =
        getAll().find { it.id == id }
}