package com.fadhid.lacipintar.worker

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.*
import com.fadhid.lacipintar.MainActivity
import com.fadhid.lacipintar.data.AppDatabase
import java.util.Calendar
import java.util.concurrent.TimeUnit

class DailyReminderWorker(
    private val appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val db = AppDatabase.getInstance(appContext)
        val dao = db.transactionDao()
        val savingsDao = db.savingsGoalDao()

        val startOfDay = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        val endOfDay = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 23)
            set(Calendar.MINUTE, 59)
            set(Calendar.SECOND, 59)
            set(Calendar.MILLISECOND, 999)
        }.timeInMillis

        val todayCount = dao.countTransactionsInRange(startOfDay, endOfDay)
        if (todayCount == 0) {
            sendNotification(
                notificationId = 1001,
                title = "Belum catat keuangan di Laci Pintar hari ini?",
                message = "Yuk catat pemasukan atau scan struk belanjamu agar cashflow tetap terkontrol!"
            )
        }

        val now = System.currentTimeMillis()
        val activeGoals = savingsDao.getActiveReminderGoals()
        val dueGoals = activeGoals.filter { goal ->
            if (goal.lastRemindedAt == 0L) {
                true
            } else {
                val intervalDays = goal.reminderIntervalDays.coerceAtLeast(1)
                val requiredMillis = (intervalDays * 24L * 60L * 60L * 1000L) - (2L * 60L * 60L * 1000L)
                (now - goal.lastRemindedAt) >= requiredMillis
            }
        }

        if (dueGoals.isNotEmpty()) {
            dueGoals.forEach { goal ->
                savingsDao.updateGoal(goal.copy(lastRemindedAt = now))
            }

            val message = if (dueGoals.size == 1) {
                val g = dueGoals.first()
                "Jadwal nabung \"${g.title}\" (${formatIntervalText(g.reminderIntervalDays)}) sudah tiba. Yuk sisihkan saldo dari dompetmu!"
            } else {
                val names = dueGoals.joinToString(", ") { it.title }
                "Ada ${dueGoals.size} target tabungan jatuh jadwal hari ini ($names). Yuk setor sekarang!"
            }

            sendNotification(
                notificationId = 1002,
                title = "Waktunya Menabung!",
                message = message
            )
        }

        return Result.success()
    }

    private fun formatIntervalText(days: Int): String = when (days) {
        1 -> "Harian"
        7 -> "Mingguan"
        30 -> "Bulanan"
        else -> "Tiap $days hari sekali"
    }

    private fun sendNotification(notificationId: Int, title: String, message: String) {
        val channelId = "lacipintar_daily_reminder"
        val manager = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        val channel = NotificationChannel(
            channelId,
            "Pengingat Keuangan & Tabungan",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "Mengingatkan pencatatan keuangan harian dan jadwal menabung"
        }
        manager.createNotificationChannel(channel)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ActivityCompat.checkSelfPermission(appContext, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }

        val intent = Intent(appContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        }
        val pendingIntent = PendingIntent.getActivity(
            appContext, notificationId, intent, PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(appContext, channelId)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .build()

        NotificationManagerCompat.from(appContext).notify(notificationId, notification)
    }

    companion object {
        fun scheduleDailyCheck(context: Context) {
            val now = Calendar.getInstance()
            val target = Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, 20)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                if (before(now)) add(Calendar.DAY_OF_YEAR, 1)
            }

            val initialDelay = target.timeInMillis - now.timeInMillis
            val dailyWork = PeriodicWorkRequestBuilder<DailyReminderWorker>(24, TimeUnit.HOURS)
                .setInitialDelay(initialDelay, TimeUnit.MILLISECONDS)
                .build()

            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                "LaciPintarDailyReminder",
                ExistingPeriodicWorkPolicy.KEEP,
                dailyWork
            )
        }
    }
}
