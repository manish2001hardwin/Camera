package com.aethercam.render

import android.content.Context
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import androidx.camera.core.SurfaceOutput
import androidx.camera.core.SurfaceProcessor
import androidx.camera.core.SurfaceRequest
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.Executor
import java.util.concurrent.FutureTask

private const val TAG = "LutSurfaceProcessor"
private const val EGL_OPENGL_ES3_BIT = 0x40
private const val EGL_RECORDABLE_ANDROID = 0x3142

/**
 * Draws camera frames through a 3D LUT. Every EGL and GL call happens on one
 * thread. The constructor throws if this device cannot run the shader, so the
 * caller can fall back to an ungraded preview.
 */
class LutSurfaceProcessor(context: Context) : SurfaceProcessor {
    private val thread = HandlerThread("lut-gl").apply { start() }
    private val handler = Handler(thread.looper)
    val executor = Executor { command -> handler.post(command) }

    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var pbuffer: EGLSurface = EGL14.EGL_NO_SURFACE
    private lateinit var config: EGLConfig

    private var program = 0
    private var transformLocation = 0
    private var sizeLocation = 0
    private var intensityLocation = 0
    private var lutTexture = 0
    private var lutSize = 0
    private var intensity = 1f
    private var released = false

    private val outputs = mutableMapOf<SurfaceOutput, EGLSurface>()
    private val inputMatrix = FloatArray(16)
    private val outputMatrix = FloatArray(16)
    private val quad: FloatBuffer = ByteBuffer.allocateDirect(8 * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .apply {
            put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
            position(0)
        }

    init {
        val vertex = context.assets.open("shaders/lut.vert").bufferedReader().use { it.readText() }
        val fragment = context.assets.open("shaders/lut.frag").bufferedReader().use { it.readText() }
        val setup = FutureTask {
            setUpEgl()
            program = link(vertex, fragment)
            transformLocation = GLES30.glGetUniformLocation(program, "uTransform")
            sizeLocation = GLES30.glGetUniformLocation(program, "uLutSize")
            intensityLocation = GLES30.glGetUniformLocation(program, "uIntensity")
            GLES30.glUseProgram(program)
            GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uFrame"), 0)
            GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uLut"), 1)
        }
        handler.post(setup)
        try {
            setup.get()
        } catch (e: Exception) {
            release()
            throw IllegalStateException("Preview LUT is not supported on this device", e)
        }
    }

    fun setLook(lut: CubeLut, strength: Float) = executor.execute {
        if (released) return@execute
        makeCurrent(pbuffer)
        if (lutTexture == 0) lutTexture = createTexture()
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, lutTexture)
        val data = ByteBuffer.allocateDirect(lut.table.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                put(lut.table)
                position(0)
            }
        GLES30.glTexImage3D(
            GLES30.GL_TEXTURE_3D, 0, GLES30.GL_RGB16F, lut.size, lut.size, lut.size, 0,
            GLES30.GL_RGB, GLES30.GL_FLOAT, data,
        )
        parameters(GLES30.GL_TEXTURE_3D)
        lutSize = lut.size
        intensity = strength.coerceIn(0f, 1f)
    }

    override fun onInputSurface(request: SurfaceRequest) {
        if (released) {
            request.willNotProvideSurface()
            return
        }
        makeCurrent(pbuffer)
        val textureId = createTexture()
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
        parameters(GLES11Ext.GL_TEXTURE_EXTERNAL_OES)

        val texture = SurfaceTexture(textureId)
        texture.setDefaultBufferSize(request.resolution.width, request.resolution.height)
        val surface = Surface(texture)
        request.provideSurface(surface, executor) {
            texture.setOnFrameAvailableListener(null)
            texture.release()
            surface.release()
            if (!released) {
                makeCurrent(pbuffer)
                GLES30.glDeleteTextures(1, intArrayOf(textureId), 0)
            }
        }
        texture.setOnFrameAvailableListener({ draw(it, textureId) }, handler)
    }

    override fun onOutputSurface(surfaceOutput: SurfaceOutput) {
        if (released) {
            surfaceOutput.close()
            return
        }
        val surface = surfaceOutput.getSurface(executor) {
            surfaceOutput.close()
            outputs.remove(surfaceOutput)?.let { destroy(it) }
        }
        val eglSurface = EGL14.eglCreateWindowSurface(
            display, config, surface, intArrayOf(EGL14.EGL_NONE), 0,
        )
        if (eglSurface == null || eglSurface == EGL14.EGL_NO_SURFACE) {
            Log.e(TAG, "eglCreateWindowSurface failed: ${EGL14.eglGetError()}")
            return
        }
        outputs.put(surfaceOutput, eglSurface)?.let { destroy(it) }
    }

