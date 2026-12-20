package vn.uit.healthos.core.designsystem.motion

import android.graphics.BlurMaskFilter
import android.graphics.RuntimeShader
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.BackdropEffectScope
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.runtimeShaderEffect
import com.kyant.backdrop.effects.vibrancy
import org.intellij.lang.annotations.Language
import vn.uit.healthos.core.designsystem.glass.GlassRendering
import vn.uit.healthos.core.designsystem.glass.GlassStyle
import vn.uit.healthos.core.designsystem.glass.GlassTintMode
import vn.uit.healthos.core.designsystem.glass.LocalGlassBackdrops
import vn.uit.healthos.core.designsystem.glass.LocalGlassColors
import vn.uit.healthos.core.designsystem.glass.LocalGlassLight
import vn.uit.healthos.core.designsystem.glass.LiveShape
import vn.uit.healthos.core.designsystem.glass.glassRendering
import vn.uit.healthos.core.designsystem.glass.glassSurface
import vn.uit.healthos.core.designsystem.theme.LocalReducedMotion
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Two capsules of glass merged with a smooth-min union, so they flow into each other through a liquid neck when they
 * are closer than about half of [blendRadius] (in pixels) and part like a drop when pulled apart. [first] and
 * [second] are the capsule bounds in this composable's local coordinates.
 *
 * On Android 13+ with full glass, one backdrop pass covers the whole box and an AGSL shader (ported from Kyant's
 * catalog SdfShader, with the texture replaced by the analytic union) masks, refracts, tints and lights it. The bounds
 * and blend are read inside the effect and draw lambdas, so moving the capsules redraws without recomposing.
 * On Android 10 to 12, or with reduced transparency, the two capsules and a pinched bridge whose width follows the
 * blend are combined into one path and drawn as ordinary glass; that path is rebuilt while drawing, so the fallback
 * does not recompose either.
 *
 * [content] is drawn on top, unclipped (icons or labels positioned over each capsule).
 */
@Composable
fun GlassMorphPair(
    first: () -> Rect,
    second: () -> Rect,
    blendRadius: () -> Float,
    modifier: Modifier = Modifier,
    style: GlassStyle = GlassStyle.Chrome,
    tint: Color = Color.Unspecified,
    backdrop: Backdrop? = LocalGlassBackdrops.current?.background,
    content: @Composable BoxScope.() -> Unit = {},
) {
    val rendering = glassRendering(backdrop)
    val glass = if (rendering == GlassRendering.Full && backdrop != null && SdfUnionShaderAvailable) {
        sdfUnionGlass(first, second, blendRadius, style, tint, backdrop)
    } else {
        val shape = remember(first, second, blendRadius) { LiveUnionShape(first, second, blendRadius) }
        Modifier.glassSurface(
            shape = shape,
            // The lens shader only understands rounded rectangles, so the merged path is frosted without it.
            style = style.copy(lensHeight = 0.dp, lensAmount = 0.dp),
            tint = tint,
            backdrop = backdrop,
            layerBlock = null,
            tintMode = GlassTintMode.Wash,
            exportedBackdrop = null,
            materialize = null,
        )
    }
    Box(modifier) {
        Box(Modifier.matchParentSize().then(glass))
        content()
    }
}

