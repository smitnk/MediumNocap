package com.smitnk.easymocap.core.stickfigure

/**
 * Built-in visual themes for 2D and 3D Stick Figure rendering.
 *
 * Colors are stored as 32-bit ARGB integers (`0xAARRGGBB`) so they work identically
 * on Android Canvas, OpenGL ES 3.0, and pure-JVM unit tests.
 */
enum class StickFigureTheme(
    val displayName: String,
    val backgroundColor: Int,
    val lineColor: Int,
    val headColor: Int,
    val jointColor: Int,
    val leftLimbColor: Int,
    val rightLimbColor: Int
) {
    /** Classic black ink stick figure on crisp white paper. */
    CLASSIC_WHITE(
        displayName = "Classic White",
        backgroundColor = 0xFFFFFFFF.toInt(),
        lineColor = 0xFF111111.toInt(),
        headColor = 0xFF111111.toInt(),
        jointColor = 0xFF222222.toInt(),
        leftLimbColor = 0xFF1565C0.toInt(),
        rightLimbColor = 0xFFC62828.toInt()
    ),

    /** Neon cyan and magenta stick figure on deep dark slate. */
    DARK_NEON(
        displayName = "Dark Neon",
        backgroundColor = 0xFF0F172A.toInt(),
        lineColor = 0xFF00E5FF.toInt(),
        headColor = 0xFFFF2A85.toInt(),
        jointColor = 0xFFFFFFFF.toInt(),
        leftLimbColor = 0xFF00E5FF.toInt(),
        rightLimbColor = 0xFFFF2A85.toInt()
    ),

    /** Technical white linework on architectural blueprint blue. */
    BLUEPRINT(
        displayName = "Blueprint",
        backgroundColor = 0xFF0D47A1.toInt(),
        lineColor = 0xFFFFFFFF.toInt(),
        headColor = 0xFFFFFFFF.toInt(),
        jointColor = 0xFFBBDEFB.toInt(),
        leftLimbColor = 0xFF81D4FA.toInt(),
        rightLimbColor = 0xFFFFF59D.toInt()
    ),

    /** EasyMocap-inspired color-coded left (blue), right (red), and torso (green) limbs. */
    EASYMOCAP_COLOR(
        displayName = "EasyMocap Color",
        backgroundColor = 0xFF121212.toInt(),
        lineColor = 0xFF4CAF50.toInt(),
        headColor = 0xFFFFEB3B.toInt(),
        jointColor = 0xFFFFFFFF.toInt(),
        leftLimbColor = 0xFF2196F3.toInt(),
        rightLimbColor = 0xFFFF5252.toInt()
    ),

    /** High-contrast bright yellow and cyan stick figure over transparent video overlay. */
    OVERLAY_TRANSPARENT(
        displayName = "Video Overlay",
        backgroundColor = 0x00000000,
        lineColor = 0xFFFFEA00.toInt(),
        headColor = 0xFF00E5FF.toInt(),
        jointColor = 0xFFFFFFFF.toInt(),
        leftLimbColor = 0xFF00E5FF.toInt(),
        rightLimbColor = 0xFFFFEA00.toInt()
    )
}

/**
 * Rendering style configuration shared by 2D Canvas and 3D OpenGL Stick Figure engines.
 */
data class StickFigureStyle(
    val theme: StickFigureTheme = StickFigureTheme.CLASSIC_WHITE,
    val strokeWidthPx: Float = 10f,
    val headRadiusScale: Float = 1.0f,
    val drawHeadCircle: Boolean = true,
    val fillHead: Boolean = false,
    val drawJointDots: Boolean = true,
    val jointDotRadiusScale: Float = 0.7f,
    val useLeftRightColors: Boolean = false,
    val minConfidence: Float = 0.15f,
    val onionSkinFrames: Int = 0,
    val drawShadow: Boolean = true,
    val limbRadius3D: Float = 0.022f
)

internal enum class LimbSide {
    LEFT,
    RIGHT,
    CENTER
}

internal fun resolveLimbColor(side: LimbSide, style: StickFigureStyle): Int {
    val colorizeSides = style.useLeftRightColors || style.theme == StickFigureTheme.EASYMOCAP_COLOR
    if (!colorizeSides) return style.theme.lineColor
    return when (side) {
        LimbSide.LEFT -> style.theme.leftLimbColor
        LimbSide.RIGHT -> style.theme.rightLimbColor
        LimbSide.CENTER -> style.theme.lineColor
    }
}

internal fun argbToRgbFloats(argb: Int): Triple<Float, Float, Float> {
    val r = ((argb ushr 16) and 0xFF) / 255f
    val g = ((argb ushr 8) and 0xFF) / 255f
    val b = (argb and 0xFF) / 255f
    return Triple(r, g, b)
}

internal fun applyAlpha(argb: Int, alphaFactor: Float): Int {
    val origAlpha = (argb ushr 24) and 0xFF
    val newAlpha = (origAlpha * alphaFactor.coerceIn(0f, 1f)).toInt().coerceIn(0, 255)
    return (newAlpha shl 24) or (argb and 0x00FFFFFF)
}
