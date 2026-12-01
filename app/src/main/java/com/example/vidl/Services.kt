package com.example.vidl

import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
        Notifier.createChannels(this)
        Engine.init(this)
    }
}

/**
 * Dịch vụ nền: chỉ để báo hệ thống rằng app đang tải, tránh bị tắt khi bạn chuyển sang app khác.
 * Việc tải thật do Engine làm.
 */
class DownloadService : Service() {
    companion object {
        @Volatile var instance: DownloadService? = null
            private set
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val (title, text) = Engine.ongoingText()
        val n = Notifier.buildOngoing(this, title, text, -1)
        try {
            // Luôn gọi startForeground trước, kể cả khi sắp dừng, để Android không báo lỗi
            startForeground(Notifier.ID_ONGOING, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } catch (_: Exception) {
            stopSelf()
            return START_NOT_STICKY
        }
        instance = this
        if (Engine.active == 0) finish()
        return START_NOT_STICKY
    }

    /** Gọi trên luồng chính. */
    fun finish() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }
}

object Notifier {
    const val ID_ONGOING = 1
    private const val CH_ONGOING = "ongoing"
    private const val CH_RESULT = "result"

    private fun nm(ctx: Context) = ctx.getSystemService(NotificationManager::class.java)

    fun createChannels(ctx: Context) {
        val m = nm(ctx) ?: return
        m.createNotificationChannel(
            NotificationChannel(CH_ONGOING, "Đang tải", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Tiến độ tải video"
                setShowBadge(false)
            }
        )
        m.createNotificationChannel(
            NotificationChannel(CH_RESULT, "Kết quả tải", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Báo khi tải xong hoặc gặp lỗi"
            }
        )
    }

    private fun openApp(ctx: Context): PendingIntent =
        PendingIntent.getActivity(
            ctx, 0,
            Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

    fun buildOngoing(ctx: Context, title: String, text: String, pct: Int): Notification =
        NotificationCompat.Builder(ctx, CH_ONGOING)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setProgress(100, pct.coerceAtLeast(0), pct < 0)
            .setContentIntent(openApp(ctx))
            .build()

    fun ongoing(ctx: Context, title: String, text: String, pct: Int) {
        try { nm(ctx)?.notify(ID_ONGOING, buildOngoing(ctx, title, text, pct)) } catch (_: Exception) {}
    }

    fun cancelOngoing(ctx: Context) {
        try { nm(ctx)?.cancel(ID_ONGOING) } catch (_: Exception) {}
    }

    fun done(ctx: Context, t: Task) {
        val item = t.result ?: return
        val view = Intent(Intent.ACTION_VIEW).setDataAndType(item.uri, item.mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        val pi = PendingIntent.getActivity(
            ctx, 1000 + t.id, view, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n = NotificationCompat.Builder(ctx, CH_RESULT)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("Đã tải xong")
            .setContentText(t.title ?: item.name)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        try { nm(ctx)?.notify(1000 + t.id, n) } catch (_: Exception) {}
    }

    fun failed(ctx: Context, t: Task) {
        val n = NotificationCompat.Builder(ctx, CH_RESULT)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle("Không tải được · ${t.site.name}")
            .setContentText(t.hint ?: t.url)
            .setStyle(NotificationCompat.BigTextStyle().bigText(t.hint ?: t.url))
            .setAutoCancel(true)
            .setContentIntent(openApp(ctx))
            .build()
        try { nm(ctx)?.notify(1000 + t.id, n) } catch (_: Exception) {}
    }
}
