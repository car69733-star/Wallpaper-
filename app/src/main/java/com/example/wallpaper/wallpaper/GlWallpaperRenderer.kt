package com.example.wallpaper.wallpaper

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLUtils
import android.os.Handler
import android.util.Log
import android.view.Surface
import android.view.SurfaceHolder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * Draws the video frames and the cover image on the wallpaper surface with OpenGL ES 2.
 *
 * ExoPlayer writes decoded video into a SurfaceTexture. The same EGL window surface draws
 * either the video texture or the cover texture, so the cover still shows after video has
 * used the surface. Center-crop is done in the vertex shader.
 */
internal class GlWallpaperRenderer(
    private val handler: Handler,
    private val onFrameAvailable: () -> Unit,
) {
    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var hasContext = false

    private var videoProgram: GlProgram? = null
    private var coverProgram: GlProgram? = null
    private var videoTextureId = 0
    private var coverTextureId = 0
    private var videoSurfaceTexture: SurfaceTexture? = null
    private var videoSurface: Surface? = null

    private var viewWidth = 0
    private var viewHeight = 0

    private val positionBuffer = floatBufferOf(
        -1f, -1f,
        1f, -1f,
        -1f, 1f,
        1f, 1f,
    )
    private val texCoordBuffer = floatBufferOf(
        0f, 0f,
        1f, 0f,
        0f, 1f,
        1f, 1f,
    )
    private val stMatrix = FloatArray(16)

    fun attach(holder: SurfaceHolder): Boolean {
        detach()
        val surface = holder.surface ?: return false
        if (!surface.isValid) return false

        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        if (display == EGL14.EGL_NO_DISPLAY) {
            Log.w(TAG, "No EGL display")
            detach()
            return false
        }

        val version = IntArray(2)
        if (!EGL14.eglInitialize(display, version, 0, version, 1)) {
            Log.w(TAG, "eglInitialize failed")
            detach()
            return false
        }

        val configAttrs = intArrayOf(
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfig = IntArray(1)
        if (!EGL14.eglChooseConfig(display, configAttrs, 0, configs, 0, 1, numConfig, 0) ||
            numConfig[0] <= 0
        ) {
            Log.w(TAG, "No suitable EGL config")
            detach()
            return false
        }
        val config = configs[0]
        if (config == null) {
            detach()
            return false
        }

        val contextAttrs = intArrayOf(
            EGL14.EGL_CONTEXT_CLIENT_VERSION, 2,
            EGL14.EGL_NONE,
        )
        context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, contextAttrs, 0)
        if (context == EGL14.EGL_NO_CONTEXT) {
            Log.w(TAG, "eglCreateContext failed")
            detach()
            return false
        }

        eglSurface = EGL14.eglCreateWindowSurface(
            display,
            config,
            surface,
            intArrayOf(EGL14.EGL_NONE),
            0,
        )
        if (eglSurface == EGL14.EGL_NO_SURFACE) {
            Log.w(TAG, "eglCreateWindowSurface failed")
            detach()
            return false
        }

        if (!EGL14.eglMakeCurrent(display, eglSurface, eglSurface, context)) {
            Log.w(TAG, "eglMakeCurrent failed")
            detach()
            return false
        }
        hasContext = true
        updateSizeFromSurface()

        videoProgram = createProgram(VERTEX_SHADER, FRAGMENT_EXTERNAL)
        coverProgram = createProgram(VERTEX_SHADER, FRAGMENT_2D)
        if (videoProgram == null || coverProgram == null) {
            Log.w(TAG, "Could not create GL programs")
            detach()
            return false
        }
        createVideoTexture()
        return videoSurfaceTexture != null
    }

    fun detach() {
        val hadContext = hasContext && display != EGL14.EGL_NO_DISPLAY
        if (hadContext) {
            runCatching {
                EGL14.eglMakeCurrent(display, eglSurface, eglSurface, context)
            }
            videoProgram?.let { GLES20.glDeleteProgram(it.id) }
            coverProgram?.let { GLES20.glDeleteProgram(it.id) }
            if (videoTextureId != 0) {
                GLES20.glDeleteTextures(1, intArrayOf(videoTextureId), 0)
            }
            if (coverTextureId != 0) {
                GLES20.glDeleteTextures(1, intArrayOf(coverTextureId), 0)
            }
        }
        videoProgram = null
        coverProgram = null
        videoTextureId = 0
        coverTextureId = 0

        runCatching { videoSurfaceTexture?.setOnFrameAvailableListener(null) }
        runCatching { videoSurface?.release() }
        runCatching { videoSurfaceTexture?.release() }
        videoSurface = null
        videoSurfaceTexture = null

        if (display != EGL14.EGL_NO_DISPLAY) {
            runCatching {
                EGL14.eglMakeCurrent(
                    display,
                    EGL14.EGL_NO_SURFACE,
                    EGL14.EGL_NO_SURFACE,
                    EGL14.EGL_NO_CONTEXT,
                )
            }
            if (eglSurface != EGL14.EGL_NO_SURFACE) {
                runCatching { EGL14.eglDestroySurface(display, eglSurface) }
            }
            if (context != EGL14.EGL_NO_CONTEXT) {
                runCatching { EGL14.eglDestroyContext(display, context) }
            }
            runCatching { EGL14.eglTerminate(display) }
        }
        display = EGL14.EGL_NO_DISPLAY
        context = EGL14.EGL_NO_CONTEXT
        eglSurface = EGL14.EGL_NO_SURFACE
        hasContext = false
        viewWidth = 0
        viewHeight = 0
    }

    fun videoSurface(): Surface? = videoSurface

    fun surfaceWidth(): Int {
        if (viewWidth <= 0) updateSizeFromSurface()
        return viewWidth
    }

    fun surfaceHeight(): Int {
        if (viewHeight <= 0) updateSizeFromSurface()
        return viewHeight
    }

    fun onSurfaceSizeChanged() {
        updateSizeFromSurface()
    }

    fun drawVideoFrame(videoWidth: Int, videoHeight: Int): Boolean {
        if (!hasContext || !makeCurrent()) return false
        val st = videoSurfaceTexture ?: return false
        try {
            st.updateTexImage()
            st.getTransformMatrix(stMatrix)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Could not update the video texture", e)
            return false
        }
        val program = videoProgram ?: return false
        val (scaleX, scaleY) = cropScale(videoWidth, videoHeight)
        drawQuad(program, GLES11Ext.GL_TEXTURE_EXTERNAL_OES, videoTextureId, stMatrix, scaleX, scaleY)
        return swapBuffers()
    }

    fun drawCover(bitmap: Bitmap): Boolean {
        if (!hasContext || !makeCurrent()) return false
        val program = coverProgram ?: return false
        if (coverTextureId == 0) {
            val ids = IntArray(1)
            GLES20.glGenTextures(1, ids, 0)
            coverTextureId = ids[0]
        }
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, coverTextureId)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)

        val (scaleX, scaleY) = cropScale(bitmap.width, bitmap.height)
        drawQuad(program, GLES20.GL_TEXTURE_2D, coverTextureId, FLIP_MATRIX, scaleX, scaleY)
        return swapBuffers()
    }

    /** Fills the surface with the wallpaper background color. */
    fun clear(): Boolean {
        if (!hasContext || !makeCurrent()) return false
        updateSizeFromSurface()
        GLES20.glViewport(0, 0, viewWidth.coerceAtLeast(1), viewHeight.coerceAtLeast(1))
        GLES20.glClearColor(17f / 255f, 22f / 255f, 37f / 255f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        return swapBuffers()
    }

    private fun createVideoTexture() {
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        videoTextureId = ids[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, videoTextureId)
        GLES20.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES20.GL_TEXTURE_MIN_FILTER,
            GLES20.GL_LINEAR,
        )
        GLES20.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES20.GL_TEXTURE_MAG_FILTER,
            GLES20.GL_LINEAR,
        )
        GLES20.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES20.GL_TEXTURE_WRAP_S,
            GLES20.GL_CLAMP_TO_EDGE,
        )
        GLES20.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES20.GL_TEXTURE_WRAP_T,
            GLES20.GL_CLAMP_TO_EDGE,
        )

        try {
            val texture = SurfaceTexture(videoTextureId)
            texture.setOnFrameAvailableListener({ onFrameAvailable() }, handler)
            videoSurfaceTexture = texture
            videoSurface = Surface(texture)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Could not create the video surface texture", e)
            videoSurfaceTexture = null
            videoSurface = null
        }
    }

    private fun drawQuad(
        program: GlProgram,
        textureTarget: Int,
        textureId: Int,
        texMatrix: FloatArray,
        cropScaleX: Float,
        cropScaleY: Float,
    ) {
        updateSizeFromSurface()
        GLES20.glViewport(0, 0, viewWidth.coerceAtLeast(1), viewHeight.coerceAtLeast(1))
        GLES20.glClearColor(17f / 255f, 22f / 255f, 37f / 255f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

        GLES20.glUseProgram(program.id)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(textureTarget, textureId)
        GLES20.glUniform1i(program.uTexture, 0)
        GLES20.glUniformMatrix4fv(program.uTexMatrix, 1, false, texMatrix, 0)
        GLES20.glUniform2f(program.uCropScale, cropScaleX, cropScaleY)

        positionBuffer.position(0)
        GLES20.glEnableVertexAttribArray(program.aPosition)
        GLES20.glVertexAttribPointer(program.aPosition, 2, GLES20.GL_FLOAT, false, 0, positionBuffer)

        texCoordBuffer.position(0)
        GLES20.glEnableVertexAttribArray(program.aTexCoord)
        GLES20.glVertexAttribPointer(program.aTexCoord, 2, GLES20.GL_FLOAT, false, 0, texCoordBuffer)

        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

        GLES20.glDisableVertexAttribArray(program.aPosition)
        GLES20.glDisableVertexAttribArray(program.aTexCoord)
        GLES20.glBindTexture(textureTarget, 0)
        GLES20.glUseProgram(0)
    }

    /** Returns the texture-coordinate scale that center-crops a source to the view size. */
    private fun cropScale(sourceWidth: Int, sourceHeight: Int): Pair<Float, Float> {
        if (sourceWidth <= 0 || sourceHeight <= 0) return 1f to 1f
        updateSizeFromSurface()
        if (viewWidth <= 0 || viewHeight <= 0) return 1f to 1f
        val sourceAspect = sourceWidth.toFloat() / sourceHeight.toFloat()
        val viewAspect = viewWidth.toFloat() / viewHeight.toFloat()
        return if (sourceAspect > viewAspect) {
            (viewAspect / sourceAspect).coerceAtMost(1f) to 1f
        } else {
            1f to (sourceAspect / viewAspect).coerceAtMost(1f)
        }
    }

    private fun makeCurrent(): Boolean {
        if (display == EGL14.EGL_NO_DISPLAY ||
            eglSurface == EGL14.EGL_NO_SURFACE ||
            context == EGL14.EGL_NO_CONTEXT
        ) {
            return false
        }
        val ok = EGL14.eglMakeCurrent(display, eglSurface, eglSurface, context)
        if (!ok) Log.w(TAG, "eglMakeCurrent failed")
        return ok
    }

    private fun swapBuffers(): Boolean {
        val ok = EGL14.eglSwapBuffers(display, eglSurface)
        if (!ok) Log.w(TAG, "eglSwapBuffers failed")
        return ok
    }

    private fun updateSizeFromSurface() {
        if (!hasContext && (display == EGL14.EGL_NO_DISPLAY || eglSurface == EGL14.EGL_NO_SURFACE)) {
            return
        }
        if (display == EGL14.EGL_NO_DISPLAY || eglSurface == EGL14.EGL_NO_SURFACE) return
        val width = IntArray(1)
        val height = IntArray(1)
        val okWidth = EGL14.eglQuerySurface(display, eglSurface, EGL14.EGL_WIDTH, width, 0)
        val okHeight = EGL14.eglQuerySurface(display, eglSurface, EGL14.EGL_HEIGHT, height, 0)
        if (okWidth && width[0] > 0) viewWidth = width[0]
        if (okHeight && height[0] > 0) viewHeight = height[0]
    }

    private fun createProgram(vertexSource: String, fragmentSource: String): GlProgram? {
        val vertexShader = compileShader(GLES20.GL_VERTEX_SHADER, vertexSource) ?: return null
        val fragmentShader = compileShader(GLES20.GL_FRAGMENT_SHADER, fragmentSource) ?: run {
            GLES20.glDeleteShader(vertexShader)
            return null
        }
        val id = GLES20.glCreateProgram()
        GLES20.glAttachShader(id, vertexShader)
        GLES20.glAttachShader(id, fragmentShader)
        GLES20.glLinkProgram(id)
        GLES20.glDeleteShader(vertexShader)
        GLES20.glDeleteShader(fragmentShader)

        val status = IntArray(1)
        GLES20.glGetProgramiv(id, GLES20.GL_LINK_STATUS, status, 0)
        if (status[0] == 0) {
            Log.e(TAG, "GL program link failed: ${GLES20.glGetProgramInfoLog(id)}")
            GLES20.glDeleteProgram(id)
            return null
        }
        return GlProgram(
            id = id,
            aPosition = GLES20.glGetAttribLocation(id, "aPosition"),
            aTexCoord = GLES20.glGetAttribLocation(id, "aTexCoord"),
            uTexMatrix = GLES20.glGetUniformLocation(id, "uTexMatrix"),
            uCropScale = GLES20.glGetUniformLocation(id, "uCropScale"),
            uTexture = GLES20.glGetUniformLocation(id, "uTexture"),
        )
    }

    private fun compileShader(type: Int, source: String): Int? {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        val status = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            Log.e(TAG, "GL shader compile failed: ${GLES20.glGetShaderInfoLog(shader)}")
            GLES20.glDeleteShader(shader)
            return null
        }
        return shader
    }

    private data class GlProgram(
        val id: Int,
        val aPosition: Int,
        val aTexCoord: Int,
        val uTexMatrix: Int,
        val uCropScale: Int,
        val uTexture: Int,
    )

    private companion object {
        const val TAG = "GlWallpaperRenderer"

        val FLIP_MATRIX = floatArrayOf(
            1f, 0f, 0f, 0f,
            0f, -1f, 0f, 0f,
            0f, 0f, 1f, 0f,
            0f, 1f, 0f, 1f,
        )

        const val VERTEX_SHADER = """
            attribute vec4 aPosition;
            attribute vec2 aTexCoord;
            uniform mat4 uTexMatrix;
            uniform vec2 uCropScale;
            varying vec2 vTexCoord;
            void main() {
                vec2 t = (aTexCoord - vec2(0.5)) * uCropScale + vec2(0.5);
                vTexCoord = (uTexMatrix * vec4(t, 0.0, 1.0)).xy;
                gl_Position = aPosition;
            }
        """

        const val FRAGMENT_EXTERNAL = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            uniform samplerExternalOES uTexture;
            varying vec2 vTexCoord;
            void main() {
                gl_FragColor = texture2D(uTexture, vTexCoord);
            }
        """

        const val FRAGMENT_2D = """
            precision mediump float;
            uniform sampler2D uTexture;
            varying vec2 vTexCoord;
            void main() {
                gl_FragColor = texture2D(uTexture, vTexCoord);
            }
        """

        fun floatBufferOf(vararg values: Float): FloatBuffer =
            ByteBuffer.allocateDirect(values.size * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer()
                .apply {
                    put(values)
                    position(0)
                }
    }
}
