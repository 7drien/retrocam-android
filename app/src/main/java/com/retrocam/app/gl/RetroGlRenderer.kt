package com.retrocam.app.gl

import android.content.Context
import android.graphics.Bitmap
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.GLUtils
import com.retrocam.app.model.AspectMode
import com.retrocam.app.model.InstagramFilter
import com.retrocam.app.model.RetroSettings
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * OpenGL ES 3.0 hardware-accelerated shader renderer for both 2D photos and
 * live zero-copy SurfaceTexture video streams (< 1ms per frame).
 */
class RetroGlRenderer(private val context: Context) {

    companion object {
        private const val LUT_SIZE = 33
        private const val LUT_BYTES = LUT_SIZE * LUT_SIZE * LUT_SIZE * 4

        private const val VERTEX_SHADER = """#version 300 es
layout(location = 0) in vec2 aPos;
layout(location = 1) in vec2 aTex;
uniform mat4 uTexMatrix;
out vec2 vTexCoord;
out vec2 vScreenUv;
void main() {
    gl_Position = vec4(aPos, 0.0, 1.0);
    vScreenUv = aPos * 0.5 + 0.5;
    vec4 t = uTexMatrix * vec4(aTex, 0.0, 1.0);
    vTexCoord = t.xy;
}
"""

        private fun buildFragmentShader(isOes: Boolean): String {
            val samplerDecl = if (isOes) {
                "#extension GL_OES_EGL_image_external_require : require\nprecision highp float;\nprecision highp sampler3D;\nuniform samplerExternalOES uSourceTex;"
            } else {
                "precision highp float;\nprecision highp sampler3D;\nuniform sampler2D uSourceTex;"
            }
            return """#version 300 es
$samplerDecl
uniform sampler3D uLutTex;
uniform int uUseLut;
uniform float uIntensity;
uniform float uContrast;
uniform float uSaturation;
uniform vec3 uWhiteBalance;
uniform float uSharpen;
uniform float uCaShift;
uniform float uBloomOpacity;
uniform float uBloomPurple;
uniform float uVignette;
uniform float uGrain;
uniform float uTimeSeed;
uniform float uWhiteBorder;
uniform float uSplitPos;
uniform vec2 uTexelSize;
uniform vec2 uCropScale;

in vec2 vTexCoord;
in vec2 vScreenUv;
out vec4 fragColor;

float hash12(vec2 p) {
    vec3 p3 = fract(vec3(p.xyx) * 0.1031);
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z) - 0.5;
}

void main() {
    // Aspect crop mapped around center
    vec2 centered = (vTexCoord - 0.5) * uCropScale + 0.5;

    // Optional white Polaroid border
    if (uWhiteBorder > 0.5) {
        vec2 edge = abs(vScreenUv - 0.5) * 2.0;
        if (edge.x > 0.94 || edge.y > 0.94) {
            fragColor = vec4(1.0, 1.0, 1.0, 1.0);
            return;
        }
        centered = (centered - 0.5) / 0.94 + 0.5;
    }

    vec3 orig = texture(uSourceTex, clamp(centered, 0.0, 1.0)).rgb;

    // Interactive Before / After split wipe
    if (vScreenUv.x < uSplitPos) {
        fragColor = vec4(orig, 1.0);
        return;
    }

    vec2 normPos = (vScreenUv - 0.5) * 2.0;
    float r2 = dot(normPos, normPos);

    // 1. Subtle lateral chromatic aberration near corners
    vec3 col = orig;
    if (uCaShift > 0.01 && r2 > 0.15) {
        vec2 offset = normPos * uCaShift * r2 * uTexelSize * 0.6;
        col.r = texture(uSourceTex, clamp(centered + offset, 0.0, 1.0)).r;
        col.b = texture(uSourceTex, clamp(centered - offset, 0.0, 1.0)).b;
    }

    // 2. Early Apple ISP micro-sharpen / softness
    if (abs(uSharpen) > 0.01) {
        vec3 n = texture(uSourceTex, clamp(centered + vec2(0.0, uTexelSize.y), 0.0, 1.0)).rgb;
        vec3 s = texture(uSourceTex, clamp(centered - vec2(0.0, uTexelSize.y), 0.0, 1.0)).rgb;
        vec3 e = texture(uSourceTex, clamp(centered + vec2(uTexelSize.x, 0.0), 0.0, 1.0)).rgb;
        vec3 w = texture(uSourceTex, clamp(centered - vec2(uTexelSize.x, 0.0), 0.0, 1.0)).rgb;
        vec3 avg = 0.25 * (n + s + e + w);
        col = clamp(col + (col - avg) * uSharpen, 0.0, 1.0);
    }

    // 3. Contrast, white balance & saturation
    col = clamp(((col - 0.5) * uContrast + 0.5) * uWhiteBalance, 0.0, 1.0);
    float lum = dot(col, vec3(0.299, 0.587, 0.114));
    col = clamp(mix(vec3(lum), col, uSaturation), 0.0, 1.0);

    // 4. Fast 4-tap highlight bloom + iPhone 5 purple halation
    if (uBloomOpacity > 0.005) {
        vec2 d = uTexelSize * 4.5;
        vec3 b0 = texture(uSourceTex, clamp(centered + vec2(d.x, d.y), 0.0, 1.0)).rgb;
        vec3 b1 = texture(uSourceTex, clamp(centered + vec2(-d.x, d.y), 0.0, 1.0)).rgb;
        vec3 b2 = texture(uSourceTex, clamp(centered + vec2(d.x, -d.y), 0.0, 1.0)).rgb;
        vec3 b3 = texture(uSourceTex, clamp(centered + vec2(-d.x, -d.y), 0.0, 1.0)).rgb;
        vec3 bAvg = 0.25 * (b0 + b1 + b2 + b3);
        float bLum = dot(bAvg, vec3(0.299, 0.587, 0.114));
        float hi = max(0.0, bLum - 0.55) * 2.2;
        vec3 tint = vec3(1.0 + uBloomPurple * 0.35, 1.0 - uBloomPurple * 0.20, 1.0 + uBloomPurple * 0.45);
        col = clamp(col + bAvg * hi * uBloomOpacity * tint, 0.0, 1.0);
    }

    // 5. Hardware 3D LUT trilinear lookup
    if (uUseLut == 1 && uIntensity > 0.005) {
        // Map [0..1] to texel centers [0.5/33 .. 32.5/33]
        vec3 lutCoord = (col * 32.0 + 0.5) / 33.0;
        vec3 graded = texture(uLutTex, lutCoord).rgb;
        col = mix(col, graded, uIntensity);
    }

    // 6. Optical radial vignette
    if (uVignette > 0.005) {
        float vig = clamp(1.0 - uVignette * r2 * 0.52, 0.08, 1.0);
        col *= vig;
    }

    // 7. Shadow-weighted sensor grain
    if (uGrain > 0.001) {
        float cLum = dot(col, vec3(0.299, 0.587, 0.114));
        float shadowW = 1.35 - cLum * 0.75;
        float n = hash12(vScreenUv * 1000.0 + uTimeSeed) * uGrain * shadowW;
        col = clamp(col + vec3(n), 0.0, 1.0);
    }

    fragColor = vec4(col, 1.0);
}
"""
        }
    }

