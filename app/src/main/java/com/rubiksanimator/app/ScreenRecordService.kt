package com.rubiksanimator.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import androidx.core.app.NotificationCompat
import java.io.File

/**
 * Foreground service that captures the screen via MediaProjection and records it
 * to an MP4 (H.264) file using MediaRecorder. Receives the projection intent
 * granted by the user, runs for the requested duration, then stops and saves.
 */
class ScreenRecordService : Service() {

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var mediaRecorder: MediaRecorder? = null
    private var outputUri: Uri? = null
    private var outputFile: File? = null
    private var outputPfd: ParcelFileDescriptor? = null
    private var stopAtUptime: Long = 0
    private val stopChecker = object : Runnable {
        override fun run() {
            if (SystemClock.uptimeMillis() >= stopAtUptime) {
                stopRecording()
                return
            }
            handler.postDelayed(this, 100)
        }
    }
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
                val data = intent.getParcelableExtra<Intent>(EXTRA_RESULT_DATA)
                val width = intent.getIntExtra(EXTRA_WIDTH, 720)
                val height = intent.getIntExtra(EXTRA_HEIGHT, 1280)
                val dpi = intent.getIntExtra(EXTRA_DPI, 1)
                val durationMs = intent.getLongExtra(EXTRA_DURATION, 5000L)
                val greenScreen = intent.getBooleanExtra(EXTRA_GREEN_SCREEN, false)
                if (data == null) {
                    broadcastError("Missing projection intent")
                    stopSelf()
                    return START_NOT_STICKY
                }
                startForegroundWithNotification()
                startRecording(resultCode, data, width, height, dpi, durationMs, greenScreen)
            }
            ACTION_STOP -> stopRecording()
        }
        return START_NOT_STICKY
    }

    private fun startForegroundWithNotification() {
        val channelId = CHANNEL_ID
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm.getNotificationChannel(channelId) == null) {
            nm.createNotificationChannel(
                NotificationChannel(channelId, getString(R.string.record_channel_name),
                    NotificationManager.IMPORTANCE_LOW)
            )
        }
        val notification: Notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle(getString(R.string.record_notification_title))
            .setContentText(getString(R.string.record_notification_text))
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setOngoing(true)
            .build()
        // Android 14+ requires the type when starting a mediaProjection foreground service
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification,
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun startRecording(resultCode: Int, data: Intent, width: Int, height: Int, dpi: Int, durationMs: Long, greenScreen: Boolean) {
        try {
            val projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            mediaProjection = projectionManager.getMediaProjection(resultCode, data)
            mediaProjection?.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() { cleanup() }
            }, handler)

            val recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(this)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }
            recorder.setVideoSource(MediaRecorder.VideoSource.SURFACE)
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            recorder.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
            recorder.setVideoSize(width, height)
            recorder.setVideoEncodingBitRate(10_000_000)
            recorder.setVideoFrameRate(30)
            recorder.setOrientationHint(0)

            val (uri, pfd) = prepareOutput(greenScreen)
            outputUri = uri
            outputPfd = pfd
            val fd = pfd?.fileDescriptor ?: run {
                broadcastError("Cannot open output file")
                stopSelf()
                return
            }
            recorder.setOutputFile(fd)

            recorder.prepare()
            recorder.start()
            mediaRecorder = recorder

            // Create the virtual display feeding the recorder surface
            virtualDisplay = mediaProjection?.createVirtualDisplay(
                "RubiksCubeDisplay",
                width, height, dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                recorder.surface, null, handler
            )

            // Schedule automatic stop after the animation duration
            stopAtUptime = SystemClock.uptimeMillis() + durationMs
            handler.postDelayed(stopChecker, 100)

            Log.d(TAG, "Recording started: ${width}x${height} for ${durationMs}ms")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start recording", e)
            broadcastError(e.message ?: "Unknown error")
            cleanup()
            stopSelf()
        }
    }

    private fun prepareOutput(greenScreen: Boolean): Pair<Uri?, ParcelFileDescriptor?> {
        val suffix = if (greenScreen) "_green" else ""
        val fileName = "rubiks${suffix}_${System.currentTimeMillis()}.mp4"
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
                put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/RubiksCubeAnimator")
            }
            val uri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            val pfd = uri?.let { contentResolver.openFileDescriptor(it, "w") }
            Pair(uri, pfd)
        } else {
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES),
                "RubiksCubeAnimator"
            )
            if (!dir.exists()) dir.mkdirs()
            val file = File(dir, fileName)
            outputFile = file
            val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_WRITE)
            Pair(Uri.fromFile(file), pfd)
        }
    }

    fun stopRecording() {
        handler.removeCallbacks(stopChecker)
        try { mediaRecorder?.stop() } catch (_: Exception) {}
        try { mediaRecorder?.release() } catch (_: Exception) {}
        mediaRecorder = null
        try { virtualDisplay?.release() } catch (_: Exception) {}
        virtualDisplay = null
        try { mediaProjection?.stop() } catch (_: Exception) {}
        // Close the output file descriptor (this finalizes the mp4 header)
        try { outputPfd?.close() } catch (_: Exception) {}
        outputPfd = null

        // Notify listeners on the main thread
        val path = outputUri?.toString() ?: outputFile?.absolutePath
        if (path != null) {
            sendBroadcast(Intent(ACTION_RECORD_COMPLETE).apply {
                setPackage(packageName)
                putExtra(EXTRA_OUTPUT_PATH, path)
            })
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun cleanup() {
        // Called from MediaProjection.onStop()
        try { outputPfd?.close() } catch (_: Exception) {}
        outputPfd = null
        try { virtualDisplay?.release() } catch (_: Exception) {}
        virtualDisplay = null
        mediaProjection = null
    }

    private fun broadcastError(message: String) {
        sendBroadcast(Intent(ACTION_RECORD_ERROR).apply {
            setPackage(packageName)
            putExtra(EXTRA_ERROR_MSG, message)
        })
    }

    override fun onDestroy() {
        handler.removeCallbacks(stopChecker)
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.rubiksanimator.app.START_RECORD"
        const val ACTION_STOP = "com.rubiksanimator.app.STOP_RECORD"
        const val ACTION_RECORD_COMPLETE = "com.rubiksanimator.app.RECORD_COMPLETE"
        const val ACTION_RECORD_ERROR = "com.rubiksanimator.app.RECORD_ERROR"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val EXTRA_WIDTH = "width"
        const val EXTRA_HEIGHT = "height"
        const val EXTRA_DPI = "dpi"
        const val EXTRA_DURATION = "duration_ms"
        const val EXTRA_GREEN_SCREEN = "green_screen"
        const val EXTRA_OUTPUT_PATH = "output_path"
        const val EXTRA_ERROR_MSG = "error_msg"
        private const val CHANNEL_ID = "screen_record"
        private const val NOTIFICATION_ID = 7777
        private const val TAG = "ScreenRecordService"
    }
}
