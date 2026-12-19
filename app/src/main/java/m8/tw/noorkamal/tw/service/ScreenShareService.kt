package m8.tw.noorkamal.tw.service

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.util.Log
import m8.tw.noorkamal.tw.agent.GeminiLiveEngine
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean

class ScreenShareService : Service() {

    companion object {
        const val ACTION_START = "m8.tw.noorkamal.tw.SCREEN_SHARE_START"
        const val ACTION_STOP = "m8.tw.noorkamal.tw.SCREEN_SHARE_STOP"
        const val EXTRA_RESULT_CODE = "screen_result_code"
        const val EXTRA_DATA = "screen_result_data"

        private const val CHANNEL_ID = "tw_screen_share"
        private const val NOTIFICATION_ID = 73

        @Volatile var isRunning = false
            private set
    }

    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var lastFrameTime = 0L
    private val stopping = AtomicBoolean(false)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSharing()
            stopSelf()
            return START_NOT_STICKY
        }

        if (intent?.action != ACTION_START || isRunning) return START_NOT_STICKY

        createChannel()
        val notification = buildNotification()

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (e: Exception) {
            Log.e("TWScreenShare", "Foreground start failed", e)
            stopSelf()
            return START_NOT_STICKY
        }

        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
        val data = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(EXTRA_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(EXTRA_DATA)
        }

        if (resultCode != Activity.RESULT_OK || data == null) {
            stopSelf()
            return START_NOT_STICKY
        }

        startProjection(resultCode, data)
        return START_NOT_STICKY
    }

    private fun startProjection(resultCode: Int, data: Intent) {
        try {
            val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val media = manager.getMediaProjection(resultCode, data) ?: run {
                stopSelf()
                return
            }
            projection = media

            val metrics = resources.displayMetrics
            val width = metrics.widthPixels
            val height = metrics.heightPixels
            val density = metrics.densityDpi

            thread = HandlerThread("TW-ScreenShare").apply { start() }
            handler = Handler(thread!!.looper)

            val imageReader = ImageReader.newInstance(
                width, height, PixelFormat.RGBA_8888, 2
            )
            reader = imageReader

            media.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    stopSharing()
                    stopSelf()
                }
            }, handler)

            display = media.createVirtualDisplay(
                "TW-Live-Screen",
                width,
                height,
                density,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader.surface,
                null,
                handler
            )

            imageReader.setOnImageAvailableListener({ source ->
                val image = try { source.acquireLatestImage() } catch (_: Exception) { null }
                    ?: return@setOnImageAvailableListener

                try {
                    val now = System.currentTimeMillis()
                    if (now - lastFrameTime >= 1000L) {
                        lastFrameTime = now
                        imageToJpeg(image)?.let { jpeg ->
                            FloatingBubbleService.sendScreenFrame(jpeg)
                        }
                    }
                } catch (e: Exception) {
                    Log.w("TWScreenShare", "Frame error", e)
                } finally {
                    image.close()
                }
            }, handler)

            isRunning = true
        } catch (e: Exception) {
            Log.e("TWScreenShare", "Projection start failed", e)
            stopSharing()
            stopSelf()
        }
    }

    private fun imageToJpeg(image: Image): ByteArray? {
        val plane = image.planes.firstOrNull() ?: return null
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        if (pixelStride <= 0 || rowStride <= 0) return null

        val paddedWidth = rowStride / pixelStride
        val full = Bitmap.createBitmap(paddedWidth, image.height, Bitmap.Config.ARGB_8888)

        try {
            plane.buffer.rewind()
            full.copyPixelsFromBuffer(plane.buffer)

            val cropped = Bitmap.createBitmap(full, 0, 0, image.width, image.height)
            try {
                val scale = minOf(1f, 720f / maxOf(cropped.width, cropped.height))
                val scaled = if (scale < 1f) {
                    Bitmap.createScaledBitmap(
                        cropped,
                        (cropped.width * scale).toInt().coerceAtLeast(1),
                        (cropped.height * scale).toInt().coerceAtLeast(1),
                        true
                    )
                } else cropped

                try {
                    return ByteArrayOutputStream().use { out ->
                        scaled.compress(Bitmap.CompressFormat.JPEG, 60, out)
                        out.toByteArray()
                    }
                } finally {
                    if (scaled !== cropped) scaled.recycle()
                }
            } finally {
                cropped.recycle()
            }
        } finally {
            full.recycle()
        }
    }

    private fun stopSharing() {
        if (!stopping.compareAndSet(false, true)) return
        isRunning = false

        try { reader?.setOnImageAvailableListener(null, null) } catch (_: Exception) {}
        try { display?.release() } catch (_: Exception) {}
        display = null

        try { reader?.close() } catch (_: Exception) {}
        reader = null

        try { projection?.stop() } catch (_: Exception) {}
        projection = null

        thread?.quitSafely()
        thread = null
        handler = null

        try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (_: Exception) {}
    }

    override fun onDestroy() {
        stopSharing()
        super.onDestroy()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "TW Live Screen Sharing",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val stopIntent = Intent(this, ScreenShareService::class.java).apply {
            action = ACTION_STOP
        }
        val pending = PendingIntent.getService(
            this, 74, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }

        return builder
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setContentTitle("TW Screen Sharing")
            .setContentText("Screen sharing is active")
            .setOngoing(true)
            .addAction(android.R.drawable.ic_media_pause, "Stop", pending)
            .build()
    }
}