    private var program2D = 0
    private var programOes = 0
    private var quadBuffer: FloatBuffer
    private val lutCache = HashMap<String, Int>()
    private var photoTexId = 0

    init {
        val verts = floatArrayOf(
            -1f, -1f, 0f, 1f,
             1f, -1f, 1f, 1f,
            -1f,  1f, 0f, 0f,
             1f,  1f, 1f, 0f,
        )
        quadBuffer = ByteBuffer.allocateDirect(verts.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .put(verts)
        quadBuffer.position(0)
    }

    fun initGl() {
        program2D = createProgram(VERTEX_SHADER, buildFragmentShader(isOes = false))
        programOes = createProgram(VERTEX_SHADER, buildFragmentShader(isOes = true))
        val tex = IntArray(1)
        GLES30.glGenTextures(1, tex, 0)
        photoTexId = tex[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, photoTexId)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
    }

    fun uploadPhoto(bitmap: Bitmap) {
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, photoTexId)
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bitmap, 0)
    }

    fun draw2D(
        viewportW: Int,
        viewportH: Int,
        srcW: Int,
        srcH: Int,
        settings: RetroSettings,
        texMatrix: FloatArray,
        timeSeed: Float = 0.0f,
    ) {
        drawInternal(
            isOes = false,
            texId = photoTexId,
            viewportW = viewportW,
            viewportH = viewportH,
            srcW = srcW,
            srcH = srcH,
            settings = settings,
            texMatrix = texMatrix,
            timeSeed = timeSeed,
        )
    }

    fun drawOes(
        oesTexId: Int,
        viewportW: Int,
        viewportH: Int,
        srcW: Int,
        srcH: Int,
        settings: RetroSettings,
        texMatrix: FloatArray,
        timeSeed: Float = 0.0f,
    ) {
        drawInternal(
            isOes = true,
            texId = oesTexId,
            viewportW = viewportW,
            viewportH = viewportH,
            srcW = srcW,
            srcH = srcH,
            settings = settings,
            texMatrix = texMatrix,
            timeSeed = timeSeed,
        )
    }

    private fun drawInternal(
        isOes: Boolean,
        texId: Int,
        viewportW: Int,
        viewportH: Int,
        srcW: Int,
        srcH: Int,
        settings: RetroSettings,
        texMatrix: FloatArray,
        timeSeed: Float,
    ) {
        GLES30.glViewport(0, 0, viewportW, viewportH)
        GLES30.glClearColor(0.945f, 0.961f, 0.976f, 1.0f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)

        val prog = if (isOes) programOes else program2D
        if (prog == 0) return
        GLES30.glUseProgram(prog)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(if (isOes) GLES11Ext.GL_TEXTURE_EXTERNAL_OES else GLES30.GL_TEXTURE_2D, texId)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(prog, "uSourceTex"), 0)

        val useLut = settings.filter.hasLut && settings.filterIntensity > 0.5f
        GLES30.glUniform1i(GLES30.glGetUniformLocation(prog, "uUseLut"), if (useLut) 1 else 0)
        if (useLut) {
            val lutTex = getOrLoadLutTexture(settings.filter)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, lutTex)
            GLES30.glUniform1i(GLES30.glGetUniformLocation(prog, "uLutTex"), 1)
        }

        val cam = settings.camera
        GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(prog, "uTexMatrix"), 1, false, texMatrix, 0)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(prog, "uIntensity"), settings.filterIntensity / 100f)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(prog, "uContrast"), cam.contrast)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(prog, "uSaturation"), cam.saturation)
        GLES30.glUniform3f(GLES30.glGetUniformLocation(prog, "uWhiteBalance"), cam.wbR, cam.wbG, cam.wbB)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(prog, "uSharpen"), cam.sharpen)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(prog, "uCaShift"), cam.caShift)
        GLES30.glUniform1f(
            GLES30.glGetUniformLocation(prog, "uBloomOpacity"),
            if (settings.bloomAmount > 1f) (settings.bloomAmount / 100f) * 0.36f else 0f
        )
        GLES30.glUniform1f(GLES30.glGetUniformLocation(prog, "uBloomPurple"), cam.bloomPurple)
        GLES30.glUniform1f(
            GLES30.glGetUniformLocation(prog, "uVignette"),
            if (settings.vignetteAmount > 1f) (settings.vignetteAmount / 100f) * 0.65f else 0f
        )
        GLES30.glUniform1f(
            GLES30.glGetUniformLocation(prog, "uGrain"),
            if (settings.grainAmount > 1f) (settings.grainAmount / 100f) * 0.14f else 0f
        )
        GLES30.glUniform1f(GLES30.glGetUniformLocation(prog, "uTimeSeed"), timeSeed)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(prog, "uWhiteBorder"), if (settings.whiteBorder) 1f else 0f)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(prog, "uSplitPos"), settings.splitPosition)
        GLES30.glUniform2f(
            GLES30.glGetUniformLocation(prog, "uTexelSize"),
            1f / srcW.coerceAtLeast(1),
            1f / srcH.coerceAtLeast(1)
        )

        val (cx, cy) = computeCropScale(srcW, srcH, settings.aspectMode)
        GLES30.glUniform2f(GLES30.glGetUniformLocation(prog, "uCropScale"), cx, cy)

        quadBuffer.position(0)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 16, quadBuffer)
        quadBuffer.position(2)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 16, quadBuffer)

        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)

        GLES30.glDisableVertexAttribArray(0)
        GLES30.glDisableVertexAttribArray(1)
    }

    private fun computeCropScale(srcW: Int, srcH: Int, mode: AspectMode): Pair<Float, Float> {
        if (srcW <= 0 || srcH <= 0 || mode == AspectMode.ORIGINAL) return 1f to 1f
        val srcRatio = srcW.toFloat() / srcH.toFloat()
        val targetRatio = when (mode) {
            AspectMode.SQUARE -> 1f
            AspectMode.RATIO_4_3 -> if (srcW >= srcH) 4f / 3f else 3f / 4f
            AspectMode.ORIGINAL -> srcRatio
        }
        return if (srcRatio > targetRatio) {
            (targetRatio / srcRatio) to 1f
        } else {
            1f to (srcRatio / targetRatio)
        }
    }

    private fun getOrLoadLutTexture(filter: InstagramFilter): Int {
        lutCache[filter.key]?.let { return it }
        val bytes = context.assets.open("luts/${filter.key}.bin").use { it.readBytes() }
        val buf = ByteBuffer.allocateDirect(LUT_BYTES).apply {
            put(bytes)
            position(0)
        }
        val tex = IntArray(1)
        GLES30.glGenTextures(1, tex, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, tex[0])
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_R, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexImage3D(
            GLES30.GL_TEXTURE_3D,
            0,
            GLES30.GL_RGBA8,
            LUT_SIZE,
            LUT_SIZE,
            LUT_SIZE,
            0,
            GLES30.GL_RGBA,
            GLES30.GL_UNSIGNED_BYTE,
            buf
        )
        lutCache[filter.key] = tex[0]
        return tex[0]
    }

    private fun compileShader(type: Int, src: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, src)
        GLES30.glCompileShader(shader)
        val status = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES30.glGetShaderInfoLog(shader)
            GLES30.glDeleteShader(shader)
            throw RuntimeException("Shader compile error: $log")
        }
        return shader
    }

    private fun createProgram(vsSrc: String, fsSrc: String): Int {
        val vs = compileShader(GLES30.GL_VERTEX_SHADER, vsSrc)
        val fs = compileShader(GLES30.GL_FRAGMENT_SHADER, fsSrc)
        val prog = GLES30.glCreateProgram()
        GLES30.glAttachShader(prog, vs)
        GLES30.glAttachShader(prog, fs)
        GLES30.glLinkProgram(prog)
        val status = IntArray(1)
        GLES30.glGetProgramiv(prog, GLES30.GL_LINK_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES30.glGetProgramInfoLog(prog)
            GLES30.glDeleteProgram(prog)
            throw RuntimeException("Program link error: $log")
        }
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)
        return prog
    }
}
