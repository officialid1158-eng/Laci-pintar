package com.fadhid.lacipintar

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.widget.RemoteViews
import com.fadhid.lacipintar.data.AppDatabase
import com.fadhid.lacipintar.data.TransactionEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

open class ExpenseWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        if (appWidgetIds.isEmpty()) return
        refreshWidgetsAsync(context, appWidgetManager, appWidgetIds, goAsync())
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle
    ) {
        refreshWidgetsAsync(context, appWidgetManager, intArrayOf(appWidgetId), goAsync())
    }

    companion object {
        fun updateAllWidgets(context: Context) {
            val appWidgetManager = AppWidgetManager.getInstance(context)
            val providers = listOf(
                ExpenseWidgetProvider::class.java,
                ExpenseWidgetSmallProvider::class.java,
                ExpenseWidgetMediumProvider::class.java,
                ExpenseWidgetLargeProvider::class.java
            )
            val allIds = mutableListOf<Int>()
            providers.forEach { cls ->
                val ids = appWidgetManager.getAppWidgetIds(ComponentName(context, cls))
                ids.forEach { allIds.add(it) }
            }
            if (allIds.isNotEmpty()) {
                refreshWidgetsAsync(context, appWidgetManager, allIds.toIntArray(), null)
            }
        }

        private fun refreshWidgetsAsync(
            context: Context,
            appWidgetManager: AppWidgetManager,
            appWidgetIds: IntArray,
            pendingResult: BroadcastReceiver.PendingResult?
        ) {
            val appContext = context.applicationContext
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    val transactions = try {
                        AppDatabase.getInstance(appContext).transactionDao().getAllTransactionsOnce()
                    } catch (_: Exception) {
                        emptyList()
                    }

                    val launchIntent = Intent(appContext, MainActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                    }
                    val pendingIntent = PendingIntent.getActivity(
                        appContext,
                        101,
                        launchIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    )

                    for (widgetId in appWidgetIds) {
                        val info = appWidgetManager.getAppWidgetInfo(widgetId)
                        val options = appWidgetManager.getAppWidgetOptions(widgetId)

                        val defaultW = when (info?.provider?.className) {
                            ExpenseWidgetSmallProvider::class.java.name -> 160
                            ExpenseWidgetLargeProvider::class.java.name -> 320
                            else -> 320
                        }
                        val defaultH = when (info?.provider?.className) {
                            ExpenseWidgetSmallProvider::class.java.name -> 160
                            ExpenseWidgetLargeProvider::class.java.name -> 230
                            else -> 155
                        }

                        val minW = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0)
                        val minH = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0)
                        val widthDp = if (minW > 0) minW else defaultW
                        val heightDp = if (minH > 0) minH else defaultH

                        val bitmap = ExpenseWidgetHelper.renderWidgetBitmap(
                            context = appContext,
                            widthDp = widthDp,
                            heightDp = heightDp,
                            transactions = transactions
                        )

                        val views = RemoteViews(appContext.packageName, R.layout.widget_expense_donut).apply {
                            setImageViewBitmap(R.id.widget_canvas_image, bitmap)
                            setOnClickPendingIntent(R.id.widget_root, pendingIntent)
                        }
                        appWidgetManager.updateAppWidget(widgetId, views)
                    }
                } finally {
                    pendingResult?.finish()
                }
            }
        }
    }
}

class ExpenseWidgetSmallProvider : ExpenseWidgetProvider()
class ExpenseWidgetMediumProvider : ExpenseWidgetProvider()
class ExpenseWidgetLargeProvider : ExpenseWidgetProvider()

object ExpenseWidgetHelper {
    private const val PREFS_NAME = "lacipintar_prefs"
    private const val KEY_HAS_CUSTOM_BG = "widget_has_custom_bg"
    private const val KEY_OVERLAY_ALPHA = "widget_overlay_alpha"
    private const val BG_FILENAME = "widget_custom_bg.jpg"

    private val SLICE_COLORS = intArrayOf(
        Color.parseColor("#FF6B6B"),
        Color.parseColor("#38BDF8"),
        Color.parseColor("#A855F7"),
        Color.parseColor("#34D399"),
        Color.parseColor("#FBBF24"),
        Color.parseColor("#F472B6"),
        Color.parseColor("#818CF8")
    )

