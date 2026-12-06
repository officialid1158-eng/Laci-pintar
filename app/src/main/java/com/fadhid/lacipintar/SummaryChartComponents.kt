package com.fadhid.lacipintar

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.fadhid.lacipintar.data.TransactionEntity
import java.util.Locale

data class CategoryChartSlice(
    val category: String,
    val amount: Long,
    val ratio: Float,
    val color: Color
)

data class SummaryChartData(
    val slices: List<CategoryChartSlice>,
    val totalExpense: Long,
    val totalIncome: Long,
    val netCashflow: Long
)

object SummaryChartHelper {
    private val CHART_PALETTE = listOf(
        Color(0xFF2563EB), // Biru
        Color(0xFF10B981), // Zamrud
        Color(0xFFF59E0B), // Kuning Emas
        Color(0xFFEF4444), // Merah Koral
        Color(0xFF8B5CF6), // Ungu
        Color(0xFF06B6D4)  // Sian
    )
    private val OTHER_SLICE_COLOR = Color(0xFF64748B)

    fun buildData(periodTransactions: List<TransactionEntity>): SummaryChartData {
        val idLocale = Locale("id", "ID")

        val totalIncome = periodTransactions
            .filter { it.type == "INCOME" && !it.category.equals("Transfer", ignoreCase = true) }
            .sumOf { it.amount }

        val validExpenses = periodTransactions
            .filter { it.type == "EXPENSE" && !it.category.equals("Transfer", ignoreCase = true) }

        val totalExpense = validExpenses.sumOf { it.amount }

        val grouped = validExpenses
            .groupBy { tx ->
                val raw = tx.category.trim().ifBlank { "Lainnya" }
                raw.replaceFirstChar { if (it.isLowerCase()) it.titlecase(idLocale) else it.toString() }
            }
            .map { (cat, list) -> cat to list.sumOf { it.amount } }
            .filter { it.second > 0L }
            .sortedByDescending { it.second }

        val slices = if (totalExpense <= 0L || grouped.isEmpty()) {
            emptyList()
        } else if (grouped.size <= 6) {
            grouped.mapIndexed { index, (cat, amt) ->
                CategoryChartSlice(
                    category = cat,
                    amount = amt,
                    ratio = amt.toFloat() / totalExpense.toFloat(),
                    color = CHART_PALETTE[index % CHART_PALETTE.size]
                )
            }
        } else {
            val topFive = grouped.take(5).mapIndexed { index, (cat, amt) ->
                CategoryChartSlice(
                    category = cat,
                    amount = amt,
                    ratio = amt.toFloat() / totalExpense.toFloat(),
                    color = CHART_PALETTE[index % CHART_PALETTE.size]
                )
            }
            val restSum = grouped.drop(5).sumOf { it.second }
            topFive + CategoryChartSlice(
                category = "Lainnya",
                amount = restSum,
                ratio = restSum.toFloat() / totalExpense.toFloat(),
                color = OTHER_SLICE_COLOR
            )
        }

        return SummaryChartData(
            slices = slices,
            totalExpense = totalExpense,
            totalIncome = totalIncome,
            netCashflow = totalIncome - totalExpense
        )
    }
}

@Composable
fun SummaryChartCard(
    periodLabel: String,
    periodTransactions: List<TransactionEntity>,
    modifier: Modifier = Modifier
) {
    var chartMode by remember { mutableIntStateOf(0) } // 0 = Kategori, 1 = Arus Kas
    val chartData = remember(periodTransactions) {
        SummaryChartHelper.buildData(periodTransactions)
    }

    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "Grafik Ringkas",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        "Ringkasan visual $periodLabel",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = chartMode == 0,
                        onClick = { chartMode = 0 },
                        label = { Text("Kategori", style = MaterialTheme.typography.labelSmall) }
                    )
                    FilterChip(
                        selected = chartMode == 1,
                        onClick = { chartMode = 1 },
                        label = { Text("Arus Kas", style = MaterialTheme.typography.labelSmall) }
                    )
                }
            }

            if (chartMode == 0) {
                CategoryDonutContent(
                    periodLabel = periodLabel,
                    chartData = chartData
                )
            } else {
                CashflowComparisonContent(
                    periodLabel = periodLabel,
                    chartData = chartData
                )
            }
        }
    }
}

