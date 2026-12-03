package com.example.retrocam

data class PresetConfig(
    val name: String,
    val presetId: Int,
    val chromaBleed: Float,
    val sharpen: Float,
    val saturation: Float,
    val warmth: Float,
    val chromaNoise: Float,
    val interlace: Float,
    val blockiness: Float,
    val tracking: Float,
    val wobble: Float,
    val isTimestampOrange: Boolean
)

enum class CamcorderPreset(val config: PresetConfig) {
    SONY_SX60(
        PresetConfig(
            name = "Sony SX60",
            presetId = 0,
            chromaBleed = 0.002f,
            sharpen = 0.35f,
            saturation = 1.25f,
            warmth = 0.6f,
            chromaNoise = 0.4f,
            interlace = 0.3f,
            blockiness = 0.3f,
            tracking = 0.0f,
            wobble = 0.0f,
            isTimestampOrange = false
        )
    ),
    VHS(
        PresetConfig(
            name = "VHS",
            presetId = 1,
            chromaBleed = 0.012f,
            sharpen = 0.1f,
            saturation = 1.4f,
            warmth = 0.8f,
            chromaNoise = 0.8f,
            interlace = 0.6f,
            blockiness = 0.1f,
            tracking = 0.8f,
            wobble = 0.6f,
            isTimestampOrange = true
        )
    ),
    HI8(
        PresetConfig(
            name = "Hi8",
            presetId = 2,
            chromaBleed = 0.006f,
            sharpen = 0.25f,
            saturation = 1.15f,
            warmth = 0.4f,
            chromaNoise = 0.6f,
            interlace = 0.4f,
            blockiness = 0.0f,
            tracking = 0.2f,
            wobble = 0.2f,
            isTimestampOrange = false
        )
    ),
    MINI_DV(
        PresetConfig(
            name = "MiniDV",
            presetId = 3,
            chromaBleed = 0.001f,
            sharpen = 0.5f,
            saturation = 1.3f,
            warmth = 0.3f,
            chromaNoise = 0.2f,
            interlace = 0.5f,
            blockiness = 0.5f,
            tracking = 0.0f,
            wobble = 0.0f,
            isTimestampOrange = false
        )
    )
}
