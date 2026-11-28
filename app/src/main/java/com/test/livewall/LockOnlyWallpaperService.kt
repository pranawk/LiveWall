package com.test.livewall

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLUtils
import android.opengl.Matrix
import android.os.Handler
import android.os.Looper
import android.service.wallpaper.WallpaperService
import android.util.Log
import android.view.Surface
import android.view.SurfaceHolder
import androidx.core.content.ContextCompat
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGL10
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.egl.EGLContext
import javax.microedition.khronos.egl.EGLDisplay
import javax.microedition.khronos.egl.EGLSurface

class LockOnlyWallpaperService : WallpaperService() {

    companion object {
        const val ACTION_RELOAD_MEDIA = "com.test.livewall.RELOAD_MEDIA"
        const val LOCK_VIDEO_FILE = "lock_video.mp4"
        const val HOME_IMAGE_FILE = "home_image.jpg"
        private const val TAG = "LockOnlyWallpaper"
    }

    override fun onCreateEngine(): Engine {
        return LockOnlyEngine()
    }

    inner class LockOnlyEngine : Engine(), SurfaceTexture.OnFrameAvailableListener {
        private var eglHelper: EglHelper? = null
        private var mediaPlayer: MediaPlayer? = null
        private var surfaceTexture: SurfaceTexture? = null
        private var mediaSurface: Surface? = null
        private var videoTextureId: Int = 0
        private var staticTextureId: Int = 0

        private var isVisibleState: Boolean = false
        private var isSurfaceCreated: Boolean = false
        private var isUserUnlocked: Boolean = false
        private var updateVideoFrame: Boolean = false
        private var isRenderingLoopActive: Boolean = false

        private var videoWidth: Int = 1080
        private var videoHeight: Int = 1920
        private var imageWidth: Int = 1080
        private var imageHeight: Int = 1920
        private var screenWidth: Int = 1080
        private var screenHeight: Int = 2400

        private var videoProgram: Int = 0
        private var staticProgram: Int = 0

        private val stMatrix = FloatArray(16)
        private val identityMatrix = FloatArray(16)

        private val vertexBuffer: FloatBuffer
        private val textureBuffer: FloatBuffer
        private val mainHandler = Handler(Looper.getMainLooper())

        private val frameRunnable = object : Runnable {
            override fun run() {
                if (isVisibleState && isSurfaceCreated) {
                    renderFrame()
                    if (isLockScreenActive() && isRenderingLoopActive) {
                        mainHandler.postDelayed(this, 33)
                    }
                }
            }
        }

        init {
            Matrix.setIdentityM(identityMatrix, 0)

            val quadVertices = floatArrayOf(
                -1.0f, -1.0f,
                 1.0f, -1.0f,
                -1.0f,  1.0f,
                 1.0f,  1.0f,
            )
            vertexBuffer = ByteBuffer.allocateDirect(quadVertices.size * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer()
                .put(quadVertices)
            vertexBuffer.position(0)

            val textureCoords = floatArrayOf(
                0.0f, 0.0f,
                1.0f, 0.0f,
                0.0f, 1.0f,
                1.0f, 1.0f,
            )
            textureBuffer = ByteBuffer.allocateDirect(textureCoords.size * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer()
                .put(textureCoords)
            textureBuffer.position(0)
        }

        private val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                Log.d(TAG, "Broadcast received: ${intent?.action}")
                when (intent?.action) {
                    Intent.ACTION_SCREEN_ON,
                    Intent.ACTION_USER_PRESENT -> evaluateAndRender()

                    Intent.ACTION_SCREEN_OFF -> {
                        stopLoop()
                        pauseMediaPlayer()
                    }

                    ACTION_RELOAD_MEDIA -> {
                        loadStaticImageTexture()
                        getVideoDimensions()
                        evaluateAndRender()
                    }
                }
            }
        }

        override fun onCreate(surfaceHolder: SurfaceHolder) {
            super.onCreate(surfaceHolder)
            val keyguardManager = getSystemService(KEYGUARD_SERVICE) as? KeyguardManager
            val isDeviceLocked = keyguardManager?.isDeviceLocked ?: false
            isUserUnlocked = !isDeviceLocked

            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_USER_PRESENT)
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(ACTION_RELOAD_MEDIA)
            }
            ContextCompat.registerReceiver(
                this@LockOnlyWallpaperService,
                receiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        }

