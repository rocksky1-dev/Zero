package com.zero.agent.tools

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioManager
import android.provider.MediaStore
import android.view.KeyEvent
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

class MediaToolHandler(private val context: Context) {

    fun execute(toolName: String, args: JSONObject): JSONObject {
        return runCatching {
            when (toolName) {
                "play_media" -> {
                    dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY)
                    ok().put("message", "Sent media Play event.")
                }

                "pause_media" -> {
                    dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PAUSE)
                    ok().put("message", "Sent media Pause event.")
                }

                "next_track" -> {
                    dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT)
                    ok().put("message", "Sent media Next Track event.")
                }

                "take_photo" -> {
                    val intent = Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(intent)
                    ok().put("message", "Opened Camera app.")
                }

                "record_audio" -> {
                    val intent = Intent(MediaStore.Audio.Media.RECORD_SOUND_ACTION).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(intent)
                    ok().put("message", "Opened system voice recorder.")
                }

                "crop_image" -> {
                    val src = File(args.optString("path"))
                    if (!src.exists()) return@runCatching err("Image not found: ${src.absolutePath}")
                    val bmp = BitmapFactory.decodeFile(src.absolutePath) ?: return@runCatching err("Could not decode image.")
                    val x = args.optInt("x").coerceIn(0, bmp.width - 1)
                    val y = args.optInt("y").coerceIn(0, bmp.height - 1)
                    val w = args.optInt("w").coerceIn(1, bmp.width - x)
                    val h = args.optInt("h").coerceIn(1, bmp.height - y)
                    val cropped = Bitmap.createBitmap(bmp, x, y, w, h)
                    val out = File(src.parentFile, "cropped_${src.name}")
                    FileOutputStream(out).use { cropped.compress(Bitmap.CompressFormat.PNG, 95, it) }
                    bmp.recycle()
                    cropped.recycle()
                    ok().put("output_path", out.absolutePath)
                }

                "resize_image" -> {
                    val src = File(args.optString("path"))
                    if (!src.exists()) return@runCatching err("Image not found: ${src.absolutePath}")
                    val bmp = BitmapFactory.decodeFile(src.absolutePath) ?: return@runCatching err("Could not decode image.")
                    val w = args.optInt("width", 512).coerceIn(16, 4096)
                    val h = args.optInt("height", 512).coerceIn(16, 4096)
                    val resized = Bitmap.createScaledBitmap(bmp, w, h, true)
                    val out = File(src.parentFile, "resized_${src.name}")
                    FileOutputStream(out).use { resized.compress(Bitmap.CompressFormat.PNG, 95, it) }
                    bmp.recycle()
                    resized.recycle()
                    ok().put("output_path", out.absolutePath)
                }

                "scan_qr", "ocr_image" -> {
                    JSONObject().apply {
                        put("ok", false)
                        put("android_limitation", true)
                        put("error", "'$toolName' requires on-device ML Kit / CameraX dependency not bundled in this lightweight APK.")
                    }
                }

                else -> err("Unknown media tool: $toolName")
            }
        }.getOrElse { err(it.message ?: "Media action failed.") }
    }

    private fun dispatchMediaKey(keyCode: Int) {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
    }

    private fun ok() = JSONObject().put("ok", true)
    private fun err(msg: String) = JSONObject().put("ok", false).put("error", msg)
}
