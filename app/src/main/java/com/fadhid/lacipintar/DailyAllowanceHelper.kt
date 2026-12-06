package com.fadhid.lacipintar

import com.fadhid.lacipintar.data.TransactionEntity
import java.util.Calendar

data class DailyAllowanceInfo(
    val effectiveMonthlyLimit: Long,
    val isFromCategorySum: Boolean,
    val dailyAllowance: Long,
    val spentToday: Long,
    val remainingToday: Long,
    val remainingDaysInMonth: Int,
    val isMonthlyBudgetExhausted: Boolean
)

object DailyAllowanceHelper {

    fun calculate(
        transactions: List<TransactionEntity>,
        monthlySpendingLimit: Long,
        categoryBudgets: Map<String, Long>,
        extraTodayExpense: Long = 0L
    ): DailyAllowanceInfo? {
        val categorySum = categoryBudgets.values.filter { it > 0L }.sum()
        val effectiveLimit = when {
            monthlySpendingLimit > 0L -> monthlySpendingLimit
            categorySum > 0L -> categorySum
            else -> return null
        }
        val isFromCategorySum = monthlySpendingLimit <= 0L && categorySum > 0L

        val nowCal = Calendar.getInstance()
        val totalDaysInMonth = nowCal.getActualMaximum(Calendar.DAY_OF_MONTH)
        val dayOfMonth = nowCal.get(Calendar.DAY_OF_MONTH)
        val remainingDays = (totalDaysInMonth - dayOfMonth + 1).coerceAtLeast(1)

        val monthStart = (nowCal.clone() as Calendar).apply {
            set(Calendar.DAY_OF_MONTH, 1)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        val todayStart = (nowCal.clone() as Calendar).apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        val tomorrowStart = (nowCal.clone() as Calendar).apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            add(Calendar.DAY_OF_MONTH, 1)
        }.timeInMillis

        val validExpenses = transactions.filter {
            it.type == "EXPENSE" && !it.category.equals("Transfer", ignoreCase = true)
        }

        val spentBeforeToday = validExpenses
            .filter { it.timestamp in monthStart until todayStart }
            .sumOf { it.amount }

        val spentToday = validExpenses
            .filter { it.timestamp in todayStart until tomorrowStart }
            .sumOf { it.amount } + extraTodayExpense

        val isMonthlyExhausted = spentBeforeToday >= effectiveLimit
        val remainingAtStartOfToday = (effectiveLimit - spentBeforeToday).coerceAtLeast(0L)
        val dailyAllowance = remainingAtStartOfToday / remainingDays
        val remainingToday = dailyAllowance - spentToday

        return DailyAllowanceInfo(
            effectiveMonthlyLimit = effectiveLimit,
            isFromCategorySum = isFromCategorySum,
            dailyAllowance = dailyAllowance,
            spentToday = spentToday,
            remainingToday = remainingToday,
            remainingDaysInMonth = remainingDays,
            isMonthlyBudgetExhausted = isMonthlyExhausted
        )
    }
}