        override fun onDestroy() {
            super.onDestroy()
            try {
                unregisterReceiver(receiver)
            } catch (e: Exception) {
                Log.e(TAG, "Error unregistering receiver", e)
            }
            stopLoop()
            releaseMediaPlayer()
            releaseGl()
        }

        override fun onSurfaceCreated(holder: SurfaceHolder) {
            super.onSurfaceCreated(holder)
            isSurfaceCreated = true
            initGl(holder)
            evaluateAndRender()
        }

        override fun onSurfaceChanged(
            holder: SurfaceHolder,
            format: Int,
            width: Int,
            height: Int,
        ) {
            super.onSurfaceChanged(holder, format, width, height)
            screenWidth = width
            screenHeight = height
            GLES20.glViewport(0, 0, width, height)
            evaluateAndRender()
        }

        override fun onSurfaceDestroyed(holder: SurfaceHolder) {
            super.onSurfaceDestroyed(holder)
            isSurfaceCreated = false
            stopLoop()
            releaseMediaPlayer()
            releaseGl()
        }

        override fun onVisibilityChanged(visible: Boolean) {
            super.onVisibilityChanged(visible)
            isVisibleState = visible
            if (visible) {
                evaluateAndRender()
            } else {
                stopLoop()
                pauseMediaPlayer()
            }
        }

        override fun onFrameAvailable(surfaceTexture: SurfaceTexture?) {
            synchronized(this) {
                updateVideoFrame = true
            }
        }

        private fun isLockScreenActive(): Boolean {
            if (isPreview) return true
            val km = getSystemService(KEYGUARD_SERVICE) as? KeyguardManager ?: return false
            // true while the keyguard (secure or swipe) is showing
            return km.isKeyguardLocked
        }

        private fun evaluateAndRender() {
            if (!isSurfaceCreated || !isVisibleState) return

            val videoFile = File(filesDir, LOCK_VIDEO_FILE)
            val hasVideo = videoFile.exists() && videoFile.length() > 0
            val showLockScreen = isLockScreenActive() && hasVideo

            Log.d(TAG, "evaluateAndRender: showLockScreen=$showLockScreen, isUserUnlocked=$isUserUnlocked")

            if (showLockScreen) {
                if (!isRenderingLoopActive) {
                    isRenderingLoopActive = true
                    mainHandler.post(frameRunnable)
                }
            } else {
                stopLoop()
                renderFrame()
            }
        }

        private fun stopLoop() {
            isRenderingLoopActive = false
            mainHandler.removeCallbacks(frameRunnable)
        }

        private fun initGl(holder: SurfaceHolder) {
            val helper = EglHelper()
            if (!helper.init(holder)) {
                Log.e(TAG, "Failed to initialize EGL")
                return
            }
            eglHelper = helper
            helper.makeCurrent()

            videoProgram = createProgram(VERTEX_SHADER, VIDEO_FRAGMENT_SHADER)
            staticProgram = createProgram(VERTEX_SHADER, STATIC_FRAGMENT_SHADER)

            val textures = IntArray(2)
            GLES20.glGenTextures(2, textures, 0)
            videoTextureId = textures[0]
            staticTextureId = textures[1]

            // Setup Video Texture (OES)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, videoTextureId)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

            val st = SurfaceTexture(videoTextureId).apply {
                setOnFrameAvailableListener(this@LockOnlyEngine)
            }
            surfaceTexture = st
            mediaSurface = Surface(st)

            loadStaticImageTexture()
            getVideoDimensions()
        }