@Composable
private fun sdfUnionGlass(
    first: () -> Rect,
    second: () -> Rect,
    blendRadius: () -> Float,
    style: GlassStyle,
    tint: Color,
    backdrop: Backdrop,
): Modifier {
    val colors = LocalGlassColors.current
    val light = LocalGlassLight.current
    val baseFill = colors.fillFor(style.kind)
    val fill = if (tint.isSpecified) blendOver(baseFill, tint) else baseFill
    val shadowColor = colors.shadow
    val shadowRadiusPx = with(LocalDensity.current) { style.shadowRadius.toPx() }
    return remember(first, second, blendRadius, style, fill, shadowColor, shadowRadiusPx, backdrop, light) {
        // Cache Paint, BlurMaskFilter and RectF once per modifier instance; avoid per-frame Path.combine.
        val shadowPaint = if (shadowRadiusPx > 0f) {
            android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = shadowColor.toArgb()
                maskFilter = BlurMaskFilter(shadowRadiusPx / 2f, BlurMaskFilter.Blur.NORMAL)
            }
        } else {
            null
        }
        val rectA = android.graphics.RectF()
        val rectB = android.graphics.RectF()
        Modifier
            .drawBehind {
                val paint = shadowPaint ?: return@drawBehind
                val a = first()
                val b = second()
                drawIntoCanvas { canvas ->
                    val native = canvas.nativeCanvas
                    native.save()
                    native.translate(0f, shadowRadiusPx / 6f)
                    if (!a.isEmpty) {
                        rectA.set(a.left, a.top, a.right, a.bottom)
                        val rA = a.minDimension / 2f
                        native.drawRoundRect(rectA, rA, rA, paint)
                    }
                    if (!b.isEmpty) {
                        rectB.set(b.left, b.top, b.right, b.bottom)
                        val rB = b.minDimension / 2f
                        native.drawRoundRect(rectB, rB, rB, paint)
                    }
                    native.restore()
                }
            }
            .drawBackdrop(
                backdrop = backdrop,
                shape = { RectangleShape },
                effects = {
                    vibrancy()
                    blur(style.blur.toPx())
                    sdfUnion(
                        first = first(),
                        second = second(),
                        blendRadius = blendRadius(),
                        refractionHeight = max(style.lensHeight.toPx(), MinRefractionHeight.toPx()),
                        refractionAmount = max(style.lensAmount.toPx(), MinRefractionAmount.toPx()),
                        fill = fill,
                        rimAlpha = style.highlightAlpha * RimStrength,
                        rimWidth = RimWidth.toPx(),
                        lightAngle = light?.angle ?: DefaultLightAngle,
                    )
                },
                highlight = null,
                shadow = null,
            )
    }
}

/**
 * Applies the smooth-union glass shader to a backdrop effect chain: content outside the union of [first] and
 * [second] (bounds in the drawing node's local pixels, as capsules) becomes transparent, the edges refract, [fill] is
 * laid over and a specular rim follows [lightAngle] (degrees). No-op below Android 13.
 */
fun BackdropEffectScope.sdfUnion(
    first: Rect,
    second: Rect,
    blendRadius: Float,
    refractionHeight: Float,
    refractionAmount: Float,
    fill: Color,
    rimAlpha: Float,
    rimWidth: Float,
    lightAngle: Float,
) {
    val offset = -padding
    runtimeShaderEffect(SdfUnionShaderKey, SdfUnionShaderString, "content") {
        setFloatUniform("offset", offset, offset)
        setFloatUniform("rectA", first.left, first.top, first.right, first.bottom)
        setFloatUniform("rectB", second.left, second.top, second.right, second.bottom)
        setFloatUniform("radii", first.minDimension / 2f, second.minDimension / 2f)
        setFloatUniform("blend", blendRadius.coerceAtLeast(0f))
        setFloatUniform("refractionHeight", refractionHeight)
        setFloatUniform("refractionAmount", refractionAmount)
        setFloatUniform("fill", fill.red, fill.green, fill.blue, fill.alpha)
        setFloatUniform("rimAlpha", rimAlpha)
        setFloatUniform("rimWidth", rimWidth)
        setFloatUniform("lightAngle", lightAngle)
    }
}

/**
 * Union of two capsules joined by a neck whose bounds and blend are read when the outline is created (in the draw
 * phase), for the pre-Android 13 path: a running morph redraws the glass instead of recomposing it.
 */
internal class LiveUnionShape(
    private val first: () -> Rect,
    private val second: () -> Rect,
    private val blendRadius: () -> Float,
) : LiveShape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        Outline.Generic(unionPath(first(), second(), blendRadius()))

    override fun current(): Shape = UnionShape(first(), second(), blendRadius())
}

/** Outline of the union of two capsules joined by a neck at fixed bounds. */
internal class UnionShape(val first: Rect, val second: Rect, val blendRadius: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        Outline.Generic(unionPath(first, second, blendRadius))

    override fun equals(other: Any?): Boolean =
        other is UnionShape && other.first == first && other.second == second && other.blendRadius == blendRadius

    override fun hashCode(): Int = (first.hashCode() * 31 + second.hashCode()) * 31 + blendRadius.hashCode()
}