    private data class CategorySlice(
        val name: String,
        val amount: Long,
        val percent: Int,
        val color: Int
    )

    fun hasCustomBackground(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val file = File(context.filesDir, BG_FILENAME)
        return prefs.getBoolean(KEY_HAS_CUSTOM_BG, false) && file.exists()
    }

    fun getOverlayAlpha(context: Context): Float {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getFloat(KEY_OVERLAY_ALPHA, 0.58f).coerceIn(0.20f, 0.88f)
    }

    fun setOverlayAlpha(context: Context, alpha: Float) {
        val clamped = alpha.coerceIn(0.20f, 0.88f)
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putFloat(KEY_OVERLAY_ALPHA, clamped)
            .apply()
        ExpenseWidgetProvider.updateAllWidgets(context)
    }

    suspend fun saveCustomBackground(context: Context, uri: Uri): Boolean = withContext(Dispatchers.IO) {
        try {
            val rawBitmap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val source = ImageDecoder.createSource(context.contentResolver, uri)
                ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    val maxSide = max(info.size.width, info.size.height)
                    if (maxSide > 900) {
                        val scale = 900f / maxSide.toFloat()
                        decoder.setTargetSize(
                            max(1, (info.size.width * scale).roundToInt()),
                            max(1, (info.size.height * scale).roundToInt())
                        )
                    }
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
            } else {
                @Suppress("DEPRECATION")
                MediaStore.Images.Media.getBitmap(context.contentResolver, uri)
            }

            val maxDim = max(rawBitmap.width, rawBitmap.height)
            val scaledBitmap = if (maxDim > 900) {
                val ratio = 900f / maxDim.toFloat()
                Bitmap.createScaledBitmap(
                    rawBitmap,
                    max(1, (rawBitmap.width * ratio).roundToInt()),
                    max(1, (rawBitmap.height * ratio).roundToInt()),
                    true
                )
            } else {
                rawBitmap
            }

            val outFile = File(context.filesDir, BG_FILENAME)
            FileOutputStream(outFile).use { out ->
                scaledBitmap.compress(Bitmap.CompressFormat.JPEG, 88, out)
            }

            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_HAS_CUSTOM_BG, true)
                .apply()