        private fun loadStaticImageTexture() {
            val helper = eglHelper ?: return
            helper.makeCurrent()

            val imageFile = File(filesDir, HOME_IMAGE_FILE)
            var loaded = false
            if (imageFile.exists() && imageFile.length() > 0) {
                val bitmap = BitmapFactory.decodeFile(imageFile.absolutePath)
                if (bitmap != null) {
                    imageWidth = bitmap.width
                    imageHeight = bitmap.height
                    GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, staticTextureId)
                    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
                    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
                    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
                    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
                    GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
                    bitmap.recycle()
                    loaded = true
                }
            }

            if (!loaded) {
                val fallbackBitmap = Bitmap.createBitmap(1080, 1920, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(fallbackBitmap)
                canvas.drawColor(Color.DKGRAY)
                imageWidth = 1080
                imageHeight = 1920
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, staticTextureId)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
                GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, fallbackBitmap, 0)
                fallbackBitmap.recycle()
            }
        }

        private fun getVideoDimensions() {
            val videoFile = File(filesDir, LOCK_VIDEO_FILE)
            if (videoFile.exists() && videoFile.length() > 0) {
                try {
                    val retriever = MediaMetadataRetriever()
                    retriever.setDataSource(videoFile.absolutePath)
                    val w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                    val h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                    val r = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                    retriever.release()

                    var vw = w?.toIntOrNull() ?: 1080
                    var vh = h?.toIntOrNull() ?: 1920
                    val rotation = r?.toIntOrNull() ?: 0
                    if (rotation == 90 || rotation == 270) {
                        val tmp = vw
                        vw = vh
                        vh = tmp
                    }
                    videoWidth = vw
                    videoHeight = vh
                } catch (e: Exception) {
                    Log.e(TAG, "Error reading video dimensions", e)
                }
            }
        }

        @Synchronized
        private fun renderFrame() {
            if (!isSurfaceCreated || !isVisibleState) return
            val helper = eglHelper ?: return
            helper.makeCurrent()

            val videoFile = File(filesDir, LOCK_VIDEO_FILE)
            val hasVideo = videoFile.exists() && videoFile.length() > 0
            val showLockScreen = isLockScreenActive() && hasVideo

            if (showLockScreen) {
                // Lock Screen Video Mode
                if (mediaPlayer == null) {
                    initMediaPlayer(videoFile)
                } else if (!mediaPlayer!!.isPlaying) {
                    try { mediaPlayer?.start() } catch (e: Exception) { Log.e(TAG, "Error starting player", e) }
                }

                synchronized(this) {
                    if (updateVideoFrame) {
                        try {
                            surfaceTexture?.updateTexImage()
                            surfaceTexture?.getTransformMatrix(stMatrix)
                        } catch (e: Exception) {
                            Log.e(TAG, "Error updating tex image", e)
                        }
                        updateVideoFrame = false
                    }
                }

                drawQuad(videoProgram, GLES11Ext.GL_TEXTURE_EXTERNAL_OES, videoTextureId, stMatrix, videoWidth, videoHeight)
            } else {
                // Home Screen Static Image Mode
                pauseMediaPlayer()
                drawQuad(staticProgram, GLES20.GL_TEXTURE_2D, staticTextureId, identityMatrix, imageWidth, imageHeight)
            }

            helper.swapBuffers()
        }

        private fun drawQuad(
            program: Int,
            textureTarget: Int,
            textureId: Int,
            matrix: FloatArray,
            contentWidth: Int,
            contentHeight: Int,
        ) {
            GLES20.glUseProgram(program)

            val aPosition = GLES20.glGetAttribLocation(program, "aPosition")
            val aTextureCoord = GLES20.glGetAttribLocation(program, "aTextureCoord")
            val uSTMatrix = GLES20.glGetUniformLocation(program, "uSTMatrix")
            val uScale = GLES20.glGetUniformLocation(program, "uScale")

            val cw = if (contentWidth > 0) contentWidth else 1080
            val ch = if (contentHeight > 0) contentHeight else 1920
            val sw = if (screenWidth > 0) screenWidth else 1080
            val sh = if (screenHeight > 0) screenHeight else 2400

            val scaleX: Float
            val scaleY: Float
            if (cw * sh > sw * ch) {
                scaleX = (cw.toFloat() * sh.toFloat()) / (sw.toFloat() * ch.toFloat())
                scaleY = 1.0f
            } else {
                scaleX = 1.0f
                scaleY = (sw.toFloat() * ch.toFloat()) / (cw.toFloat() * sh.toFloat())
            }

            GLES20.glUniform2f(uScale, scaleX, scaleY)
            GLES20.glUniformMatrix4fv(uSTMatrix, 1, false, matrix, 0)

            vertexBuffer.position(0)
            GLES20.glVertexAttribPointer(aPosition, 2, GLES20.GL_FLOAT, false, 0, vertexBuffer)
            GLES20.glEnableVertexAttribArray(aPosition)

            textureBuffer.position(0)
            GLES20.glVertexAttribPointer(aTextureCoord, 2, GLES20.GL_FLOAT, false, 0, textureBuffer)
            GLES20.glEnableVertexAttribArray(aTextureCoord)

            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(textureTarget, textureId)

            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

            GLES20.glDisableVertexAttribArray(aPosition)
            GLES20.glDisableVertexAttribArray(aTextureCoord)
        }

        private fun initMediaPlayer(videoFile: File) {
            releaseMediaPlayer()
            val surface = mediaSurface ?: return

            try {
                val mp = MediaPlayer().apply {
                    setDataSource(videoFile.absolutePath)
                    setSurface(surface)
                    isLooping = true
                    setVolume(0f, 0f)
                    setOnPreparedListener { player ->
                        Log.d(TAG, "GL MediaPlayer prepared, starting playback")
                        try {
                            player.start()
                        } catch (e: Exception) {
                            Log.e(TAG, "Error starting player in onPrepared", e)
                        }
                    }
                    setOnErrorListener { _, what, extra ->
                        Log.e(TAG, "GL MediaPlayer error: what=$what extra=$extra")
                        releaseMediaPlayer()
                        true
                    }
                    prepareAsync()
                }
                mediaPlayer = mp
            } catch (e: Exception) {
                Log.e(TAG, "Error initializing MediaPlayer for GL", e)
            }
        }

        private fun pauseMediaPlayer() {
            try {
                mediaPlayer?.let { mp ->
                    if (mp.isPlaying) {
                        mp.pause()
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error pausing player", e)
            }
        }

        private fun releaseMediaPlayer() {
            try {
                mediaPlayer?.let { mp ->
                    if (mp.isPlaying) {
                        mp.stop()
                    }
                    mp.setSurface(null)
                    mp.reset()
                    mp.release()
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error releasing player", e)
            } finally {
                mediaPlayer = null
            }
        }

        private fun releaseGl() {
            mediaSurface?.release()
            mediaSurface = null
            surfaceTexture?.release()
            surfaceTexture = null
            eglHelper?.release()
            eglHelper = null
        }

        private fun createProgram(vertexSource: String, fragmentSource: String): Int {
            val vertexShader = loadShader(GLES20.GL_VERTEX_SHADER, vertexSource)
            val fragmentShader = loadShader(GLES20.GL_FRAGMENT_SHADER, fragmentSource)
            val program = GLES20.glCreateProgram()
            if (program != 0) {
                GLES20.glAttachShader(program, vertexShader)
                GLES20.glAttachShader(program, fragmentShader)
                GLES20.glLinkProgram(program)
                val linkStatus = IntArray(1)
                GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, linkStatus, 0)
                if (linkStatus[0] != GLES20.GL_TRUE) {
                    Log.e(TAG, "Could not link program: ${GLES20.glGetProgramInfoLog(program)}")
                    GLES20.glDeleteProgram(program)
                    return 0
                }
            }
            return program
        }

        private fun loadShader(shaderType: Int, source: String): Int {
            val shader = GLES20.glCreateShader(shaderType)
            if (shader != 0) {
                GLES20.glShaderSource(shader, source)
                GLES20.glCompileShader(shader)
                val compiled = IntArray(1)
                GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, compiled, 0)
                if (compiled[0] == 0) {
                    Log.e(TAG, "Could not compile shader $shaderType: ${GLES20.glGetShaderInfoLog(shader)}")
                    GLES20.glDeleteShader(shader)
                    return 0
                }
            }
            return shader
        }
    }
}

