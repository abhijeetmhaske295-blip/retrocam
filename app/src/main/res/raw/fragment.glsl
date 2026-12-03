#extension GL_OES_EGL_image_external : require
precision mediump float;

varying vec2 vTextureCoord;
uniform samplerExternalOES uTexture;

uniform int uPreset;
uniform float uTime;
uniform vec2 uResolution;
uniform float uChromaBleed;
uniform float uSharpen;
uniform float uSaturation;
uniform float uWarmth;
uniform float uChromaNoise;
uniform float uInterlace;
uniform float uBlockiness;
uniform float uTracking;
uniform float uWobble;
uniform float uExposure;

float rand(vec2 co) {
    return fract(sin(dot(co.xy, vec2(12.9898, 78.233))) * 43758.5453);
}

vec3 rgb2yuv(vec3 c) {
    return vec3(
        0.299 * c.r + 0.587 * c.g + 0.114 * c.b,
        -0.14713 * c.r - 0.28886 * c.g + 0.436 * c.b,
        0.615 * c.r - 0.51499 * c.g - 0.08701 * c.b
    );
}

vec3 yuv2rgb(vec3 yuv) {
    return vec3(
        yuv.x + 1.13983 * yuv.z,
        yuv.x - 0.39465 * yuv.y - 0.58060 * yuv.z,
        yuv.x + 2.03211 * yuv.y
    );
}

void main() {
    vec2 uv = vTextureCoord;

    // VHS Wobble & Tracking distortion
    if (uWobble > 0.0) {
        float wobbleOffset = sin(uv.y * 60.0 + uTime * 25.0) * 0.002 * uWobble;
        wobbleOffset += (rand(vec2(uTime, uv.y)) - 0.5) * 0.0015 * uWobble;
        uv.x += wobbleOffset;
    }

    if (uTracking > 0.0) {
        float trackingY = fract(uTime * 0.2);
        float dist = abs(uv.y - trackingY);
        if (dist < 0.08) {
            float strength = (1.0 - dist / 0.08) * uTracking;
            uv.x += (rand(vec2(uv.y, uTime)) - 0.5) * 0.03 * strength;
        }
    }

    vec2 pixelSize = 1.0 / uResolution;
    vec2 lowResUv = floor(uv * uResolution) * pixelSize;

    vec4 baseColor = texture2D(uTexture, lowResUv);
    vec3 color = baseColor.rgb;

    // Chroma softness / Bleed
    if (uChromaBleed > 0.0) {
        vec3 yuvCenter = rgb2yuv(color);
        vec3 colorOffset1 = texture2D(uTexture, lowResUv + vec2(pixelSize.x * 2.0 * uChromaBleed, 0.0)).rgb;
        vec3 colorOffset2 = texture2D(uTexture, lowResUv - vec2(pixelSize.x * 2.0 * uChromaBleed, 0.0)).rgb;
        vec3 yuv1 = rgb2yuv(colorOffset1);
        vec3 yuv2 = rgb2yuv(colorOffset2);
        vec2 blurredChroma = (yuvCenter.yz * 0.5) + (yuv1.yz * 0.25) + (yuv2.yz * 0.25);
        color = yuv2rgb(vec3(yuvCenter.x, blurredChroma));
    }

    // Oversharpen halos around edges
    if (uSharpen > 0.0) {
        vec3 top    = texture2D(uTexture, lowResUv + vec2(0.0, pixelSize.y)).rgb;
        vec3 bottom = texture2D(uTexture, lowResUv - vec2(0.0, pixelSize.y)).rgb;
        vec3 left   = texture2D(uTexture, lowResUv - vec2(pixelSize.x, 0.0)).rgb;
        vec3 right  = texture2D(uTexture, lowResUv + vec2(pixelSize.x, 0.0)).rgb;
        vec3 laplacian = 4.0 * color - (top + bottom + left + right);
        color += uSharpen * laplacian;
    }

    // Auto-exposure breathing
    color *= uExposure;

    // Warm tint & Color Grading
    if (uWarmth != 0.0) {
        color.r *= (1.0 + 0.07 * uWarmth);
        color.g *= (1.0 + 0.02 * uWarmth);
        color.b *= (1.0 - 0.09 * uWarmth);
    }

    // Saturation adjustment
    float luma = dot(color, vec3(0.299, 0.587, 0.114));
    color = mix(vec3(luma), color, uSaturation);

    // Crushed blacks & Clipped highlights
    color = smoothstep(vec3(0.02), vec3(0.97), color);

    // Colored Chroma Noise in Shadows
    if (uChromaNoise > 0.0 && luma < 0.45) {
        float shadowMask = (1.0 - smoothstep(0.0, 0.45, luma));
        vec3 noise = vec3(
            rand(lowResUv + vec2(uTime * 0.1, 0.1)),
            rand(lowResUv + vec2(uTime * 0.2, 0.2)),
            rand(lowResUv + vec2(uTime * 0.3, 0.3))
        ) - 0.5;
        color += noise * shadowMask * uChromaNoise * 0.12;
    }

    // MPEG-2 8x8 block banding in dark areas
    if (uBlockiness > 0.0 && luma < 0.4) {
        vec2 blockUv = floor(uv * uResolution / 8.0) * 8.0 / uResolution;
        vec3 blockColor = texture2D(uTexture, blockUv).rgb;
        float blockLuma = dot(blockColor, vec3(0.299, 0.587, 0.114));
        float blockStep = floor(blockLuma * 16.0) / 16.0;
        color = mix(color, vec3(blockStep), uBlockiness * 0.25 * (1.0 - luma * 2.0));
    }

    // Subtle Interlace Line Darkening
    if (uInterlace > 0.0) {
        float scanline = sin(uv.y * uResolution.y * 3.14159);
        if (scanline > 0.0) {
            color *= (1.0 - 0.07 * uInterlace);
        }
    }

    gl_FragColor = vec4(clamp(color, 0.0, 1.0), 1.0);
}