            withContext(Dispatchers.Main) {
                ExpenseWidgetProvider.updateAllWidgets(context)
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    fun clearCustomBackground(context: Context) {
        val file = File(context.filesDir, BG_FILENAME)
        if (file.exists()) {
            file.delete()
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_HAS_CUSTOM_BG, false)
            .apply()
        ExpenseWidgetProvider.updateAllWidgets(context)
    }

    fun renderWidgetBitmap(
        context: Context,
        widthDp: Int,
        heightDp: Int,
        transactions: List<TransactionEntity>
    ): Bitmap {
        val safeW = widthDp.coerceIn(120, 520).toFloat()
        val safeH = heightDp.coerceIn(110, 420).toFloat()

        // Jaga total piksel <= 165.000 agar aman di bawah batas memori RemoteViews Android
        val maxPixels = 165_000f
        val idealScale = 2.0f
        val areaAtIdeal = (safeW * idealScale) * (safeH * idealScale)
        val scale = if (areaAtIdeal > maxPixels) {
            sqrt(maxPixels / (safeW * safeH))
        } else {
            idealScale
        }

        val widthPx = max(220, (safeW * scale).roundToInt())
        val heightPx = max(200, (safeH * scale).roundToInt())

        val bitmap = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        val rect = RectF(0f, 0f, widthPx.toFloat(), heightPx.toFloat())
        val cornerRadius = min(widthPx, heightPx) * 0.12f
        val clipPath = Path().apply {
            addRoundRect(rect, cornerRadius, cornerRadius, Path.Direction.CW)
        }
        canvas.save()
        canvas.clipPath(clipPath)

        // 1. Latar Belakang (Foto Custom atau Gradien Gelap Default)
        val bgFile = File(context.filesDir, BG_FILENAME)
        val customDrawn = if (hasCustomBackground(context) && bgFile.exists()) {
            val bgBmp = BitmapFactory.decodeFile(bgFile.absolutePath)
            if (bgBmp != null) {
                val srcRatio = bgBmp.width.toFloat() / bgBmp.height.toFloat()
                val dstRatio = widthPx.toFloat() / heightPx.toFloat()
                val dstRect = if (srcRatio > dstRatio) {
                    val newW = heightPx * srcRatio
                    val left = (widthPx - newW) / 2f
                    RectF(left, 0f, left + newW, heightPx.toFloat())
                } else {
                    val newH = widthPx / srcRatio
                    val top = (heightPx - newH) / 2f
                    RectF(0f, top, widthPx.toFloat(), top + newH)
                }
                val imgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                canvas.drawBitmap(bgBmp, null, dstRect, imgPaint)

                val overlayPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    val alphaInt = (getOverlayAlpha(context) * 255).roundToInt().coerceIn(40, 230)
                    color = Color.argb(alphaInt, 12, 16, 26)
                }
                canvas.drawRect(rect, overlayPaint)
                true
            } else {
                false
            }
        } else {
            false
        }

        if (!customDrawn) {
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f, 0f, widthPx.toFloat(), heightPx.toFloat(),
                    intArrayOf(
                        Color.parseColor("#141927"),
                        Color.parseColor("#1D263B"),
                        Color.parseColor("#121722")
                    ),
                    null,
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(rect, bgPaint)
        }

        // 2. Hitung Data Pengeluaran Bulan Ini
        val idLocale = Locale("id", "ID")
        val cal = Calendar.getInstance().apply {
            set(Calendar.DAY_OF_MONTH, 1)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val monthStart = cal.timeInMillis
        val rawMonthName = SimpleDateFormat("MMMM", idLocale).format(cal.time)
        val monthLabel = rawMonthName.replaceFirstChar {
            if (it.isLowerCase()) it.titlecase(idLocale) else it.toString()
        }
        cal.add(Calendar.MONTH, 1)
        val monthEnd = cal.timeInMillis - 1L

        val monthExpenses = transactions.filter {
            it.type == "EXPENSE" &&
                it.timestamp in monthStart..monthEnd &&
                !it.category.equals("Transfer", ignoreCase = true)
        }
        val totalExpense = monthExpenses.sumOf { it.amount }

        val grouped = mutableMapOf<String, Long>()
        monthExpenses.forEach { tx ->
            val cat = tx.category.ifBlank { "Lainnya" }
            grouped[cat] = (grouped[cat] ?: 0L) + tx.amount
        }

        val slices = grouped.entries
            .sortedByDescending { it.value }
            .mapIndexed { index, entry ->
                val pct = if (totalExpense > 0L) {
                    ((entry.value.toDouble() / totalExpense.toDouble()) * 100).roundToInt()
                } else {
                    0
                }
                CategorySlice(
                    name = entry.key,
                    amount = entry.value,
                    percent = pct,
                    color = SLICE_COLORS[index % SLICE_COLORS.size]
                )
            }

        // 3. Pilih Tata Letak Sesuai Ukuran Widget
        when {
            safeW < 210f -> drawSmallLayout(canvas, widthPx, heightPx, totalExpense, monthLabel, slices)
            safeH >= 175f -> drawLargeLayout(canvas, widthPx, heightPx, totalExpense, monthLabel, slices)
            else -> drawMediumLayout(canvas, widthPx, heightPx, totalExpense, monthLabel, slices)
        }

        // Garis tepi kaca tipis (subtle glass border)
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f
            color = Color.argb(55, 255, 255, 255)
        }
        canvas.drawRoundRect(
            RectF(1f, 1f, widthPx - 1f, heightPx - 1f),
            cornerRadius,
            cornerRadius,
            borderPaint
        )

        canvas.restore()
        return bitmap
    }

    private fun drawSmallLayout(
        canvas: Canvas,
        w: Int,
        h: Int,
        totalExpense: Long,
        monthLabel: String,
        slices: List<CategorySlice>
    ) {
        val cx = w * 0.5f
        val cy = h * 0.52f
        val radius = min(w, h) * 0.36f
        val strokeW = radius * 0.28f

        drawDonutChart(canvas, cx, cy, radius, strokeW, slices, totalExpense)

        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(210, 226, 232, 240)
            textSize = h * 0.08f
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        canvas.drawText("Pengeluaran $monthLabel", cx, h * 0.11f, titlePaint)

        val amountPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = radius * 0.33f
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        canvas.drawText(formatCompactRupiah(totalExpense), cx, cy + amountPaint.textSize * 0.35f, amountPaint)
    }