private const val VERTEX_SHADER = """
attribute vec4 aPosition;
attribute vec2 aTextureCoord;
varying vec2 vTextureCoord;
uniform mat4 uSTMatrix;
uniform vec2 uScale;

void main() {
    gl_Position = vec4(aPosition.x * uScale.x, aPosition.y * uScale.y, aPosition.z, aPosition.w);
    vTextureCoord = (uSTMatrix * vec4(aTextureCoord, 0.0, 1.0)).xy;
}
"""

private const val VIDEO_FRAGMENT_SHADER = """
#extension GL_OES_EGL_image_external : require
precision mediump float;
varying vec2 vTextureCoord;
uniform samplerExternalOES sTexture;

void main() {
    gl_FragColor = texture2D(sTexture, vTextureCoord);
}
"""

private const val STATIC_FRAGMENT_SHADER = """
precision mediump float;
varying vec2 vTextureCoord;
uniform sampler2D sTexture;

void main() {
    gl_FragColor = texture2D(sTexture, vec2(vTextureCoord.x, 1.0 - vTextureCoord.y));
}
"""

private class EglHelper {
    private var egl: EGL10? = null
    private var eglDisplay: EGLDisplay = EGL10.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL10.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL10.EGL_NO_SURFACE

    fun init(surfaceHolder: SurfaceHolder): Boolean {
        egl = EGLContext.getEGL() as EGL10
        eglDisplay = egl?.eglGetDisplay(EGL10.EGL_DEFAULT_DISPLAY) ?: return false

        val version = IntArray(2)
        if (!egl!!.eglInitialize(eglDisplay, version)) return false

        val configAttribs = intArrayOf(
            EGL10.EGL_RENDERABLE_TYPE, 4,
            EGL10.EGL_RED_SIZE, 8,
            EGL10.EGL_GREEN_SIZE, 8,
            EGL10.EGL_BLUE_SIZE, 8,
            EGL10.EGL_ALPHA_SIZE, 8,
            EGL10.EGL_NONE,
        )

        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        if (!egl!!.eglChooseConfig(eglDisplay, configAttribs, configs, 1, numConfigs) || numConfigs[0] == 0) {
            return false
        }
        val eglConfig = configs[0]

        val contextAttribs = intArrayOf(
            0x3098, 2,
            EGL10.EGL_NONE,
        )
        eglContext = egl!!.eglCreateContext(eglDisplay, eglConfig, EGL10.EGL_NO_CONTEXT, contextAttribs)
        if (eglContext == EGL10.EGL_NO_CONTEXT) return false

        eglSurface = egl!!.eglCreateWindowSurface(eglDisplay, eglConfig, surfaceHolder, null)
        if (eglSurface == EGL10.EGL_NO_SURFACE) return false

        return egl!!.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)
    }

    fun swapBuffers(): Boolean {
        return egl?.eglSwapBuffers(eglDisplay, eglSurface) ?: false
    }

    fun makeCurrent() {
        egl?.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)
    }

    fun release() {
        if (eglDisplay != EGL10.EGL_NO_DISPLAY) {
            egl?.eglMakeCurrent(eglDisplay, EGL10.EGL_NO_SURFACE, EGL10.EGL_NO_SURFACE, EGL10.EGL_NO_CONTEXT)
            if (eglSurface != EGL10.EGL_NO_SURFACE) {
                egl?.eglDestroySurface(eglDisplay, eglSurface)
            }
            if (eglContext != EGL10.EGL_NO_CONTEXT) {
                egl?.eglDestroyContext(eglDisplay, eglContext)
            }
            egl?.eglTerminate(eglDisplay)
        }
        eglDisplay = EGL10.EGL_NO_DISPLAY
        eglContext = EGL10.EGL_NO_CONTEXT
        eglSurface = EGL10.EGL_NO_SURFACE
    }
}