    private fun draw(texture: SurfaceTexture, textureId: Int) {
        if (released) return
        try {
            makeCurrent(pbuffer)
            texture.updateTexImage()
            texture.getTransformMatrix(inputMatrix)
            for ((output, eglSurface) in outputs) {
                makeCurrent(eglSurface)
                output.updateTransformMatrix(outputMatrix, inputMatrix)
                GLES30.glViewport(0, 0, output.size.width, output.size.height)
                GLES30.glUseProgram(program)
                GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
                GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
                GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, lutTexture)
                GLES30.glUniformMatrix4fv(transformLocation, 1, false, outputMatrix, 0)
                GLES30.glUniform1f(sizeLocation, maxOf(lutSize, 2).toFloat())
                GLES30.glUniform1f(intensityLocation, if (lutSize == 0) 0f else intensity)
                GLES30.glEnableVertexAttribArray(0)
                GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 0, quad)
                GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
                EGLExt.eglPresentationTimeANDROID(display, eglSurface, texture.timestamp)
                EGL14.eglSwapBuffers(display, eglSurface)
            }
        } catch (e: RuntimeException) {
            // A surface can die between frames; drop this frame and carry on.
            Log.w(TAG, "Dropped a preview frame", e)
        }
    }

    fun release() {
        handler.post {
            if (released) return@post
            released = true
            outputs.forEach { (output, eglSurface) ->
                output.close()
                destroy(eglSurface)
            }
            outputs.clear()
            if (display != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(
                    display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT,
                )
                if (pbuffer != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, pbuffer)
                if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, eglContext)
                EGL14.eglReleaseThread()
                EGL14.eglTerminate(display)
            }
        }
        thread.quitSafely()
    }

    private fun setUpEgl() {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        check(EGL14.eglInitialize(display, version, 0, version, 1)) { "eglInitialize failed" }
        val attributes = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT,
            EGL_RECORDABLE_ANDROID, 1,
            EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        check(
            EGL14.eglChooseConfig(display, attributes, 0, configs, 0, 1, count, 0) && count[0] > 0,
        ) { "no suitable EGL config" }
        config = checkNotNull(configs[0])
        eglContext = EGL14.eglCreateContext(
            display, config, EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0,
        )
        check(eglContext != EGL14.EGL_NO_CONTEXT) { "eglCreateContext failed" }
        pbuffer = EGL14.eglCreatePbufferSurface(
            display, config,
            intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0,
        )
        makeCurrent(pbuffer)
    }

    private fun makeCurrent(surface: EGLSurface) {
        check(EGL14.eglMakeCurrent(display, surface, surface, eglContext)) {
            "eglMakeCurrent failed: ${EGL14.eglGetError()}"
        }
    }

    private fun destroy(surface: EGLSurface) {
        EGL14.eglMakeCurrent(display, pbuffer, pbuffer, eglContext)
        EGL14.eglDestroySurface(display, surface)
    }

    private fun createTexture(): Int {
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        return ids[0]
    }

    private fun parameters(target: Int) {
        GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        if (target == GLES30.GL_TEXTURE_3D) {
            GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_WRAP_R, GLES30.GL_CLAMP_TO_EDGE)
        }
    }

    private fun link(vertexSource: String, fragmentSource: String): Int {
        fun compile(type: Int, source: String): Int {
            val shader = GLES30.glCreateShader(type)
            GLES30.glShaderSource(shader, source)
            GLES30.glCompileShader(shader)
            val status = IntArray(1)
            GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0)
            check(status[0] != 0) { GLES30.glGetShaderInfoLog(shader) }
            return shader
        }
        val id = GLES30.glCreateProgram()
        val shaders = intArrayOf(
            compile(GLES30.GL_VERTEX_SHADER, vertexSource),
            compile(GLES30.GL_FRAGMENT_SHADER, fragmentSource),
        )
        shaders.forEach { GLES30.glAttachShader(id, it) }
        GLES30.glLinkProgram(id)
        shaders.forEach { GLES30.glDeleteShader(it) }
        val status = IntArray(1)
        GLES30.glGetProgramiv(id, GLES30.GL_LINK_STATUS, status, 0)
        check(status[0] != 0) { GLES30.glGetProgramInfoLog(id) }
        return id
    }
}
