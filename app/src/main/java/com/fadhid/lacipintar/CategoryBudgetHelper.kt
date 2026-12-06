package com.fadhid.lacipintar

import android.content.SharedPreferences
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountBalanceWallet
import androidx.compose.material.icons.rounded.Category
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.LocalHospital
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.ReceiptLong
import androidx.compose.material.icons.rounded.Restaurant
import androidx.compose.material.icons.rounded.Savings
import androidx.compose.material.icons.rounded.ShoppingBag
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.ui.graphics.vector.ImageVector
import com.fadhid.lacipintar.data.TransactionEntity
import org.json.JSONObject
import java.util.Calendar
import java.util.Locale

object CategoryBudgetHelper {
    private const val PREF_KEY_CATEGORY_BUDGETS = "category_budgets_json"

    val DEFAULT_CATEGORIES = listOf(
        "Makanan",
        "Transport",
        "Belanja",
        "Tagihan",
        "Hiburan",
        "Kesehatan",
        "Lainnya"
    )

    fun loadCategoryBudgets(prefs: SharedPreferences): Map<String, Long> {
        val raw = prefs.getString(PREF_KEY_CATEGORY_BUDGETS, null).orEmpty()
        if (raw.isBlank()) return emptyMap()
        return try {
            jsonToCategoryBudgets(JSONObject(raw))
        } catch (_: Exception) {
            emptyMap()
        }
    }

    fun saveCategoryBudgets(prefs: SharedPreferences, budgets: Map<String, Long>) {
        val cleaned = budgets.filterValues { it > 0L }
        val jsonStr = categoryBudgetsToJson(cleaned).toString()
        prefs.edit().putString(PREF_KEY_CATEGORY_BUDGETS, jsonStr).apply()
    }

    fun categoryBudgetsToJson(budgets: Map<String, Long>): JSONObject {
        val obj = JSONObject()
        budgets.forEach { (category, limit) ->
            if (category.isNotBlank() && limit > 0L) {
                obj.put(category.trim(), limit)
            }
        }
        return obj
    }

    fun jsonToCategoryBudgets(jsonObj: JSONObject?): Map<String, Long> {
        if (jsonObj == null) return emptyMap()
        val result = linkedMapOf<String, Long>()
        val keys = jsonObj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val value = jsonObj.optLong(key, 0L)
            if (key.isNotBlank() && value > 0L) {
                result[key] = value
            }
        }
        return result
    }

    fun suggestLastMonthBudget(transactions: List<TransactionEntity>, category: String): Long {
        val cal = Calendar.getInstance().apply {
            add(Calendar.MONTH, -1)
            set(Calendar.DAY_OF_MONTH, 1)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val prevStart = cal.timeInMillis
        cal.add(Calendar.MONTH, 1)
        val prevEnd = cal.timeInMillis - 1L

        val prevTotal = transactions
            .filter {
                it.type == "EXPENSE" &&
                    it.timestamp in prevStart..prevEnd &&
                    it.category.equals(category, ignoreCase = true)
            }
            .sumOf { it.amount }

        if (prevTotal <= 0L) return 0L
        val step = 10_000L
        return ((prevTotal + step - 1L) / step) * step
    }

    fun getCategoryIcon(category: String): ImageVector {
        val lower = category.lowercase(Locale.getDefault())
        return when {
            listOf("makan", "minum", "kuliner", "jajan", "kopi", "food")
                .any { lower.contains(it) } -> Icons.Rounded.Restaurant
            listOf("transport", "bensin", "ojek", "parkir", "perjalanan", "kereta", "bus")
                .any { lower.contains(it) } -> Icons.Rounded.DirectionsCar
            listOf("belanja", "shopping", "kebutuhan", "baju", "sembako")
                .any { lower.contains(it) } -> Icons.Rounded.ShoppingBag
            listOf("tagihan", "listrik", "internet", "pulsa", "kuota", "kos", "air")
                .any { lower.contains(it) } -> Icons.Rounded.ReceiptLong
            listOf("hiburan", "game", "film", "nonton", "musik")
                .any { lower.contains(it) } -> Icons.Rounded.Movie
            listOf("kesehatan", "obat", "dokter", "sehat", "klinik")
                .any { lower.contains(it) } -> Icons.Rounded.LocalHospital
            lower.contains("tabung") -> Icons.Rounded.Savings
            lower.contains("transfer") -> Icons.Rounded.SwapHoriz
            lower.contains("lain") -> Icons.Rounded.Category
            else -> Icons.Rounded.AccountBalanceWallet
        }
    }
}
