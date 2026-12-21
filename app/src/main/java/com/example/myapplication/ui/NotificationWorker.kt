package com.example.myapplication

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.myapplication.data.v9.db.PharmacyDatabaseV9
import java.time.LocalDate
import java.time.ZoneId

class NotificationWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        return try {
            val database = PharmacyDatabaseV9.getDatabase(applicationContext)
            val zone = ZoneId.systemDefault()
            val today = LocalDate.now(zone)
            val defaultThreshold = database.settingDao().getValue("low_stock_threshold")
                ?.toLongOrNull()?.coerceIn(1L, 100000L) ?: 2L
            val expiryDays = database.settingDao().getValue("expiry_alert_days")
                ?.toLongOrNull()?.coerceIn(1L, 365L) ?: 90L

            val lowStockCount = database.reportDao().lowStockCount(defaultThreshold)
            val expiringSoonCount = database.reportDao().expiringBatchCount(
                today.toEpochDay(),
                today.plusDays(expiryDays).toEpochDay()
            )
            if (lowStockCount > 0 || expiringSoonCount > 0) {
                showNotification(applicationContext, lowStockCount, expiringSoonCount)
            }
            Result.success()
        } catch (_: Exception) {
            Result.retry()
        }
    }

    private fun showNotification(context: Context, lowStock: Int, expiring: Int) {
        val channelId = "pharmacy_daily_alerts"
        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "التنبيهات اليومية للصيدلية",
                NotificationManager.IMPORTANCE_HIGH
            )
            notificationManager.createNotificationChannel(channel)
        }

        val message = StringBuilder("تذكير يومي:\n")
        if (lowStock > 0) message.append("- لديك $lowStock صنف عند حد إعادة الطلب.\n")
        if (expiring > 0) message.append("- لديك $expiring دفعة ضمن فترة تنبيه الصلاحية.")

        val notification = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle("تنبيهات الصيدلية")
            .setContentText(message.toString())
            .setStyle(NotificationCompat.BigTextStyle().bigText(message.toString()))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .build()

        notificationManager.notify(1, notification)
    }
}
