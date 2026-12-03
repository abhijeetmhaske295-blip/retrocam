package com.example.retrocam

enum class CamcorderAspectRatio(
    val label: String,
    val widthRatio: Float,
    val heightRatio: Float
) {
    RATIO_16_9("16:9", 16f, 9f),
    RATIO_4_3("4:3", 4f, 3f),
    RATIO_1_1("1:1", 1f, 1f),
    RATIO_4_5("4:5", 4f, 5f),
    RATIO_2_3("2:3", 2f, 3f);

    fun getDimensions(isLandscape: Boolean): Pair<Int, Int> {
        return when (this) {
            RATIO_16_9 -> if (isLandscape) Pair(1280, 720) else Pair(720, 1280)
            RATIO_4_3 -> if (isLandscape) Pair(960, 720) else Pair(720, 960)
            RATIO_1_1 -> Pair(720, 720)
            RATIO_4_5 -> if (isLandscape) Pair(900, 720) else Pair(720, 900)
            RATIO_2_3 -> if (isLandscape) Pair(1080, 720) else Pair(720, 1080)
        }
    }
}
