package com.venice.so2esp

import android.app.*
import android.content.Intent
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
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarker
import java.io.File
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class OverlayService : Service() {

    companion object {
        const val ACTION_START = "start"
        const val ACTION_STOP = "stop"
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
        private const val TAG = "so2esp"
        private const val CH = "esp"
        private const val MODEL = "pose_landmarker_lite.task"
        private const val URL_M =
            "https://storage.googleapis.com/mediapipe-models/pose_landmarker/pose_landmarker_lite/float16/1/pose_landmarker_lite.task"
    }

    private var projection: MediaProjection? = null
    private var vd: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var landmarker: PoseLandmarker? = null
    private var overlay: EspView? = null
    private var wm: WindowManager? = null
    private var display: Display? = null
    private val busy = AtomicBoolean(false)
    private val worker = Executors.newSingleThreadExecutor()
    private val thread = HandlerThread("esp").apply { start() }
    private val handler = Handler(thread.looper)

    private val rotationListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(id: Int) {}
        override fun onDisplayRemoved(id: Int) {}
        override fun onDisplayChanged(id: Int) { handler.post { rebuild() } }
    }

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { stopSelf(); return START_NOT_STICKY }
            ACTION_START -> {
                startForeground()
                val code = intent.getIntExtra(EXTRA_CODE, 0)
                val data = intent.getParcelableExtra<Intent>(EXTRA_DATA)
                if (data != null) handler.post { boot(code, data) }
            }
        }
        return START_STICKY
    }

    private fun startForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26)
            nm.createNotificationChannel(
                NotificationChannel(CH, "ESP", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 0,
            Intent(this, OverlayService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(this, CH)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("ESP работает")
            .addAction(0, "Стоп", stop)
            .build()
        if (Build.VERSION.SDK_INT >= 29)
            startForeground(1, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        else startForeground(1, n)
    }

    private fun boot(code: Int, data: Intent) {
        wm = getSystemService(WindowManager::class.java)
        addOverlay()

        val file = File(filesDir, MODEL)
        if (!file.exists()) {
            try {
                URL(URL_M).openStream().use { input ->
                    file.outputStream().use { input.copyTo(it) }
                }
            } catch (e: Exception) { Log.e(TAG, "model dl", e) }
        }

        val opts = PoseLandmarker.PoseLandmarkerOptions.builder()
            .setBaseOptions(BaseOptions.builder()
                .setModelAssetPath(file.absolutePath)
                .setDelegate(Delegate.GPU).build())
            .setRunningMode(RunningMode.LIVE_STREAM)
            .setNumPoses(5)
            .setMinPoseDetectionConfidence(0.3f)
            .setMinPosePresenceConfidence(0.3f)
            .setMinTrackingConfidence(0.3f)
            .setResultListener { r, _ -> overlay?.setPoses(r.landmarks()) }
            .setErrorListener { e -> Log.e(TAG, "mp", e) }
            .build()

        landmarker = try { PoseLandmarker.createFromOptions(this, opts) }
        catch (e: Exception) {
            val cpu = PoseLandmarker.PoseLandmarkerOptions.builder()
                .setBaseOptions(BaseOptions.builder().setModelAssetPath(file.absolutePath).build())
                .setRunningMode(RunningMode.LIVE_STREAM)
                .setNumPoses(5)
                .setMinPoseDetectionConfidence(0.3f)
                .setResultListener { r, _ -> overlay?.setPoses(r.landmarks()) }
                .setErrorListener { e2 -> Log.e(TAG, "mp", e2) }
                .build()
            PoseLandmarker.createFromOptions(this, cpu)
        }

        val mpm = getSystemService(MediaProjectionManager::class.java)
        val p = mpm.getMediaProjection(code, data) ?: return
        projection = p
        p.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { stopSelf() }
        }, handler)

        val dm = getSystemService(DisplayManager::class.java)
        display = dm.getDisplay(Display.DEFAULT_DISPLAY)
        dm.registerDisplayListener(rotationListener, handler)

        rebuild()
    }

    private fun addOverlay() {
        val v = EspView(this)
        overlay = v
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT)
        lp.gravity = Gravity.TOP or Gravity.START
        wm?.addView(v, lp)
    }

    private fun rebuild() {
        val d = display ?: return
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION") d.getRealMetrics(dm)
        val rot = d.rotation
        val w = (if (rot == 0 || rot == 2) dm.widthPixels else dm.heightPixels) / 2
        val h = (if (rot == 0 || rot == 2) dm.heightPixels else dm.widthPixels) / 2

        reader?.close()
        vd?.release()

        val r = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        reader = r
        r.setOnImageAvailableListener({ ir ->
            val img = ir.acquireLatestImage() ?: return@setOnImageAvailableListener
            if (!busy.compareAndSet(false, true)) { img.close(); return@setOnImageAvailableListener }
            worker.execute {
                try {
                    val bmp = toBitmap(img, w, h)
                    landmarker?.detectAsync(BitmapImageBuilder(bmp).build(),
                        System.currentTimeMillis())
                    bmp.recycle()
                } catch (e: Exception) { Log.e(TAG, "frame", e) }
                finally { busy.set(false); img.close() }
            }
        }, handler)

        vd = projection?.createVirtualDisplay("esp", w, h, dm.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, handler)
    }

    private fun toBitmap(img: Image, w: Int, h: Int): Bitmap {
        val plane = img.planes[0]
        val pad = plane.rowStride - plane.pixelStride * w
        val raw = Bitmap.createBitmap(w + pad / plane.pixelStride, h, Bitmap.Config.ARGB_8888)
        raw.copyPixelsFromBuffer(plane.buffer)
        val out = Bitmap.createBitmap(raw, 0, 0, w, h)
        raw.recycle()
        return out
    }

    override fun onDestroy() {
        try { reader?.close() } catch (_: Exception) {}
        try { vd?.release() } catch (_: Exception) {}
        try { projection?.stop() } catch (_: Exception) {}
        try { landmarker?.close() } catch (_: Exception) {}
        overlay?.let { try { wm?.removeView(it) } catch (_: Exception) {} }
        getSystemService(DisplayManager::class.java)?.unregisterDisplayListener(rotationListener)
        worker.shutdown()
        thread.quitSafely()
        super.onDestroy()
    }
}
