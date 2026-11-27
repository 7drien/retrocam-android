package com.retrocam.app.gl

import android.content.Context
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.view.Surface
import com.retrocam.app.model.RetroSettings
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * Hardware-accelerated OpenGL ES 3.0 GLSurfaceView rendering both static photos
 * and live SurfaceTexture video frames at 60fps with < 1ms filter switching.
 */
class RetroPreviewSurfaceView(
    context: Context,
    private val onVideoSurfaceReady: (Surface) -> Unit,
) : GLSurfaceView(context), GLSurfaceView.Renderer {

    private val glRenderer = RetroGlRenderer(context)

    @Volatile
    var settings: RetroSettings = RetroSettings()
        set(value) {
            field = value
            requestRender()
        }

    @Volatile
    private var isVideoMode = false

    @Volatile
    private var mediaWidth = 1

    @Volatile
    private var mediaHeight = 1

    @Volatile
    private var pendingBitmap: Bitmap? = null

    private var oesTexId = 0
    private var surfaceTexture: SurfaceTexture? = null
    private var videoSurface: Surface? = null
    private var frameAvailable = false
    private val texMatrix = FloatArray(16)
    private val identityMatrix = floatArrayOf(
        1f, 0f, 0f, 0f,
        0f, 1f, 0f, 0f,
        0f, 0f, 1f, 0f,
        0f, 0f, 0f, 1f,
    )
    private var viewW = 1
    private var viewH = 1
    private var frameCounter = 0f

    init {
        setEGLContextClientVersion(3)
        setRenderer(this)
        renderMode = RENDERMODE_WHEN_DIRTY
    }

    fun showPhoto(bitmap: Bitmap, w: Int, h: Int) {
        isVideoMode = false
        mediaWidth = w
        mediaHeight = h
        pendingBitmap = bitmap
        requestRender()
    }

    fun showVideo(w: Int, h: Int) {
        isVideoMode = true
        mediaWidth = w
        mediaHeight = h
        requestRender()
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        glRenderer.initGl()

        val tex = IntArray(1)
        GLES30.glGenTextures(1, tex, 0)
        oesTexId = tex[0]
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexId)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)

        surfaceTexture = SurfaceTexture(oesTexId).apply {
            setOnFrameAvailableListener {
                synchronized(this@RetroPreviewSurfaceView) {
                    frameAvailable = true
                }
                requestRender()
            }
        }
        val surf = Surface(surfaceTexture)
        videoSurface = surf
        post { onVideoSurfaceReady(surf) }
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        viewW = width.coerceAtLeast(1)
        viewH = height.coerceAtLeast(1)
    }

    override fun onDrawFrame(gl: GL10?) {
        pendingBitmap?.let { bmp ->
            glRenderer.uploadPhoto(bmp)
            pendingBitmap = null
        }

        frameCounter += 1f
        if (isVideoMode) {
            val st = surfaceTexture ?: return
            synchronized(this) {
                if (frameAvailable) {
                    st.updateTexImage()
                    st.getTransformMatrix(texMatrix)
                    frameAvailable = false
                }
            }
            glRenderer.drawOes(
                oesTexId = oesTexId,
                viewportW = viewW,
                viewportH = viewH,
                srcW = mediaWidth,
                srcH = mediaHeight,
                settings = settings,
                texMatrix = texMatrix,
                timeSeed = frameCounter,
            )
        } else {
            glRenderer.draw2D(
                viewportW = viewW,
                viewportH = viewH,
                srcW = mediaWidth,
                srcH = mediaHeight,
                settings = settings,
                texMatrix = identityMatrix,
                timeSeed = frameCounter,
            )
        }
    }

    fun release() {
        surfaceTexture?.release()
        videoSurface?.release()
    }
}