@Composable
private fun CategoryDonutContent(
    periodLabel: String,
    chartData: SummaryChartData
) {
    if (chartData.slices.isEmpty()) {
        Text(
            "Belum ada data pengeluaran di $periodLabel untuk ditampilkan pada grafik.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        return
    }

    val trackColor = MaterialTheme.colorScheme.surfaceContainerHighest

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Box(
            modifier = Modifier.size(132.dp),
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val strokeWidth = 22.dp.toPx()
                val diameter = size.minDimension - strokeWidth
                val topLeft = Offset(
                    (size.width - diameter) / 2f,
                    (size.height - diameter) / 2f
                )
                val arcSize = Size(diameter, diameter)

                drawArc(
                    color = trackColor,
                    startAngle = 0f,
                    sweepAngle = 360f,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = strokeWidth)
                )

                var startAngle = -90f
                val gapDegrees = if (chartData.slices.size > 1) 2.5f else 0f

                chartData.slices.forEach { slice ->
                    val rawSweep = slice.ratio * 360f
                    val sweep = (rawSweep - gapDegrees).coerceAtLeast(1.5f)
                    drawArc(
                        color = slice.color,
                        startAngle = startAngle,
                        sweepAngle = sweep,
                        useCenter = false,
                        topLeft = topLeft,
                        size = arcSize,
                        style = Stroke(width = strokeWidth, cap = StrokeCap.Butt)
                    )
                    startAngle += rawSweep
                }
            }

            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    "Pos Terbesar",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                val topSlice = chartData.slices.first()
                Text(
                    "${(topSlice.ratio * 100).toInt()}%",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.ExtraBold,
                    color = topSlice.color
                )
                Text(
                    topSlice.category,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 76.dp)
                )
            }
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            chartData.slices.forEach { slice ->
                val pct = (slice.ratio * 100).toInt()
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(slice.color)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                slice.category,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                "$pct%",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = slice.color
                            )
                        }
                        Text(
                            formatRupiah(slice.amount),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CashflowComparisonContent(
    periodLabel: String,
    chartData: SummaryChartData
) {
    if (chartData.totalIncome == 0L && chartData.totalExpense == 0L) {
        Text(
            "Belum ada transaksi masuk atau keluar di $periodLabel.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        return
    }

    val maxVal = maxOf(chartData.totalIncome, chartData.totalExpense, 1L)
    val incomeRatio = (chartData.totalIncome.toFloat() / maxVal.toFloat()).coerceIn(0f, 1f)
    val expenseRatio = (chartData.totalExpense.toFloat() / maxVal.toFloat()).coerceIn(0f, 1f)
    val isSurplus = chartData.netCashflow >= 0L

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Pemasukan", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                Text(
                    "+ ${formatRupiah(chartData.totalIncome)}",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            LinearProgressIndicator(
                progress = { incomeRatio },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(10.dp)
                    .clip(CircleShape),
                color = MaterialTheme.colorScheme.primary
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Pengeluaran", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                Text(
                    "- ${formatRupiah(chartData.totalExpense)}",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.error
                )
            }
            LinearProgressIndicator(
                progress = { expenseRatio },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(10.dp)
                    .clip(CircleShape),
                color = MaterialTheme.colorScheme.error
            )
        }

        Surface(
            shape = RoundedCornerShape(12.dp),
            color = if (isSurplus) {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f)
            } else {
                MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.6f)
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    if (isSurplus) "Selisih Bersih (Surplus)" else "Selisih Bersih (Defisit)",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = if (isSurplus) {
                        "+ ${formatRupiah(chartData.netCashflow)}"
                    } else {
                        "- ${formatRupiah(-chartData.netCashflow)}"
                    },
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.ExtraBold,
                    color = if (isSurplus) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                )
            }
        }
    }
}
