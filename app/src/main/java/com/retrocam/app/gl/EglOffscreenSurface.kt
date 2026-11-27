package com.retrocam.app.gl

import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.view.Surface

/**
 * Lightweight EGL14 wrapper for offscreen Pbuffer photo export and
 * MediaCodec Surface hardware video export.
 */
class EglOffscreenSurface private constructor(
    private var display: EGLDisplay,
    private var context: EGLContext,
    private var surface: EGLSurface,
) {
    companion object {
        private const val EGL_RECORDABLE_ANDROID = 0x3142

        fun createPbuffer(width: Int, height: Int): EglOffscreenSurface {
            val (display, config, context) = initEgl(recordable = false)
            val surfAttribs = intArrayOf(
                EGL14.EGL_WIDTH, width,
                EGL14.EGL_HEIGHT, height,
                EGL14.EGL_NONE
            )
            val surface = EGL14.eglCreatePbufferSurface(display, config, surfAttribs, 0)
            check(surface != EGL14.EGL_NO_SURFACE) { "Failed to create EGL pbuffer surface" }
            return EglOffscreenSurface(display, context, surface)
        }

        fun createWindowSurface(encoderSurface: Surface): EglOffscreenSurface {
            val (display, config, context) = initEgl(recordable = true)
            val surfAttribs = intArrayOf(EGL14.EGL_NONE)
            val surface = EGL14.eglCreateWindowSurface(display, config, encoderSurface, surfAttribs, 0)
            check(surface != EGL14.EGL_NO_SURFACE) { "Failed to create EGL window surface" }
            return EglOffscreenSurface(display, context, surface)
        }

        private fun initEgl(recordable: Boolean): Triple<EGLDisplay, EGLConfig, EGLContext> {
            val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            check(display != EGL14.EGL_NO_DISPLAY) { "No EGL display" }
            val vers = IntArray(2)
            check(EGL14.eglInitialize(display, vers, 0, vers, 1)) { "eglInitialize failed" }

            val attribs = mutableListOf(
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, 0x0040 /* EGL_OPENGL_ES3_BIT_KHR */
            )
            if (recordable) {
                attribs.add(EGL_RECORDABLE_ANDROID)
                attribs.add(1)
            }
            attribs.add(EGL14.EGL_NONE)

            val configs = arrayOfNulls<EGLConfig>(1)
            val numConfigs = IntArray(1)
            check(EGL14.eglChooseConfig(display, attribs.toIntArray(), 0, configs, 0, 1, numConfigs, 0)) {
                "eglChooseConfig failed"
            }
            val config = configs[0] ?: error("No matching EGLConfig")

            val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE)
            val context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
            check(context != EGL14.EGL_NO_CONTEXT) { "eglCreateContext failed" }
            return Triple(display, config, context)
        }
    }

    fun makeCurrent() {
        check(EGL14.eglMakeCurrent(display, surface, surface, context)) { "eglMakeCurrent failed" }
    }

    fun setPresentationTime(nsecs: Long) {
        EGLExt.eglPresentationTimeANDROID(display, surface, nsecs)
    }

    fun swapBuffers() {
        EGL14.eglSwapBuffers(display, surface)
    }

    fun release() {
        if (display !== EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(display, surface)
            EGL14.eglDestroyContext(display, context)
            EGL14.eglReleaseThread()
            EGL14.eglTerminate(display)
        }
        display = EGL14.EGL_NO_DISPLAY
        surface = EGL14.EGL_NO_SURFACE
        context = EGL14.EGL_NO_CONTEXT
    }
}
