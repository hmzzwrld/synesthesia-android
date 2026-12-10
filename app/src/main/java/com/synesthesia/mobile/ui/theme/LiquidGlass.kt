package com.synesthesia.mobile.ui.theme

import android.graphics.RenderEffect as AndroidRenderEffect
import android.graphics.RuntimeShader
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.remember
import dev.chrisbanes.haze.HazeInputScale
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeChild

/** Global glass switch. Snapshot state, so every surface that reads it recomposes when it flips. */
object GlassPrefs {
    var enabled by mutableStateOf(true)
}

/** Applies [block] only while glass is ON; in flat mode the modifier chain is left untouched. */
inline fun Modifier.glassOnly(block: Modifier.() -> Modifier): Modifier =
    if (GlassPrefs.enabled) block() else this

/** Haze backdrop blur when glass is ON, a plain opaque flat panel when OFF. */
fun Modifier.glassBackdrop(state: HazeState, blur: Dp, noise: Float): Modifier =
    if (!GlassPrefs.enabled) {
        this.background(Color(0xFF181624).copy(alpha = 0.96f))
    } else {
        this.hazeChild(state = state) {
            blurRadius = blur
            backgroundColor = Color.Transparent
            noiseFactor = noise
            // Downsampled capture is deliberate: it keeps the backdrop cost bounded on mid-range GPUs.
            inputScale = HazeInputScale.Fixed(0.66f)
        }
    }

/*
 * Edge-focused liquid lens for Android 13+.
 *
 * The backdrop itself is supplied by Haze. This shader only adds the optical layer:
 * seven nearby spectral samples, a rounded-rectangle meniscus, a restrained directional
 * rim highlight and subtle static grain. The center exits early, so the expensive samples
 * are evaluated only near the glass boundary. Older Android versions retain the Haze/tint
 * material without the AGSL lens.
 */
private const val EDGE_AGSL = """
uniform shader content;
uniform float2 size;
uniform float radius;
uniform float strength;
uniform float dispersion;
uniform float grain;

float hash21(float2 p) {
    return fract(sin(dot(p, float2(12.9898, 78.233))) * 43758.5453);
}

half4 main(float2 p) {
    half4 base = content.eval(p);
    float2 center = size * 0.5;
    float2 q = abs(p - center) - (center - float2(radius));
    float sd = length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - radius;

    // Keep the lens concentrated around the silhouette; the inner surface stays optically calm.
    float edge = 1.0 - clamp(max(-sd, 0.0) / 27.0, 0.0, 1.0);
    if (edge <= 0.002) {
        return base;
    }

    float2 side = sign(p - center);
    float2 normal;
    if (q.x > 0.0 && q.y > 0.0) {
        normal = normalize(max(q, float2(0.0))) * side;
    } else if (q.x > q.y) {
        normal = float2(side.x, 0.0);
    } else {
        normal = float2(0.0, side.y);
    }

    float lens = edge * edge;
    float2 offset = normal * strength * lens;
    float spread = dispersion;

    // Seven close samples form a restrained red-to-violet dispersion band.
    half4 s0 = content.eval(p - offset * (1.0 - spread * 0.42));
    half4 s1 = content.eval(p - offset * (1.0 - spread * 0.28));
    half4 s2 = content.eval(p - offset * (1.0 - spread * 0.14));
    half4 s3 = content.eval(p - offset);
    half4 s4 = content.eval(p - offset * (1.0 + spread * 0.14));
    half4 s5 = content.eval(p - offset * (1.0 + spread * 0.28));
    half4 s6 = content.eval(p - offset * (1.0 + spread * 0.42));

    half3 spectral = half3(
        s0.r * 0.58 + s1.r * 0.42,
        s2.g * 0.25 + s3.g * 0.50 + s4.g * 0.25,
        s5.b * 0.42 + s6.b * 0.58
    );
    half3 rgb = base.rgb + (spectral - base.rgb) * (lens * 0.76);

    // Directional specular rim plus a softer inner reflection.
    float light = max(dot(normal, normalize(float2(-0.68, -0.74))), 0.0);
    float rim = exp(-abs(sd + 0.8) * 0.72);
    float innerRim = exp(-abs(sd + 3.6) * 0.34);
    float highlight = rim * (0.12 + 0.22 * light) + innerRim * 0.035;

    // Screen-space grain is stable (not animated) and intentionally almost invisible.
    float micrograin = (hash21(floor(p)) - 0.5) * grain * edge;
    rgb += half3(highlight + micrograin);
    return half4(rgb, base.a);
}
"""

/**
 * Adds the optical edge to a Haze-backed glass surface.
 *
 * Keep [strengthDp] modest on mid-range devices. The seven shader taps run only within the
 * outer 27dp lens band; the center returns the already-composited backdrop without resampling.
 */
fun Modifier.liquidEdge(
    cornerRadius: Dp? = null,
    strengthDp: Float = 7f,
    dispersionStrength: Float = 0.34f,
    grainStrength: Float = 0.010f
): Modifier {
    if (!GlassPrefs.enabled || Build.VERSION.SDK_INT < 33) return this
    return composed {
        var size by remember { mutableStateOf(IntSize.Zero) }
        val density = LocalDensity.current
        val shader = remember { RuntimeShader(EDGE_AGSL) }
        this
            .onSizeChanged { size = it }
            .graphicsLayer {
                if (size.width > 0 && size.height > 0) {
                    val r = cornerRadius?.toPx() ?: (minOf(size.width, size.height) / 2f)
                    shader.setFloatUniform("size", size.width.toFloat(), size.height.toFloat())
                    shader.setFloatUniform("radius", r.coerceAtMost(minOf(size.width, size.height) / 2f))
                    shader.setFloatUniform("strength", strengthDp * density.density)
                    shader.setFloatUniform("dispersion", dispersionStrength.coerceIn(0f, 1f))
                    shader.setFloatUniform("grain", grainStrength.coerceIn(0f, 0.04f))
                    renderEffect = AndroidRenderEffect.createRuntimeShaderEffect(shader, "content").asComposeRenderEffect()
                }
            }
    }
}

/** Applies [block] only while glass is OFF (flat mode). */
inline fun Modifier.flatOnly(block: Modifier.() -> Modifier): Modifier =
    if (!GlassPrefs.enabled) block() else this