    private fun drawMediumLayout(
        canvas: Canvas,
        w: Int,
        h: Int,
        totalExpense: Long,
        monthLabel: String,
        slices: List<CategorySlice>
    ) {
        val pad = h * 0.09f
        val cx = w * 0.27f
        val cy = h * 0.51f
        val radius = min(w * 0.21f, h * 0.37f)
        val strokeW = radius * 0.28f

        drawDonutChart(canvas, cx, cy, radius, strokeW, slices, totalExpense)

        // Teks di tengah donat
        val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(200, 203, 213, 225)
            textSize = radius * 0.20f
            textAlign = Paint.Align.CENTER
        }
        val valPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = radius * 0.29f
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        canvas.drawText("Pengeluaran", cx, cy - valPaint.textSize * 0.55f, subPaint)
        canvas.drawText(formatCompactRupiah(totalExpense), cx, cy + valPaint.textSize * 0.38f, valPaint)
        canvas.drawText(monthLabel, cx, cy + valPaint.textSize * 1.15f, subPaint)

        // Kolom kanan: Header + Top 3 Kategori + Tombol + Catat
        val rightX = w * 0.53f
        val rightEnd = w - pad

        val headerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = h * 0.105f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val subHeaderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(195, 203, 213, 225)
            textSize = h * 0.072f
        }
        canvas.drawText("Laci Pintar", rightX, pad + headerPaint.textSize * 0.85f, headerPaint)
        canvas.drawText(
            "Kategori Terbesar",
            rightX,
            pad + headerPaint.textSize * 0.85f + subHeaderPaint.textSize * 1.25f,
            subHeaderPaint
        )

        val itemPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = h * 0.082f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)

        val topSlices = slices.take(3)
        val listStartY = h * 0.43f
        val rowStep = h * 0.145f

        if (topSlices.isEmpty()) {
            val emptyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(190, 203, 213, 225)
                textSize = h * 0.078f
            }
            canvas.drawText("Belum ada pengeluaran", rightX, listStartY + rowStep * 0.5f, emptyPaint)
        } else {
            topSlices.forEachIndexed { idx, slice ->
                val y = listStartY + idx * rowStep
                dotPaint.color = slice.color
                val dotR = h * 0.026f
                canvas.drawCircle(rightX + dotR, y - itemPaint.textSize * 0.32f, dotR, dotPaint)

                val label = ellipsizeText(
                    "${slice.name} • ${slice.percent}%",
                    itemPaint,
                    rightEnd - (rightX + dotR * 3.2f)
                )
                canvas.drawText(label, rightX + dotR * 3.2f, y, itemPaint)
            }
        }

        // Pill tombol "+ Catat"
        val pillH = h * 0.145f
        val pillW = w * 0.21f
        val pillRect = RectF(rightEnd - pillW, h - pad - pillH, rightEnd, h - pad)
        val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(65, 255, 255, 255)
        }
        canvas.drawRoundRect(pillRect, pillH / 2f, pillH / 2f, pillPaint)

        val pillTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = pillH * 0.52f
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        canvas.drawText(
            "+ Catat",
            pillRect.centerX(),
            pillRect.centerY() + pillTextPaint.textSize * 0.35f,
            pillTextPaint
        )
    }

    private fun drawLargeLayout(
        canvas: Canvas,
        w: Int,
        h: Int,
        totalExpense: Long,
        monthLabel: String,
        slices: List<CategorySlice>
    ) {
        val pad = w * 0.06f
        val headerY = pad + h * 0.065f

        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = h * 0.068f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        canvas.drawText("Laci Pintar • $monthLabel", pad, headerY, titlePaint)

        // Pill "+ Catat" di kanan atas
        val pillH = h * 0.095f
        val pillW = w * 0.23f
        val pillRect = RectF(w - pad - pillW, pad, w - pad, pad + pillH)
        val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(65, 255, 255, 255)
        }
        canvas.drawRoundRect(pillRect, pillH / 2f, pillH / 2f, pillPaint)

        val pillTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = pillH * 0.52f
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        canvas.drawText(
            "+ Catat",
            pillRect.centerX(),
            pillRect.centerY() + pillTextPaint.textSize * 0.35f,
            pillTextPaint
        )

        // Donut di kiri tengah
        val cx = w * 0.26f
        val cy = h * 0.54f
        val radius = min(w * 0.19f, h * 0.27f)
        val strokeW = radius * 0.28f

        drawDonutChart(canvas, cx, cy, radius, strokeW, slices, totalExpense)

        val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(200, 203, 213, 225)
            textSize = radius * 0.20f
            textAlign = Paint.Align.CENTER
        }
        val valPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = radius * 0.29f
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        canvas.drawText("Total Keluar", cx, cy - valPaint.textSize * 0.35f, subPaint)
        canvas.drawText(formatCompactRupiah(totalExpense), cx, cy + valPaint.textSize * 0.65f, valPaint)

        // Daftar hingga 5 kategori di kanan
        val rightX = w * 0.50f
        val rightEnd = w - pad
        val topSlices = slices.take(5)
        val startY = h * 0.28f
        val rowStep = h * 0.135f

        val namePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = h * 0.056f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val detailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(200, 203, 213, 225)
            textSize = h * 0.046f
        }
        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)

        if (topSlices.isEmpty()) {
            canvas.drawText("Belum ada pengeluaran", rightX, h * 0.54f, detailPaint)
        } else {
            topSlices.forEachIndexed { idx, slice ->
                val y = startY + idx * rowStep
                dotPaint.color = slice.color
                val dotR = h * 0.018f
                canvas.drawCircle(rightX + dotR, y - namePaint.textSize * 0.32f, dotR, dotPaint)

                val textX = rightX + dotR * 3.2f
                val maxW = rightEnd - textX
                val line1 = ellipsizeText("${slice.name} (${slice.percent}%)", namePaint, maxW)
                val line2 = ellipsizeText(formatFullRupiah(slice.amount), detailPaint, maxW)
                canvas.drawText(line1, textX, y, namePaint)
                canvas.drawText(line2, textX, y + detailPaint.textSize * 1.12f, detailPaint)
            }
        }
    }

    private fun drawDonutChart(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        radius: Float,
        strokeWidth: Float,
        slices: List<CategorySlice>,
        totalExpense: Long
    ) {
        val arcRect = RectF(cx - radius, cy - radius, cx + radius, cy + radius)
        val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            this.strokeWidth = strokeWidth
            color = Color.argb(48, 255, 255, 255)
        }
        canvas.drawOval(arcRect, trackPaint)

        if (totalExpense <= 0L || slices.isEmpty()) return

        val slicePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            this.strokeWidth = strokeWidth
            strokeCap = Paint.Cap.BUTT
        }

        val gapDegrees = if (slices.size > 1) 3f else 0f
        var startAngle = -90f
        slices.forEach { slice ->
            val rawSweep = (slice.amount.toFloat() / totalExpense.toFloat()) * 360f
            if (rawSweep > 1f) {
                slicePaint.color = slice.color
                val sweep = max(1f, rawSweep - gapDegrees)
                canvas.drawArc(arcRect, startAngle + gapDegrees / 2f, sweep, false, slicePaint)
                startAngle += rawSweep
            }
        }
    }

    private fun formatFullRupiah(amount: Long): String {
        val format = NumberFormat.getCurrencyInstance(Locale("id", "ID"))
        format.maximumFractionDigits = 0
        return format.format(amount)
    }

    private fun formatCompactRupiah(amount: Long): String {
        return when {
            amount >= 1_000_000_000L -> String.format(Locale("id", "ID"), "Rp %.1fM", amount / 1_000_000_000.0)
            amount >= 10_000_000L -> String.format(Locale("id", "ID"), "Rp %.1fJt", amount / 1_000_000.0)
            else -> formatFullRupiah(amount)
        }
    }

    private fun ellipsizeText(text: String, paint: Paint, maxWidth: Float): String {
        if (maxWidth <= 0f || paint.measureText(text) <= maxWidth) return text
        var end = text.length
        while (end > 1 && paint.measureText(text.substring(0, end) + "…") > maxWidth) {
            end--
        }
        return text.substring(0, end) + "…"
    }
}
