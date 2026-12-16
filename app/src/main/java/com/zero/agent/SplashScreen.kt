package com.zero.agent

import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.view.Surface
import android.view.TextureView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.delay
import kotlin.math.max

// Same as the first video frame and the window background, so there is no black flash
private val SplashBackground = Color(0xFF40030E)

@Composable
fun SplashScreen(onFinished: () -> Unit) {
    val finish by rememberUpdatedState(onFinished)
    val player = remember { MediaPlayer() }

    DisposableEffect(Unit) {
        onDispose { player.release() }
    }
    // Safety net: never stay stuck on the splash if the video cannot play
    LaunchedEffect(Unit) {
        delay(4500)
        finish()
    }

    Box(modifier = Modifier.fillMaxSize().background(SplashBackground)) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { context ->
                TextureView(context).apply {
                    isOpaque = false
                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                        private var surface: Surface? = null

                        override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
                            runCatching {
                                surface = Surface(texture)
                                context.resources.openRawResourceFd(R.raw.zero_splash).use {
                                    player.setDataSource(it.fileDescriptor, it.startOffset, it.length)
                                }
                                player.setSurface(surface)
                                player.setOnPreparedListener {
                                    centerCrop(it.videoWidth, it.videoHeight)
                                    it.start()
                                }
                                player.setOnCompletionListener { finish() }
                                player.setOnErrorListener { _, _, _ ->
                                    finish()
                                    true
                                }
                                player.prepareAsync()
                            }.onFailure { finish() }
                        }

                        override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {
                            runCatching { centerCrop(player.videoWidth, player.videoHeight) }
                        }

                        override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
                            runCatching { player.setSurface(null) }
                            surface?.release()
                            surface = null
                            return true
                        }

                        override fun onSurfaceTextureUpdated(texture: SurfaceTexture) {}
                    }
                }
            }
        )
    }
}

private fun TextureView.centerCrop(videoWidth: Int, videoHeight: Int) {
    if (videoWidth == 0 || videoHeight == 0 || width == 0 || height == 0) return
    val scale = max(width.toFloat() / videoWidth, height.toFloat() / videoHeight)
    setTransform(Matrix().apply {
        setScale(videoWidth * scale / width, videoHeight * scale / height, width / 2f, height / 2f)
    })
}