/**
 * Path of two capsules plus, while they are within the smooth-min reach, a bridge between their centres that pinches
 * in the middle to [sdfNeckHalfWidth]. Approximates the SDF union where no runtime shader is available.
 */
internal fun unionPath(first: Rect, second: Rect, blendRadius: Float): Path {
    val a = Path().apply { addRoundRect(capsule(first)) }
    val b = Path().apply { addRoundRect(capsule(second)) }
    var union = Path.combine(PathOperation.Union, a, b)
    val neck = sdfNeckHalfWidth(first, second, blendRadius)
    if (neck > 0f) {
        val from = first.center
        val to = second.center
        val length = (to - from).getDistance()
        if (length > 0f) {
            val dir = (to - from) / length
            val normal = Offset(-dir.y, dir.x)
            val end = min(first.minDimension, second.minDimension) / 2f * BridgeEndFraction
            val mid = (from + to) / 2f
            // A quadratic through the midpoint at +-neck: control = 2 * midpoint - average of the ends.
            val control = 2f * neck - end
            val bridge = Path().apply {
                moveTo(from.x + normal.x * end, from.y + normal.y * end)
                quadraticTo(mid.x + normal.x * control, mid.y + normal.y * control, to.x + normal.x * end, to.y + normal.y * end)
                lineTo(to.x - normal.x * end, to.y - normal.y * end)
                quadraticTo(mid.x - normal.x * control, mid.y - normal.y * control, from.x - normal.x * end, from.y - normal.y * end)
                close()
            }
            union = Path.combine(PathOperation.Union, union, bridge)
        }
    }
    return union
}

/** Shortest distance between the edges of two rectangles, 0 when they touch or overlap. */
fun rectGap(first: Rect, second: Rect): Float {
    val dx = max(0f, max(first.left - second.right, second.left - first.right))
    val dy = max(0f, max(first.top - second.bottom, second.top - first.bottom))
    return hypot(dx, dy)
}

/**
 * Half width of the neck joining two capsules under a quadratic smooth-min of radius [blendRadius]: the shapes only
 * join while their gap is under half the radius, and the neck thins like a drop (square-root profile) until it
 * breaks. Equal to the narrower capsule's half thickness (times the bridge end fraction) when they touch.
 */
fun sdfNeckHalfWidth(first: Rect, second: Rect, blendRadius: Float): Float {
    if (blendRadius <= 0f) return 0f
    val reach = blendRadius / 2f
    val gap = rectGap(first, second)
    if (gap >= reach) return 0f
    val end = min(first.minDimension, second.minDimension) / 2f * BridgeEndFraction
    return end * sqrt(1f - gap / reach)
}

private fun capsule(rect: Rect): RoundRect = RoundRect(rect, CornerRadius(rect.minDimension / 2f))

/**
 * Smooth-min SDF neck radius (in px) bridging a trigger and its morphing platter/menu at travel [progress]
 * (0 = at trigger, 1 = settled at destination). Ramps in briefly as the platter emerges, then shrinks smoothly to 0
 * as [progress] approaches 1, and returns 0 at rest (`<= 0` or `>= 1`) or when [reducedMotion] is true.
 */
fun morphNeckRadiusPx(
    progress: Float,
    maxRadiusPx: Float,
    reducedMotion: Boolean = false,
): Float {
    if (reducedMotion || maxRadiusPx <= 0f || progress <= 0f || progress >= 1f) return 0f
    val rampIn = smoothstep01(progress / NeckRampInEnd)
    val shrinkOut = 1f - smoothstep01((progress - NeckRampInEnd) / (NeckShrinkEnd - NeckRampInEnd))
    return maxRadiusPx * rampIn * shrinkOut
}

private fun smoothstep01(value: Float): Float {
    val t = value.coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

/**
 * Draws only the liquid SDF neck fillet bridging [trigger] and [platter] on Android 13+ with full glass, leaving
 * the trigger and platter interiors untouched. No-op below Android 13 or when glass rendering is not [GlassRendering.Full].
 */
@Composable
fun Modifier.sdfMorphNeck(
    trigger: () -> Rect?,
    platter: () -> Rect?,
    platterCornerRadiusPx: () -> Float,
    blendRadiusPx: () -> Float,
    density: () -> Float,
    style: GlassStyle = GlassStyle.Chrome,
    backdrop: Backdrop? = LocalGlassBackdrops.current?.background,
): Modifier {
    if (LocalReducedMotion.current) return this
    val rendering = glassRendering(backdrop)
    if (rendering != GlassRendering.Full || backdrop == null || !SdfNeckShaderAvailable) {
        return this
    }
    val colors = LocalGlassColors.current
    val light = LocalGlassLight.current
    val fill = colors.fillFor(style.kind)
    val blurPx = with(LocalDensity.current) { style.blur.toPx() }
    val refractionHeightPx = with(LocalDensity.current) { max(style.lensHeight.toPx(), MinRefractionHeight.toPx()) }
    val refractionAmountPx = with(LocalDensity.current) { max(style.lensAmount.toPx(), MinRefractionAmount.toPx()) }
    val rimWidthPx = with(LocalDensity.current) { RimWidth.toPx() }
    val rimAlpha = style.highlightAlpha * RimStrength

    val effect = remember(
        trigger, platter, platterCornerRadiusPx, blendRadiusPx, density,
        fill, blurPx, refractionHeightPx, refractionAmountPx, rimWidthPx, rimAlpha, light, backdrop,
    ) {
        Modifier.drawBackdrop(
            backdrop = backdrop,
            shape = { RectangleShape },
            effects = {
                val triggerRect = trigger() ?: Rect.Zero
                val platterRect = platter() ?: Rect.Zero
                val blend = blendRadiusPx()
                val d = density()
                vibrancy()
                blur(blurPx * d)
                sdfMorphNeckEffect(
                    trigger = triggerRect,
                    platter = platterRect,
                    triggerRadius = triggerRect.minDimension / 2f,
                    platterRadius = platterCornerRadiusPx(),
                    blendRadius = blend,
                    density = d,
                    refractionHeight = refractionHeightPx * d,
                    refractionAmount = refractionAmountPx * d,
                    fill = fill,
                    rimAlpha = rimAlpha,
                    rimWidth = rimWidthPx,
                    // Read tilt light angle inside effects so 30 Hz sensor updates never trigger recomposition.
                    lightAngle = light?.angle ?: DefaultLightAngle,
                )
            },
            onDrawBackdrop = { drawBackdrop ->
                if (blendRadiusPx() > 0f && density() > 0f && trigger() != null && platter() != null) {
                    drawBackdrop()
                }
            },
            highlight = null,
            shadow = null,
        )
    }
    return this.then(effect)
}

private fun BackdropEffectScope.sdfMorphNeckEffect(
    trigger: Rect,
    platter: Rect,
    triggerRadius: Float,
    platterRadius: Float,
    blendRadius: Float,
    density: Float,
    refractionHeight: Float,
    refractionAmount: Float,
    fill: Color,
    rimAlpha: Float,
    rimWidth: Float,
    lightAngle: Float,
) {
    val offset = -padding
    runtimeShaderEffect(SdfNeckShaderKey, SdfNeckShaderString, "content") {
        setFloatUniform("offset", offset, offset)
        setFloatUniform("rectA", trigger.left, trigger.top, trigger.right, trigger.bottom)
        setFloatUniform("rectB", platter.left, platter.top, platter.right, platter.bottom)
        setFloatUniform("radii", triggerRadius.coerceAtLeast(0f), platterRadius.coerceAtLeast(0f))
        setFloatUniform("blend", blendRadius.coerceAtLeast(0f))
        setFloatUniform("density", density.coerceIn(0f, 1f))
        setFloatUniform("refractionHeight", refractionHeight)
        setFloatUniform("refractionAmount", refractionAmount)
        setFloatUniform("fill", fill.red, fill.green, fill.blue, fill.alpha)
        setFloatUniform("rimAlpha", rimAlpha)
        setFloatUniform("rimWidth", rimWidth)
        setFloatUniform("lightAngle", lightAngle)
    }
}

private fun blendOver(base: Color, top: Color): Color {
    val a = top.alpha + base.alpha * (1f - top.alpha)
    if (a <= 0f) return Color.Transparent
    fun ch(b: Float, t: Float) = (t * top.alpha + b * base.alpha * (1f - top.alpha)) / a
    return Color(ch(base.red, top.red), ch(base.green, top.green), ch(base.blue, top.blue), a)
}

/**
 * True when the union shader compiled on this device (Android 13+). A driver that rejects it gets the path fallback
 * instead of a crash, and the reason is logged.
 */
private val SdfUnionShaderAvailable: Boolean by lazy {
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        compileRuntimeShader("SdfUnionShader", SdfUnionShaderString)
}

private val SdfNeckShaderAvailable: Boolean by lazy {
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        compileRuntimeShader("SdfNeckShader", SdfNeckShaderString)
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun compileRuntimeShader(tag: String, source: String): Boolean = try {
    RuntimeShader(source)
    true
} catch (e: IllegalArgumentException) {
    Log.e(tag, "Runtime shader rejected, using fallback", e)
    false
}

private const val SdfUnionShaderKey = "HealthOsSdfUnion"
private const val SdfNeckShaderKey = "HealthOsSdfNeck"
private const val NeckRampInEnd = 0.12f
private const val NeckShrinkEnd = 0.92f
private const val BridgeEndFraction = 0.9f
private const val RimStrength = 0.55f
private const val DefaultLightAngle = 45f
private val RimWidth = 1.5.dp
private val MinRefractionHeight = 12.dp
private val MinRefractionAmount = 12.dp

/**
 * Smooth-min union of two rounded boxes. Based on Kyant's catalog SdfShader (refraction from the SDF normal with a
 * circular edge profile, bevel lighting from the light direction), with the SDF computed analytically instead of
 * sampled from a texture.
 */
@Language("AGSL")
private const val SdfUnionShaderString = """
uniform shader content;

uniform float2 offset;
uniform float4 rectA;
uniform float4 rectB;
uniform float2 radii;
uniform float blend;
uniform float refractionHeight;
uniform float refractionAmount;
uniform float4 fill;
uniform float rimAlpha;
uniform float rimWidth;
uniform float lightAngle;

float sdRoundBox(float2 p, float4 r, float radius) {
    float2 c = (r.xy + r.zw) * 0.5;
    float2 h = (r.zw - r.xy) * 0.5;
    float2 q = abs(p - c) - h + radius;
    return min(max(q.x, q.y), 0.0) + length(max(q, 0.0)) - radius;
}

float smin(float a, float b, float k) {
    if (k <= 0.0) {
        return min(a, b);
    }
    float h = max(k - abs(a - b), 0.0) / k;
    return min(a, b) - h * h * k * 0.25;
}

float scene(float2 p) {
    return smin(sdRoundBox(p, rectA, radii.x), sdRoundBox(p, rectB, radii.y), blend);
}

float circleMap(float x) {
    return 1.0 - sqrt(1.0 - x * x);
}

half4 main(float2 coord) {
    float2 p = coord + offset;
    float sd = scene(p);
    if (sd > 1.0) {
        return half4(0.0);
    }
    float coverage = clamp(0.5 - sd, 0.0, 1.0);

    float2 grad = float2(
        scene(p + float2(1.0, 0.0)) - scene(p - float2(1.0, 0.0)),
        scene(p + float2(0.0, 1.0)) - scene(p - float2(0.0, 1.0))
    );
    float gl = length(grad);
    float2 normal = gl > 0.0001 ? grad / gl : float2(0.0);

    float depth = max(-sd, 0.0);
    float edge = refractionHeight > 0.0 ? 1.0 - min(1.0, depth / refractionHeight) : 0.0;
    float intensity = circleMap(edge);
    float2 refractedCoord = coord - intensity * refractionAmount * normal;

    half4 color = content.eval(refractedCoord);
    color.rgb = mix(color.rgb, half3(fill.rgb), half(fill.a));
    color.a = mix(color.a, 1.0, half(fill.a));

    float rad = lightAngle * 3.1415926 / 180.0;
    float2 lightDir = float2(cos(rad), sin(rad));
    float bevel = clamp(dot(normal, lightDir), 0.0, 1.0);
    color.rgb *= 1.0 + 0.5 * intensity * bevel;
    float rim = 1.0 - smoothstep(0.0, rimWidth, depth);
    float facing = abs(dot(normal, lightDir));
    color.rgb += half3(rimAlpha * rim * (0.3 + 0.7 * facing));
    color.rgb = min(color.rgb, half3(color.a));

    return color * coverage;
}
"""

@Language("AGSL")
private const val SdfNeckShaderString = """
uniform shader content;

uniform float2 offset;
uniform float4 rectA;
uniform float4 rectB;
uniform float2 radii;
uniform float blend;
uniform float density;
uniform float refractionHeight;
uniform float refractionAmount;
uniform float4 fill;
uniform float rimAlpha;
uniform float rimWidth;
uniform float lightAngle;

float sdRoundBox(float2 p, float4 r, float radius) {
    float2 c = (r.xy + r.zw) * 0.5;
    float2 h = (r.zw - r.xy) * 0.5;
    float maxR = min(h.x, h.y);
    float rad = clamp(radius, 0.0, maxR);
    float2 q = abs(p - c) - h + rad;
    return min(max(q.x, q.y), 0.0) + length(max(q, 0.0)) - rad;
}

float smin(float a, float b, float k) {
    if (k <= 0.0) {
        return min(a, b);
    }
    float h = max(k - abs(a - b), 0.0) / k;
    return min(a, b) - h * h * k * 0.25;
}

float scene(float2 p) {
    return smin(sdRoundBox(p, rectA, radii.x), sdRoundBox(p, rectB, radii.y), blend);
}

float circleMap(float x) {
    return 1.0 - sqrt(1.0 - x * x);
}

half4 main(float2 coord) {
    if (blend <= 0.0 || density <= 0.0) {
        return half4(0.0);
    }
    float2 p = coord + offset;
    float dA = sdRoundBox(p, rectA, radii.x);
    float dB = sdRoundBox(p, rectB, radii.y);
    if (dA < -1.0 || dB < -1.0) {
        return half4(0.0);
    }
    float sd = smin(dA, dB, blend);
    if (sd > 1.0) {
        return half4(0.0);
    }
    float outsideA = clamp(dA + 1.0, 0.0, 1.0);
    float outsideB = clamp(dB + 1.0, 0.0, 1.0);
    float coverage = clamp(0.5 - sd, 0.0, 1.0) * outsideA * outsideB;
    if (coverage <= 0.001) {
        return half4(0.0);
    }

    float2 grad = float2(
        scene(p + float2(1.0, 0.0)) - scene(p - float2(1.0, 0.0)),
        scene(p + float2(0.0, 1.0)) - scene(p - float2(0.0, 1.0))
    );
    float gl = length(grad);
    float2 normal = gl > 0.0001 ? grad / gl : float2(0.0);

    float depth = max(-sd, 0.0);
    float edge = refractionHeight > 0.0 ? 1.0 - min(1.0, depth / refractionHeight) : 0.0;
    float intensity = circleMap(edge);
    float2 refractedCoord = coord - intensity * refractionAmount * normal;

    half4 color = content.eval(refractedCoord);
    color.rgb = mix(color.rgb, half3(fill.rgb), half(fill.a * density));
    color.a = mix(color.a, 1.0, half(fill.a * density));

    float rad = lightAngle * 3.1415926 / 180.0;
    float2 lightDir = float2(cos(rad), sin(rad));
    float bevel = clamp(dot(normal, lightDir), 0.0, 1.0);
    color.rgb *= 1.0 + 0.5 * intensity * bevel;
    float rim = 1.0 - smoothstep(0.0, rimWidth, depth);
    float facing = abs(dot(normal, lightDir));
    color.rgb += half3(rimAlpha * density * rim * (0.3 + 0.7 * facing));
    color.rgb = min(color.rgb, half3(color.a));

    return color * (coverage * density);
}
"""
