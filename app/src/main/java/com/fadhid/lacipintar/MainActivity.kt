package com.fadhid.lacipintar

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.speech.RecognizerIntent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.fadhid.lacipintar.ai.GeminiAiService
import com.fadhid.lacipintar.data.AppDatabase
import com.fadhid.lacipintar.data.SavingsGoalEntity
import com.fadhid.lacipintar.data.TransactionEntity
import com.fadhid.lacipintar.data.WalletEntity
import com.fadhid.lacipintar.ui.theme.LaciPintarTheme
import com.fadhid.lacipintar.worker.DailyReminderWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.*

private object DevMeta {
    const val APP_NAME = "Laci Pintar"
    const val APP_VERSION = "3.1.0 (Android 10+)"
    const val DEVELOPER_NAME = "Muhammad Firman Fadhlullah"
    const val EMAIL = "officialid1158@gmail.com"
    const val IG_PRIMARY = "zad.f__"
    const val IG_PRIMARY_URL = "https://instagram.com/zad.f__"
    const val IG_SECONDARY = "frdhzz.dev"
    const val IG_SECONDARY_URL = "https://instagram.com/frdhzz.dev"
    const val PHONE = ""
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        DailyReminderWorker.scheduleDailyCheck(this)

        setContent {
            LaciPintarTheme {
                LaciPintarApp()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LaciPintarApp() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { context.getSharedPreferences("lacipintar_prefs", Context.MODE_PRIVATE) }
    val db = remember { AppDatabase.getInstance(context) }
    val dao = remember { db.transactionDao() }
    val walletDao = remember { db.walletDao() }
    val savingsDao = remember { db.savingsGoalDao() }
    val aiService = remember { GeminiAiService() }

    val transactions by dao.getAllTransactions().collectAsState(initial = emptyList())
    val wallets by walletDao.getAllWallets().collectAsState(initial = emptyList())
    val savingsGoals by savingsDao.getAllGoals().collectAsState(initial = emptyList())

    var selectedTab by remember { mutableIntStateOf(0) }
    var selectedWalletName by remember { mutableStateOf("Uang Tunai") }
    var selectedMonthOffset by remember { mutableIntStateOf(0) }
    var monthlySpendingLimit by remember {
        mutableLongStateOf(prefs.getLong("monthly_spending_limit", 0L))
    }
    var categoryBudgets by remember {
        mutableStateOf(CategoryBudgetHelper.loadCategoryBudgets(prefs))
    }
    var commandText by remember { mutableStateOf("") }
    var isLoading by remember { mutableStateOf(false) }
    var showWidgetDialog by remember { mutableStateOf(false) }
    var showDeveloperDialog by remember { mutableStateOf(false) }
    var showBackupDialog by remember { mutableStateOf(false) }
    var showLimitDialog by remember { mutableStateOf(false) }
    var showCategoryBudgetSheet by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        if (!prefs.getBoolean("wallets_initialized", false)) {
            val defaults = listOf(
                WalletEntity(name = "Uang Tunai", type = "CASH", balance = 0L),
                WalletEntity(name = "DANA", type = "EWALLET", balance = 0L),
                WalletEntity(name = "ShopeePay", type = "EWALLET", balance = 0L),
                WalletEntity(name = "SeaBank", type = "BANK", balance = 0L),
                WalletEntity(name = "ATM Pribadi", type = "BANK", balance = 0L)
            )
            defaults.forEach { walletDao.insertWallet(it) }
            prefs.edit().putBoolean("wallets_initialized", true).apply()
        }
        ExpenseWidgetProvider.updateAllWidgets(context)
    }

    LaunchedEffect(wallets) {
        if (wallets.isNotEmpty() && wallets.none { it.name == selectedWalletName }) {
            selectedWalletName = wallets.first().name
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    val exportJsonLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            scope.launch {
                try {
                    val allWallets = walletDao.getAllWalletsOnce()
                    val allTransactions = dao.getAllTransactionsOnce()
                    val allGoals = savingsDao.getAllGoalsOnce()
                    val jsonContent = buildBackupJson(
                        allWallets,
                        allTransactions,
                        allGoals,
                        monthlySpendingLimit,
                        categoryBudgets
                    )
                    withContext(Dispatchers.IO) {
                        context.contentResolver.openOutputStream(uri)?.use { stream ->
                            stream.write(jsonContent.toByteArray(Charsets.UTF_8))
                        }
                    }
                    Toast.makeText(context, "Backup JSON berhasil disimpan!", Toast.LENGTH_SHORT).show()
                } catch (e: Exception) {
                    Toast.makeText(context, "Gagal menyimpan backup: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    val importJsonLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                try {
                    val rawJson = withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use {
                            it.readText()
                        }.orEmpty()
                    }
                    val root = JSONObject(rawJson)
                    if (!root.has("wallets") && !root.has("transactions")) {
                        Toast.makeText(context, "Format file backup Laci Pintar tidak valid", Toast.LENGTH_LONG).show()
                        return@launch
                    }

                    val restoredWallets = mutableListOf<WalletEntity>()
                    val walletsArr = root.optJSONArray("wallets") ?: JSONArray()
                    for (i in 0 until walletsArr.length()) {
                        val obj = walletsArr.getJSONObject(i)
                        restoredWallets.add(
                            WalletEntity(
                                name = obj.getString("name"),
                                type = obj.optString("type", "CASH"),
                                balance = obj.optLong("balance", 0L)
                            )
                        )
                    }

                    val restoredTransactions = mutableListOf<TransactionEntity>()
                    val txArr = root.optJSONArray("transactions") ?: JSONArray()
                    for (i in 0 until txArr.length()) {
                        val obj = txArr.getJSONObject(i)
                        restoredTransactions.add(
                            TransactionEntity(
                                title = obj.getString("title"),
                                amount = obj.optLong("amount", 0L),
                                type = obj.optString("type", "EXPENSE"),
                                category = obj.optString("category", "Lainnya"),
                                walletName = obj.optString("walletName", "Uang Tunai"),
                                timestamp = obj.optLong("timestamp", System.currentTimeMillis())
                            )
                        )
                    }

                    val restoredGoals = mutableListOf<SavingsGoalEntity>()
                    val goalsArr = root.optJSONArray("savingsGoals") ?: JSONArray()
                    for (i in 0 until goalsArr.length()) {
                        val obj = goalsArr.getJSONObject(i)
                        restoredGoals.add(
                            SavingsGoalEntity(
                                title = obj.getString("title"),
                                targetAmount = obj.optLong("targetAmount", 0L),
                                currentAmount = obj.optLong("currentAmount", 0L),
                                reminderEnabled = obj.optBoolean("reminderEnabled", true),
                                reminderIntervalDays = obj.optInt("reminderIntervalDays", 1).coerceAtLeast(1),
                                lastRemindedAt = obj.optLong("lastRemindedAt", 0L)
                            )
                        )
                    }

                    walletDao.deleteAllWallets()
                    if (restoredWallets.isNotEmpty()) walletDao.insertWallets(restoredWallets)

                    dao.deleteAllTransactions()
                    if (restoredTransactions.isNotEmpty()) dao.insertTransactions(restoredTransactions)

                    savingsDao.deleteAllGoals()
                    if (restoredGoals.isNotEmpty()) savingsDao.insertGoals(restoredGoals)

                    if (root.has("monthlySpendingLimit")) {
                        val restoredLimit = root.optLong("monthlySpendingLimit", 0L)
                        monthlySpendingLimit = restoredLimit
                        prefs.edit().putLong("monthly_spending_limit", restoredLimit).apply()
                    }
                    if (root.has("categoryBudgets")) {
                        val restoredCatBudgets = CategoryBudgetHelper.jsonToCategoryBudgets(
                            root.optJSONObject("categoryBudgets")
                        )
                        categoryBudgets = restoredCatBudgets
                        CategoryBudgetHelper.saveCategoryBudgets(prefs, restoredCatBudgets)
                    }
                    prefs.edit().putBoolean("wallets_initialized", true).apply()
                    DailyReminderWorker.scheduleDailyCheck(context)
                    ExpenseWidgetProvider.updateAllWidgets(context)

                    Toast.makeText(
                        context,
                        "Berhasil memulihkan ${restoredWallets.size} dompet & ${restoredTransactions.size} transaksi!",
                        Toast.LENGTH_LONG
                    ).show()
                } catch (e: Exception) {
                    Toast.makeText(context, "Gagal memulihkan data: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    val exportCsvLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/csv")
    ) { uri ->
        if (uri != null) {
            scope.launch {
                try {
                    val allTransactions = dao.getAllTransactionsOnce()
                    val csvContent = buildTransactionsCsv(allTransactions)
                    withContext(Dispatchers.IO) {
                        context.contentResolver.openOutputStream(uri)?.use { stream ->
                            stream.write(csvContent.toByteArray(Charsets.UTF_8))
                        }
                    }
                    Toast.makeText(context, "Laporan CSV berhasil diekspor!", Toast.LENGTH_SHORT).show()
                } catch (e: Exception) {
                    Toast.makeText(context, "Gagal mengekspor CSV: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    fun checkBudgetAlerts(entity: TransactionEntity) {
        if (entity.type != "EXPENSE" || entity.category.equals("Transfer", ignoreCase = true)) return

        val catLimit = categoryBudgets.entries
            .find { it.key.equals(entity.category, ignoreCase = true) }
            ?.value ?: 0L

        if (catLimit > 0L) {
            val cal = Calendar.getInstance().apply {
                set(Calendar.DAY_OF_MONTH, 1)
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            val monthStart = cal.timeInMillis
            cal.add(Calendar.MONTH, 1)
            val monthEnd = cal.timeInMillis - 1L

            val spentThisMonth = transactions
                .filter {
                    it.type == "EXPENSE" &&
                        it.timestamp in monthStart..monthEnd &&
                        it.category.equals(entity.category, ignoreCase = true)
                }
                .sumOf { it.amount } + entity.amount

            val pct = ((spentThisMonth.toDouble() / catLimit.toDouble()) * 100).toInt()
            when {
                spentThisMonth > catLimit -> {
                    Toast.makeText(
                        context,
                        "Anggaran ${entity.category} terlampaui ($pct%): ${formatRupiah(spentThisMonth)} / ${formatRupiah(catLimit)}",
                        Toast.LENGTH_LONG
                    ).show()
                    return
                }
                pct >= 80 -> {
                    Toast.makeText(
                        context,
                        "Anggaran ${entity.category} hampir habis ($pct%): ${formatRupiah(spentThisMonth)} / ${formatRupiah(catLimit)}",
                        Toast.LENGTH_LONG
                    ).show()
                    return
                }
            }
        }

        val dailyInfo = DailyAllowanceHelper.calculate(
            transactions = transactions,
            monthlySpendingLimit = monthlySpendingLimit,
            categoryBudgets = categoryBudgets,
            extraTodayExpense = entity.amount
        )
        if (dailyInfo != null && dailyInfo.remainingToday < 0L) {
            Toast.makeText(
                context,
                "Melewati jatah hari ini (${formatRupiah(dailyInfo.spentToday)} / ${formatRupiah(dailyInfo.dailyAllowance)})",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    suspend fun recordTransactionWithWallet(entity: TransactionEntity) {
        dao.insertTransaction(entity)
        val allWallets = walletDao.getAllWalletsOnce()
        val targetWallet = allWallets.find {
            it.name.equals(entity.walletName, ignoreCase = true)
        } ?: allWallets.find { it.name == selectedWalletName }

        if (targetWallet != null) {
            val updatedBalance = if (entity.type == "INCOME") {
                targetWallet.balance + entity.amount
            } else {
                targetWallet.balance - entity.amount
            }
            walletDao.updateWallet(targetWallet.copy(balance = updatedBalance))
        }
        checkBudgetAlerts(entity)
        ExpenseWidgetProvider.updateAllWidgets(context)
    }

    suspend fun deleteTransactionAndRevertWallet(entity: TransactionEntity) {
        dao.deleteTransaction(entity)
        val allWallets = walletDao.getAllWalletsOnce()
        val targetWallet = allWallets.find { it.name.equals(entity.walletName, ignoreCase = true) }
        if (targetWallet != null) {
            val revertedBalance = if (entity.type == "INCOME") {
                targetWallet.balance - entity.amount
            } else {
                targetWallet.balance + entity.amount
            }
            walletDao.updateWallet(targetWallet.copy(balance = revertedBalance))
        }
        ExpenseWidgetProvider.updateAllWidgets(context)
    }

    fun executeTextCommand(rawCommand: String, fromVoice: Boolean = false) {
        val trimmed = rawCommand.trim()
        if (trimmed.isBlank()) return

        commandText = if (fromVoice) trimmed else ""

        scope.launch {
            isLoading = true
            val walletNames = wallets.map { it.name }
            val result = aiService.parseTextCommand("", trimmed, walletNames, selectedWalletName)
            isLoading = false
            result.onSuccess { entities ->
                commandText = ""
                selectedMonthOffset = 0
                entities.forEach { recordTransactionWithWallet(it) }
                val prefix = if (fromVoice) "Suara tercatat" else "Tercatat"
                val msg = if (entities.size > 1) {
                    "Transfer ${formatRupiah(entities.first().amount)}: ${entities[0].walletName} → ${entities[1].walletName}"
                } else {
                    val entity = entities.first()
                    "$prefix (${entity.walletName}): ${entity.title}"
                }
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            }.onFailure {
                val errMsg = if (fromVoice) {
                    "Terdengar: \"$trimmed\" — ${it.message ?: "Gagal memproses"}"
                } else {
                    it.message ?: "Gagal memproses"
                }
                Toast.makeText(context, errMsg, Toast.LENGTH_LONG).show()
            }
        }
    }

    val voiceLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { activityResult ->
        if (activityResult.resultCode == Activity.RESULT_OK) {
            val spokenList = activityResult.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            val spokenText = spokenList?.firstOrNull()?.trim().orEmpty()
            if (spokenText.isNotBlank()) {
                executeTextCommand(spokenText, fromVoice = true)
            }
        }
    }

    val cameraLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.TakePicturePreview()
    ) { bitmap ->
        if (bitmap != null) {
            scope.launch {
                isLoading = true
                val result = aiService.parseReceiptImage("", bitmap, selectedWalletName)
                isLoading = false
                result.onSuccess { entity ->
                    selectedMonthOffset = 0
                    recordTransactionWithWallet(entity)
                    Toast.makeText(context, "Struk dicatat (${entity.walletName}): ${entity.title}", Toast.LENGTH_SHORT).show()
                }.onFailure {
                    Toast.makeText(context, it.message ?: "Gagal membaca struk", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    val galleryLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                isLoading = true
                val bitmap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    val source = ImageDecoder.createSource(context.contentResolver, uri)
                    ImageDecoder.decodeBitmap(source) { decoder, _, _ ->
                        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    }
                } else {
                    @Suppress("DEPRECATION")
                    MediaStore.Images.Media.getBitmap(context.contentResolver, uri)
                }
                val result = aiService.parseReceiptImage("", bitmap, selectedWalletName)
                isLoading = false
                result.onSuccess { entity ->
                    selectedMonthOffset = 0
                    recordTransactionWithWallet(entity)
                    Toast.makeText(context, "Struk galeri dicatat (${entity.walletName}): ${entity.title}", Toast.LENGTH_SHORT).show()
                }.onFailure {
                    Toast.makeText(context, it.message ?: "Gagal membaca struk", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            DevMeta.APP_NAME,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            "Smart Offline Cashflow, E-Wallet & Savings",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { showWidgetDialog = true }) {
                        Icon(Icons.Rounded.Widgets, contentDescription = "Pengaturan Widget")
                    }
                    IconButton(onClick = { showBackupDialog = true }) {
                        Icon(Icons.Rounded.SaveAlt, contentDescription = "Backup & Laporan")
                    }
                    IconButton(onClick = { showDeveloperDialog = true }) {
                        Icon(Icons.Rounded.Info, contentDescription = "Tentang Developer")
                    }
                }
            )
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Icon(Icons.Rounded.Home, contentDescription = null) },
                    label = { Text("Beranda") }
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = { Icon(Icons.Rounded.AccountBalanceWallet, contentDescription = null) },
                    label = { Text("Dompet & ATM") }
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    icon = { Icon(Icons.Rounded.Savings, contentDescription = null) },
                    label = { Text("Nabung") }
                )
            }
        }
    ) { innerPadding ->
        when (selectedTab) {
            0 -> HomeAiTab(
                modifier = Modifier.padding(innerPadding),
                transactions = transactions,
                wallets = wallets,
                selectedWalletName = selectedWalletName,
                onSelectWallet = { selectedWalletName = it },
                selectedMonthOffset = selectedMonthOffset,
                onPrevMonth = { selectedMonthOffset -= 1 },
                onNextMonth = { if (selectedMonthOffset < 0) selectedMonthOffset += 1 },
                onResetCurrentMonth = { selectedMonthOffset = 0 },
                monthlySpendingLimit = monthlySpendingLimit,
                onOpenLimitDialog = { showLimitDialog = true },
                categoryBudgets = categoryBudgets,
                onOpenCategoryBudgetSheet = { showCategoryBudgetSheet = true },
                commandText = commandText,
                onCommandChange = { commandText = it },
                isLoading = isLoading,
                onSendCommand = { executeTextCommand(commandText, fromVoice = false) },
                onVoiceCommand = {
                    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE, "id-ID")
                        putExtra(RecognizerIntent.EXTRA_PROMPT, "Ucapkan transaksi, cth: beli nasi goreng 15 ribu pakai DANA")
                    }
                    try {
                        voiceLauncher.launch(intent)
                    } catch (e: Exception) {
                        Toast.makeText(context, "Input suara tidak didukung di perangkat ini", Toast.LENGTH_SHORT).show()
                    }
                },
                onScanCamera = { cameraLauncher.launch(null) },
                onPickGallery = {
                    galleryLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                },
                onDeleteTransaction = { item ->
                    scope.launch { deleteTransactionAndRevertWallet(item) }
                }
            )

            1 -> WalletsTab(
                modifier = Modifier.padding(innerPadding),
                wallets = wallets,
                onAddWallet = { name, type, balance ->
                    scope.launch {
                        walletDao.insertWallet(WalletEntity(name = name, type = type, balance = balance))
                    }
                },
                onUpdateBalance = { wallet, newBalance ->
                    scope.launch {
                        walletDao.updateWallet(wallet.copy(balance = newBalance))
                        Toast.makeText(context, "Saldo ${wallet.name} diperbarui", Toast.LENGTH_SHORT).show()
                    }
                },
                onDeleteWallet = { wallet ->
                    scope.launch { walletDao.deleteWallet(wallet) }
                }
            )

            2 -> SavingsTab(
                modifier = Modifier.padding(innerPadding),
                goals = savingsGoals,
                wallets = wallets,
                onCreateGoal = { title, target, reminder, intervalDays ->
                    scope.launch {
                        savingsDao.insertGoal(
                            SavingsGoalEntity(
                                title = title,
                                targetAmount = target,
                                currentAmount = 0L,
                                reminderEnabled = reminder,
                                reminderIntervalDays = intervalDays.coerceAtLeast(1),
                                lastRemindedAt = System.currentTimeMillis()
                            )
                        )
                        DailyReminderWorker.scheduleDailyCheck(context)
                    }
                },
                onToggleReminder = { goal, enabled ->
                    scope.launch {
                        savingsDao.updateGoal(goal.copy(reminderEnabled = enabled))
                        if (enabled) DailyReminderWorker.scheduleDailyCheck(context)
                    }
                },
                onUpdateInterval = { goal, newIntervalDays ->
                    scope.launch {
                        savingsDao.updateGoal(
                            goal.copy(
                                reminderEnabled = true,
                                reminderIntervalDays = newIntervalDays.coerceAtLeast(1)
                            )
                        )
                        DailyReminderWorker.scheduleDailyCheck(context)
                        Toast.makeText(
                            context,
                            "Jadwal diubah ke ${formatReminderSchedule(newIntervalDays)}",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                },
                onDepositToGoal = { goal, amount, sourceWallet ->
                    scope.launch {
                        savingsDao.updateGoal(
                            goal.copy(
                                currentAmount = goal.currentAmount + amount,
                                lastRemindedAt = System.currentTimeMillis()
                            )
                        )
                        walletDao.updateWallet(sourceWallet.copy(balance = sourceWallet.balance - amount))
                        dao.insertTransaction(
                            TransactionEntity(
                                title = "Nabung: ${goal.title}",
                                amount = amount,
                                type = "EXPENSE",
                                category = "Tabungan",
                                walletName = sourceWallet.name
                            )
                        )
                        ExpenseWidgetProvider.updateAllWidgets(context)
                        Toast.makeText(
                            context,
                            "Berhasil nabung ${formatRupiah(amount)} dari ${sourceWallet.name}",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                },
                onDeleteGoal = { goal ->
                    scope.launch { savingsDao.deleteGoal(goal) }
                }
            )
        }
    }

    if (showWidgetDialog) {
        WidgetSettingsDialog(
            context = context,
            transactions = transactions,
            onDismiss = { showWidgetDialog = false }
        )
    }

    if (showCategoryBudgetSheet) {
        CategoryBudgetBottomSheet(
            transactions = transactions,
            currentBudgets = categoryBudgets,
            onDismiss = { showCategoryBudgetSheet = false },
            onSaveBudgets = { updatedBudgets ->
                categoryBudgets = updatedBudgets
                CategoryBudgetHelper.saveCategoryBudgets(prefs, updatedBudgets)
                showCategoryBudgetSheet = false
                Toast.makeText(context, "Anggaran kategori berhasil disimpan!", Toast.LENGTH_SHORT).show()
            }
        )
    }

    if (showLimitDialog) {
        var limitStr by remember {
            mutableStateOf(if (monthlySpendingLimit > 0L) monthlySpendingLimit.toString() else "")
        }
        AlertDialog(
            onDismissRequest = { showLimitDialog = false },
            icon = { Icon(Icons.Rounded.Tune, contentDescription = null) },
            title = { Text("Batas Pengeluaran Bulanan") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Tentukan batas maksimal pengeluaran per bulan agar ada peringatan saat belanja mendekati batas.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedTextField(
                        value = limitStr,
                        onValueChange = { limitStr = it.filter { c -> c.isDigit() } },
                        label = { Text("Batas Maksimal per Bulan (Rp)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    val newLimit = limitStr.toLongOrNull() ?: 0L
                    monthlySpendingLimit = newLimit
                    prefs.edit().putLong("monthly_spending_limit", newLimit).apply()
                    showLimitDialog = false
                    Toast.makeText(
                        context,
                        if (newLimit > 0L) "Batas pengeluaran diatur ke ${formatRupiah(newLimit)}" else "Batas pengeluaran dinonaktifkan",
                        Toast.LENGTH_SHORT
                    ).show()
                }) { Text("Simpan") }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (monthlySpendingLimit > 0L) {
                        TextButton(onClick = {
                            monthlySpendingLimit = 0L
                            prefs.edit().putLong("monthly_spending_limit", 0L).apply()
                            showLimitDialog = false
                            Toast.makeText(context, "Batas pengeluaran dinonaktifkan", Toast.LENGTH_SHORT).show()
                        }) { Text("Matikan") }
                    }
                    TextButton(onClick = { showLimitDialog = false }) { Text("Batal") }
                }
            }
        )
    }

    if (showBackupDialog) {
        AlertDialog(
            onDismissRequest = { showBackupDialog = false },
            icon = { Icon(Icons.Rounded.SaveAlt, contentDescription = null) },
            title = { Text("Backup & Ekspor Laporan") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "Simpan salinan data offline ke penyimpanan HP atau Google Drive sebelum ganti perangkat atau memasang update.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    FilledTonalButton(
                        onClick = {
                            showBackupDialog = false
                            val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.getDefault()).format(Date())
                            exportJsonLauncher.launch("LaciPintar_Backup_$stamp.json")
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Icon(Icons.Rounded.CloudDownload, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Simpan File Backup (.JSON)")
                    }

                    OutlinedButton(
                        onClick = {
                            showBackupDialog = false
                            importJsonLauncher.launch(arrayOf("application/json", "*/*"))
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Icon(Icons.Rounded.CloudUpload, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Pulihkan Data dari Backup (.JSON)")
                    }

                    HorizontalDivider()

                    OutlinedButton(
                        onClick = {
                            showBackupDialog = false
                            val stamp = SimpleDateFormat("yyyyMMdd", Locale.getDefault()).format(Date())
                            exportCsvLauncher.launch("LaciPintar_Laporan_$stamp.csv")
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Icon(Icons.Rounded.TableChart, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Ekspor Laporan Excel (.CSV)")
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showBackupDialog = false }) { Text("Tutup") }
            }
        )
    }

    if (showDeveloperDialog) {
        DeveloperAboutDialog(
            context = context,
            onDismiss = { showDeveloperDialog = false }
        )
    }
}

@Composable
fun WidgetSettingsDialog(
    context: Context,
    transactions: List<TransactionEntity>,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var previewMode by remember { mutableIntStateOf(1) } // 0 = 2x2, 1 = 4x2, 2 = 4x3
    var hasCustomBg by remember { mutableStateOf(ExpenseWidgetHelper.hasCustomBackground(context)) }
    var overlayAlpha by remember { mutableFloatStateOf(ExpenseWidgetHelper.getOverlayAlpha(context)) }
    var refreshTick by remember { mutableIntStateOf(0) }
    var isSavingPhoto by remember { mutableStateOf(false) }

    val widgetPhotoLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                isSavingPhoto = true
                val ok = ExpenseWidgetHelper.saveCustomBackground(context, uri)
                isSavingPhoto = false
                if (ok) {
                    hasCustomBg = true
                    refreshTick++
                    Toast.makeText(context, "Foto latar widget diperbarui!", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(context, "Gagal memuat foto widget", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    val previewBitmap = remember(previewMode, hasCustomBg, overlayAlpha, refreshTick, transactions) {
        val (wDp, hDp) = when (previewMode) {
            0 -> 165 to 165
            2 -> 320 to 230
            else -> 320 to 155
        }
        ExpenseWidgetHelper.renderWidgetBitmap(
            context = context,
            widthDp = wDp,
            heightDp = hDp,
            transactions = transactions
        ).asImageBitmap()
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.size(38.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.Widgets,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Kustomisasi Widget",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Grafik donat & foto latar home screen",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                // Pilihan Ukuran Pratinjau
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = previewMode == 0,
                        onClick = { previewMode = 0 },
                        label = { Text("2×2") },
                        modifier = Modifier.weight(1f)
                    )
                    FilterChip(
                        selected = previewMode == 1,
                        onClick = { previewMode = 1 },
                        label = { Text("4×2") },
                        modifier = Modifier.weight(1f)
                    )
                    FilterChip(
                        selected = previewMode == 2,
                        onClick = { previewMode = 2 },
                        label = { Text("4×3") },
                        modifier = Modifier.weight(1f)
                    )
                }

                // Kotak Live Preview
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp)
                    ) {
                        Image(
                            bitmap = previewBitmap,
                            contentDescription = "Pratinjau Widget",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 120.dp, max = 195.dp)
                        )
                    }
                }

                if (isSavingPhoto) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }

                // Tombol Pilih Foto & Reset
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilledTonalButton(
                        onClick = {
                            widgetPhotoLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        },
                        enabled = !isSavingPhoto,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Rounded.Image, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Pilih Foto")
                    }

                    OutlinedButton(
                        onClick = {
                            ExpenseWidgetHelper.clearCustomBackground(context)
                            hasCustomBg = false
                            refreshTick++
                            Toast.makeText(context, "Latar widget dikembalikan ke default", Toast.LENGTH_SHORT).show()
                        },
                        enabled = hasCustomBg && !isSavingPhoto,
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Reset")
                    }
                }

                // Slider Tingkat Gelap Latar jika memakai foto custom
                if (hasCustomBg) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "Tingkat Gelap Latar: ${(overlayAlpha * 100).toInt()}%",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Slider(
                            value = overlayAlpha,
                            onValueChange = { newVal ->
                                overlayAlpha = newVal
                                ExpenseWidgetHelper.setOverlayAlpha(context, newVal)
                                refreshTick++
                            },
                            valueRange = 0.20f..0.88f
                        )
                    }
                }

                Text(
                    text = "Cara pasang: Tekan & tahan area kosong di layar utama HP → pilih Widget → cari Laci Pintar (2×2, 4×2, atau 4×3).",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Button(
                    onClick = onDismiss,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(46.dp)
                ) {
                    Text("Tutup", fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

private data class CategoryBudgetDisplayItem(
    val category: String,
    val spent: Long,
    val limit: Long
)

@Composable
fun HomeAiTab(
    modifier: Modifier = Modifier,
    transactions: List<TransactionEntity>,
    wallets: List<WalletEntity>,
    selectedWalletName: String,
    onSelectWallet: (String) -> Unit,
    selectedMonthOffset: Int,
    onPrevMonth: () -> Unit,
    onNextMonth: () -> Unit,
    onResetCurrentMonth: () -> Unit,
    monthlySpendingLimit: Long,
    onOpenLimitDialog: () -> Unit,
    categoryBudgets: Map<String, Long>,
    onOpenCategoryBudgetSheet: () -> Unit,
    commandText: String,
    onCommandChange: (String) -> Unit,
    isLoading: Boolean,
    onSendCommand: () -> Unit,
    onVoiceCommand: () -> Unit,
    onScanCamera: () -> Unit,
    onPickGallery: () -> Unit,
    onDeleteTransaction: (TransactionEntity) -> Unit
) {
    var expandAllCategories by remember { mutableStateOf(false) }

    val dailyAllowanceInfo = remember(transactions, monthlySpendingLimit, categoryBudgets, selectedMonthOffset) {
        if (selectedMonthOffset != 0) {
            null
        } else {
            DailyAllowanceHelper.calculate(
                transactions = transactions,
                monthlySpendingLimit = monthlySpendingLimit,
                categoryBudgets = categoryBudgets
            )
        }
    }

    val (periodStart, periodEnd, periodLabel) = remember(selectedMonthOffset) {
        val idLocale = Locale("id", "ID")
        val cal = Calendar.getInstance().apply {
            add(Calendar.MONTH, selectedMonthOffset)
            set(Calendar.DAY_OF_MONTH, 1)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val start = cal.timeInMillis
        val rawLabel = SimpleDateFormat("MMMM yyyy", idLocale).format(cal.time)
        val label = rawLabel.replaceFirstChar { if (it.isLowerCase()) it.titlecase(idLocale) else it.toString() }
        cal.add(Calendar.MONTH, 1)
        val end = cal.timeInMillis - 1L
        Triple(start, end, label)
    }

    val filteredTransactions = remember(transactions, periodStart, periodEnd) {
        transactions.filter { it.timestamp in periodStart..periodEnd }
    }

    val totalWalletBalance = wallets.sumOf { it.balance }
    val totalIncome = filteredTransactions.filter { it.type == "INCOME" && it.category != "Transfer" }.sumOf { it.amount }
    val totalExpense = filteredTransactions.filter { it.type == "EXPENSE" && it.category != "Transfer" }.sumOf { it.amount }

    val categoryDisplayItems = remember(filteredTransactions, categoryBudgets) {
        val spentByLower = mutableMapOf<String, Long>()
        val canonicalNames = linkedMapOf<String, String>()

        categoryBudgets.keys.forEach { cat ->
            canonicalNames[cat.lowercase(Locale.getDefault())] = cat
        }

        filteredTransactions
            .filter {
                it.type == "EXPENSE" &&
                    !it.category.equals("Transfer", ignoreCase = true) &&
                    !it.category.equals("Tabungan", ignoreCase = true)
            }
            .forEach { tx ->
                val rawCat = tx.category.ifBlank { "Lainnya" }
                val key = rawCat.lowercase(Locale.getDefault())
                if (!canonicalNames.containsKey(key)) {
                    canonicalNames[key] = rawCat.replaceFirstChar {
                        if (it.isLowerCase()) it.titlecase(Locale("id", "ID")) else it.toString()
                    }
                }
                spentByLower[key] = (spentByLower[key] ?: 0L) + tx.amount
            }

        if (canonicalNames.isEmpty()) {
            listOf("Makanan", "Transport", "Belanja").forEach { defaultCat ->
                canonicalNames[defaultCat.lowercase(Locale.getDefault())] = defaultCat
            }
        }

        canonicalNames.map { (lowerKey, displayName) ->
            val limit = categoryBudgets.entries
                .find { it.key.equals(displayName, ignoreCase = true) }
                ?.value ?: 0L
            val spent = spentByLower[lowerKey] ?: 0L
            CategoryBudgetDisplayItem(
                category = displayName,
                spent = spent,
                limit = limit
            )
        }.sortedWith(
            compareByDescending<CategoryBudgetDisplayItem> { it.limit > 0L }
                .thenByDescending {
                    if (it.limit > 0L) it.spent.toDouble() / it.limit.toDouble() else 0.0
                }
                .thenByDescending { it.spent }
        )
    }

    val visibleCategoryItems = remember(categoryDisplayItems, expandAllCategories) {
        if (expandAllCategories || categoryDisplayItems.size <= 3) {
            categoryDisplayItems
        } else {
            categoryDisplayItems.take(3)
        }
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onPrevMonth) {
                        Icon(Icons.Rounded.ChevronLeft, contentDescription = "Bulan Sebelumnya")
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            periodLabel,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        if (selectedMonthOffset != 0) {
                            TextButton(
                                onClick = onResetCurrentMonth,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                            ) {
                                Text("Bulan Ini", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                    IconButton(
                        onClick = onNextMonth,
                        enabled = selectedMonthOffset < 0
                    ) {
                        Icon(Icons.Rounded.ChevronRight, contentDescription = "Bulan Berikutnya")
                    }
                }
            }
        }

        item {
            ElevatedCard(
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.elevatedCardColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(20.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "Total Saldo Semua Dompet & ATM",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                        FilledTonalButton(
                            onClick = onOpenLimitDialog,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                            modifier = Modifier.height(30.dp)
                        ) {
                            Icon(Icons.Rounded.Tune, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(
                                if (monthlySpendingLimit > 0L) "Limit" else "Atur Limit",
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                    }
                    Text(
                        formatRupiah(totalWalletBalance),
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.ExtraBold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column {
                            Text("Pemasukan ($periodLabel)", style = MaterialTheme.typography.labelSmall)
                            Text(
                                "+ ${formatRupiah(totalIncome)}",
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Text("Pengeluaran ($periodLabel)", style = MaterialTheme.typography.labelSmall)
                            Text(
                                "- ${formatRupiah(totalExpense)}",
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }

                    if (monthlySpendingLimit > 0L) {
                        val limitRatio = (totalExpense.toFloat() / monthlySpendingLimit.toFloat()).coerceIn(0f, 1f)
                        val percentUsed = ((totalExpense.toDouble() / monthlySpendingLimit.toDouble()) * 100).toInt()
                        Spacer(modifier = Modifier.height(10.dp))
                        LinearProgressIndicator(
                            progress = { limitRatio },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(8.dp),
                            color = if (percentUsed >= 80) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                        )
                        Text(
                            when {
                                totalExpense > monthlySpendingLimit ->
                                    "Melebihi batas! Terpakai $percentUsed% dari limit ${formatRupiah(monthlySpendingLimit)}"
                                percentUsed >= 80 ->
                                    "Hampir mencapai batas! Terpakai $percentUsed% dari ${formatRupiah(monthlySpendingLimit)}"
                                else ->
                                    "Terpakai $percentUsed% dari batas ${formatRupiah(monthlySpendingLimit)}"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = if (percentUsed >= 80) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(top = 4.dp)
                        )
                    } else if (totalIncome > 0) {
                        val expenseRatio = (totalExpense.toFloat() / totalIncome.toFloat()).coerceIn(0f, 1f)
                        Spacer(modifier = Modifier.height(10.dp))
                        LinearProgressIndicator(
                            progress = { expenseRatio },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(8.dp),
                            color = if (expenseRatio > 0.8f) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                        )
                        Text(
                            "Rasio terpakai: ${(expenseRatio * 100).toInt()}% dari pemasukan bulan ini",
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(top = 4.dp)
                        )
                    }
                }
            }
        }

        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Pilih Sumber Dana / Tujuan Saldo:",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold
                )
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(wallets, key = { it.id }) { wallet ->
                        FilterChip(
                            selected = wallet.name == selectedWalletName,
                            onClick = { onSelectWallet(wallet.name) },
                            label = { Text("${wallet.name} (${formatRupiah(wallet.balance)})") }
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = commandText,
                        onValueChange = onCommandChange,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(16.dp),
                        label = { Text("Catat Cepat (ketik / tekan mik)") },
                        trailingIcon = {
                            IconButton(
                                enabled = commandText.isNotBlank() && !isLoading,
                                onClick = onSendCommand
                            ) {
                                Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = "Kirim Perintah")
                            }
                        }
                    )
                    FilledIconButton(
                        onClick = onVoiceCommand,
                        enabled = !isLoading,
                        modifier = Modifier.size(56.dp),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Icon(
                            Icons.Rounded.Mic,
                            contentDescription = "Perintah Suara",
                            modifier = Modifier.size(26.dp)
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilledTonalButton(
                        onClick = onScanCamera,
                        enabled = !isLoading,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Icon(Icons.Rounded.CameraAlt, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Scan Struk")
                    }
                    OutlinedButton(
                        onClick = onPickGallery,
                        enabled = !isLoading,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Icon(Icons.Rounded.Image, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Foto Galeri")
                    }
                }

                if (isLoading) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        }

        if (dailyAllowanceInfo != null) {
            item {
                DailyAllowanceCard(info = dailyAllowanceInfo)
            }
        }

        item {
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                modifier = Modifier.fillMaxWidth()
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
                        Column {
                            Text(
                                "Anggaran Kategori",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                "Pantau pos pengeluaran $periodLabel",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        FilledTonalButton(
                            onClick = onOpenCategoryBudgetSheet,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                            modifier = Modifier.height(32.dp)
                        ) {
                            Icon(Icons.Rounded.Tune, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Atur", style = MaterialTheme.typography.labelSmall)
                        }
                    }

                    visibleCategoryItems.forEach { item ->
                        CategoryBudgetProgressRow(item = item)
                    }

                    if (categoryDisplayItems.size > 3) {
                        TextButton(
                            onClick = { expandAllCategories = !expandAllCategories },
                            modifier = Modifier.align(Alignment.CenterHorizontally),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp)
                        ) {
                            Text(
                                if (expandAllCategories) {
                                    "Tampilkan Lebih Sedikit"
                                } else {
                                    "Lihat Semua Kategori (${categoryDisplayItems.size})"
                                },
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                    }
                }
            }
        }

        item {
            SummaryChartCard(
                periodLabel = periodLabel,
                periodTransactions = filteredTransactions
            )
        }

        item {
            Text(
                "Riwayat $periodLabel (${filteredTransactions.size})",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
        }

        if (filteredTransactions.isEmpty()) {
            item {
                Text(
                    "Belum ada catatan transaksi di periode $periodLabel.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            items(filteredTransactions, key = { it.id }) { item ->
                TransactionRow(
                    item = item,
                    onDelete = { onDeleteTransaction(item) }
                )
            }
        }

        item { Spacer(modifier = Modifier.height(24.dp)) }
    }
}

@Composable
private fun DailyAllowanceCard(info: DailyAllowanceInfo) {
    val isOver = info.remainingToday < 0L
    val ratio = when {
        info.isMonthlyBudgetExhausted -> 1f
        info.dailyAllowance > 0L -> (info.spentToday.toFloat() / info.dailyAllowance.toFloat()).coerceIn(0f, 1f)
        info.spentToday > 0L -> 1f
        else -> 0f
    }
    val statusColor = when {
        info.isMonthlyBudgetExhausted || isOver -> MaterialTheme.colorScheme.error
        ratio >= 0.8f -> Color(0xFFD97706)
        else -> MaterialTheme.colorScheme.primary
    }

    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Surface(
                        shape = CircleShape,
                        color = if (info.isMonthlyBudgetExhausted || isOver) {
                            MaterialTheme.colorScheme.errorContainer
                        } else {
                            MaterialTheme.colorScheme.primaryContainer
                        },
                        modifier = Modifier.size(38.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.Today,
                                contentDescription = "Jatah Hari Ini",
                                modifier = Modifier.size(19.dp),
                                tint = if (info.isMonthlyBudgetExhausted || isOver) {
                                    MaterialTheme.colorScheme.onErrorContainer
                                } else {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                }
                            )
                        }
                    }
                    Column {
                        Text(
                            "Jatah Hari Ini",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            buildString {
                                append("Sisa ${info.remainingDaysInMonth} hari bulan ini")
                                if (info.isFromCategorySum) append(" • Dari anggaran kategori")
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = when {
                            info.isMonthlyBudgetExhausted -> "Rp 0"
                            isOver -> "- ${formatRupiah(-info.remainingToday)}"
                            else -> formatRupiah(info.remainingToday)
                        },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.ExtraBold,
                        color = statusColor
                    )
                    Text(
                        text = when {
                            info.isMonthlyBudgetExhausted -> "Limit bulanan habis"
                            isOver -> "Melewati jatah"
                            else -> "Sisa aman hari ini"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = statusColor
                    )
                }
            }

            LinearProgressIndicator(
                progress = { ratio },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(CircleShape),
                color = statusColor
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    "Terpakai hari ini: ${formatRupiah(info.spentToday)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    "Jatah: ${formatRupiah(info.dailyAllowance)} / hari",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun CategoryBudgetProgressRow(item: CategoryBudgetDisplayItem) {
    val hasLimit = item.limit > 0L
    val ratio = if (hasLimit) (item.spent.toFloat() / item.limit.toFloat()).coerceIn(0f, 1f) else 0f
    val percent = if (hasLimit) ((item.spent.toDouble() / item.limit.toDouble()) * 100).toInt() else 0

    val progressColor = when {
        !hasLimit -> MaterialTheme.colorScheme.primary
        percent >= 100 -> MaterialTheme.colorScheme.error
        percent >= 80 -> Color(0xFFD97706)
        else -> MaterialTheme.colorScheme.primary
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Surface(
            shape = CircleShape,
            color = if (hasLimit && percent >= 100) {
                MaterialTheme.colorScheme.errorContainer
            } else {
                MaterialTheme.colorScheme.secondaryContainer
            },
            modifier = Modifier.size(38.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = CategoryBudgetHelper.getCategoryIcon(item.category),
                    contentDescription = item.category,
                    modifier = Modifier.size(19.dp),
                    tint = if (hasLimit && percent >= 100) {
                        MaterialTheme.colorScheme.onErrorContainer
                    } else {
                        MaterialTheme.colorScheme.onSecondaryContainer
                    }
                )
            }
        }

        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    item.category,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold
                )
                if (hasLimit) {
                    Text(
                        "${formatRupiah(item.spent)} / ${formatRupiah(item.limit)}",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium,
                        color = if (percent >= 80) progressColor else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Text(
                        "${formatRupiah(item.spent)} • Tanpa batas",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (hasLimit) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    LinearProgressIndicator(
                        progress = { ratio },
                        modifier = Modifier
                            .weight(1f)
                            .height(6.dp)
                            .clip(CircleShape),
                        color = progressColor
                    )
                    Text(
                        "$percent%",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = progressColor
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CategoryBudgetBottomSheet(
    transactions: List<TransactionEntity>,
    currentBudgets: Map<String, Long>,
    onDismiss: () -> Unit,
    onSaveBudgets: (Map<String, Long>) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    val allCategories = remember(transactions, currentBudgets) {
        val ordered = linkedMapOf<String, String>()
        CategoryBudgetHelper.DEFAULT_CATEGORIES.forEach { cat ->
            ordered[cat.lowercase(Locale.getDefault())] = cat
        }
        currentBudgets.keys.forEach { cat ->
            val key = cat.lowercase(Locale.getDefault())
            if (!ordered.containsKey(key)) ordered[key] = cat
        }
        transactions
            .filter {
                it.type == "EXPENSE" &&
                    !it.category.equals("Transfer", ignoreCase = true) &&
                    !it.category.equals("Tabungan", ignoreCase = true)
            }
            .forEach { tx ->
                val raw = tx.category.trim()
                val key = raw.lowercase(Locale.getDefault())
                if (raw.isNotBlank() && !ordered.containsKey(key)) {
                    ordered[key] = raw.replaceFirstChar {
                        if (it.isLowerCase()) it.titlecase(Locale("id", "ID")) else it.toString()
                    }
                }
            }
        ordered.values.toList()
    }

    val inputMap = remember(allCategories, currentBudgets) {
        mutableStateMapOf<String, String>().apply {
            allCategories.forEach { cat ->
                val existing = currentBudgets.entries
                    .find { it.key.equals(cat, ignoreCase = true) }
                    ?.value ?: 0L
                put(cat, if (existing > 0L) existing.toString() else "")
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "Atur Anggaran Kategori",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        "Opsional — kosongkan jika kategori tidak perlu dibatasi",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, contentDescription = "Tutup")
                }
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items(allCategories, key = { it }) { category ->
                    val suggested = remember(transactions, category) {
                        CategoryBudgetHelper.suggestLastMonthBudget(transactions, category)
                    }
                    val currentText = inputMap[category].orEmpty()

                    Card(
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Surface(
                                    shape = CircleShape,
                                    color = MaterialTheme.colorScheme.secondaryContainer,
                                    modifier = Modifier.size(36.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = CategoryBudgetHelper.getCategoryIcon(category),
                                            contentDescription = category,
                                            modifier = Modifier.size(18.dp),
                                            tint = MaterialTheme.colorScheme.onSecondaryContainer
                                        )
                                    }
                                }
                                Text(
                                    category,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedTextField(
                                    value = currentText,
                                    onValueChange = { raw ->
                                        inputMap[category] = raw.filter { it.isDigit() }
                                    },
                                    modifier = Modifier.width(160.dp),
                                    singleLine = true,
                                    prefix = { Text("Rp ") },
                                    placeholder = { Text("Tanpa batas", style = MaterialTheme.typography.labelSmall) },
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    shape = RoundedCornerShape(12.dp)
                                )
                            }

                            if (suggested > 0L) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End
                                ) {
                                    AssistChip(
                                        onClick = { inputMap[category] = suggested.toString() },
                                        label = {
                                            Text(
                                                "Saran bulan lalu: ${formatRupiah(suggested)}",
                                                style = MaterialTheme.typography.labelSmall
                                            )
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Button(
                onClick = {
                    val result = linkedMapOf<String, Long>()
                    allCategories.forEach { cat ->
                        val amount = inputMap[cat]?.toLongOrNull() ?: 0L
                        if (amount > 0L) {
                            result[cat] = amount
                        }
                    }
                    onSaveBudgets(result)
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp),
                shape = RoundedCornerShape(16.dp)
            ) {
                Text("Simpan Anggaran", fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
fun WalletsTab(
    modifier: Modifier = Modifier,
    wallets: List<WalletEntity>,
    onAddWallet: (String, String, Long) -> Unit,
    onUpdateBalance: (WalletEntity, Long) -> Unit,
    onDeleteWallet: (WalletEntity) -> Unit
) {
    var showAddDialog by remember { mutableStateOf(false) }
    var editingWallet by remember { mutableStateOf<WalletEntity?>(null) }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Column {
                Text("Dompet, E-Wallet & ATM", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(
                    "Atur sendiri saldo DANA, ShopeePay, SeaBank, ATM, atau Tunai",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        item {
            Button(
                onClick = { showAddDialog = true },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp)
            ) {
                Icon(Icons.Rounded.Add, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text("Tambah Akun E-Wallet / ATM Baru")
            }
        }

        items(wallets, key = { it.id }) { wallet ->
            ElevatedCard(
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(wallet.name, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                        Text(
                            when (wallet.type) {
                                "EWALLET" -> "E-Wallet"
                                "BANK" -> "Bank / ATM"
                                else -> "Uang Tunai"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            formatRupiah(wallet.balance),
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.ExtraBold,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    FilledTonalIconButton(onClick = { editingWallet = wallet }) {
                        Icon(Icons.Rounded.Edit, contentDescription = "Ubah Saldo")
                    }
                    Spacer(Modifier.width(4.dp))
                    IconButton(onClick = { onDeleteWallet(wallet) }) {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "Hapus Akun")
                    }
                }
            }
        }

        item { Spacer(modifier = Modifier.height(24.dp)) }
    }

    if (showAddDialog) {
        var name by remember { mutableStateOf("") }
        var type by remember { mutableStateOf("EWALLET") }
        var balanceStr by remember { mutableStateOf("") }

        AlertDialog(
            onDismissRequest = { showAddDialog = false },
            title = { Text("Tambah Dompet / ATM") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("Nama (cth: GoPay, BRI, OVO)") },
                        singleLine = true
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(selected = type == "EWALLET", onClick = { type = "EWALLET" }, label = { Text("E-Wallet") })
                        FilterChip(selected = type == "BANK", onClick = { type = "BANK" }, label = { Text("Bank/ATM") })
                        FilterChip(selected = type == "CASH", onClick = { type = "CASH" }, label = { Text("Tunai") })
                    }
                    OutlinedTextField(
                        value = balanceStr,
                        onValueChange = { balanceStr = it.filter { c -> c.isDigit() } },
                        label = { Text("Saldo Saat Ini (Rp)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = name.isNotBlank(),
                    onClick = {
                        onAddWallet(name.trim(), type, balanceStr.toLongOrNull() ?: 0L)
                        showAddDialog = false
                    }
                ) { Text("Simpan") }
            },
            dismissButton = {
                TextButton(onClick = { showAddDialog = false }) { Text("Batal") }
            }
        )
    }

    editingWallet?.let { wallet ->
        var newBalanceStr by remember { mutableStateOf(wallet.balance.toString()) }
        AlertDialog(
            onDismissRequest = { editingWallet = null },
            title = { Text("Atur Saldo ${wallet.name}") },
            text = {
                OutlinedTextField(
                    value = newBalanceStr,
                    onValueChange = { newBalanceStr = it.filter { c -> c.isDigit() } },
                    label = { Text("Nominal Saldo Baru (Rp)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true
                )
            },
            confirmButton = {
                Button(onClick = {
                    onUpdateBalance(wallet, newBalanceStr.toLongOrNull() ?: 0L)
                    editingWallet = null
                }) { Text("Perbarui") }
            },
            dismissButton = {
                TextButton(onClick = { editingWallet = null }) { Text("Batal") }
            }
        )
    }
}

@Composable
fun SavingsTab(
    modifier: Modifier = Modifier,
    goals: List<SavingsGoalEntity>,
    wallets: List<WalletEntity>,
    onCreateGoal: (String, Long, Boolean, Int) -> Unit,
    onToggleReminder: (SavingsGoalEntity, Boolean) -> Unit,
    onUpdateInterval: (SavingsGoalEntity, Int) -> Unit,
    onDepositToGoal: (SavingsGoalEntity, Long, WalletEntity) -> Unit,
    onDeleteGoal: (SavingsGoalEntity) -> Unit
) {
    var showCreateDialog by remember { mutableStateOf(false) }
    var depositGoal by remember { mutableStateOf<SavingsGoalEntity?>(null) }
    var editScheduleGoal by remember { mutableStateOf<SavingsGoalEntity?>(null) }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Column {
                Text("Program Menabung", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(
                    "Sisihkan dana dari E-Wallet, ATM, atau Tunai dengan jadwal pengingat fleksibel",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        item {
            Button(
                onClick = { showCreateDialog = true },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp)
            ) {
                Icon(Icons.Rounded.Add, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text("Buat Target Tabungan Baru")
            }
        }

        items(goals, key = { it.id }) { goal ->
            val progress = if (goal.targetAmount > 0) {
                (goal.currentAmount.toFloat() / goal.targetAmount.toFloat()).coerceIn(0f, 1f)
            } else 0f

            ElevatedCard(
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(goal.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        IconButton(onClick = { onDeleteGoal(goal) }) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = "Hapus Target")
                        }
                    }

                    Text(
                        "${formatRupiah(goal.currentAmount)} / ${formatRupiah(goal.targetAmount)} (${(progress * 100).toInt()}%)",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )

                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.fillMaxWidth().height(8.dp)
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                if (goal.reminderEnabled) Icons.Rounded.NotificationsActive else Icons.Rounded.NotificationsOff,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Column {
                                Text("Pengingat", style = MaterialTheme.typography.labelMedium)
                                Text(
                                    formatReminderSchedule(goal.reminderIntervalDays),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            Spacer(Modifier.width(6.dp))
                            Switch(
                                checked = goal.reminderEnabled,
                                onCheckedChange = { onToggleReminder(goal, it) }
                            )
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedButton(
                                onClick = { editScheduleGoal = goal },
                                contentPadding = PaddingValues(horizontal = 10.dp)
                            ) {
                                Icon(Icons.Rounded.Schedule, contentDescription = "Ubah Jadwal", modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Jadwal", style = MaterialTheme.typography.labelMedium)
                            }
                            FilledTonalButton(
                                onClick = { depositGoal = goal },
                                enabled = wallets.isNotEmpty()
                            ) {
                                Text("+ Setor")
                            }
                        }
                    }
                }
            }
        }

        item { Spacer(modifier = Modifier.height(24.dp)) }
    }

    if (showCreateDialog) {
        var title by remember { mutableStateOf("") }
        var targetStr by remember { mutableStateOf("") }
        var reminderEnabled by remember { mutableStateOf(true) }
        var selectedMode by remember { mutableIntStateOf(1) }
        var customDaysStr by remember { mutableStateOf("3") }

        val finalIntervalDays = if (selectedMode == -1) {
            (customDaysStr.toIntOrNull() ?: 1).coerceAtLeast(1)
        } else {
            selectedMode
        }

        AlertDialog(
            onDismissRequest = { showCreateDialog = false },
            title = { Text("Target Tabungan Baru") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = title,
                        onValueChange = { title = it },
                        label = { Text("Nama Target (cth: Modal Usaha, Dana Darurat)") },
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = targetStr,
                        onValueChange = { targetStr = it.filter { c -> c.isDigit() } },
                        label = { Text("Target Nominal (Rp)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = reminderEnabled, onCheckedChange = { reminderEnabled = it })
                        Text("Aktifkan pengingat menabung", style = MaterialTheme.typography.bodySmall)
                    }
                    if (reminderEnabled) {
                        Text("Frekuensi Pengingat:", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            item {
                                FilterChip(
                                    selected = selectedMode == 1,
                                    onClick = { selectedMode = 1 },
                                    label = { Text("Harian") }
                                )
                            }
                            item {
                                FilterChip(
                                    selected = selectedMode == 7,
                                    onClick = { selectedMode = 7 },
                                    label = { Text("Mingguan") }
                                )
                            }
                            item {
                                FilterChip(
                                    selected = selectedMode == 30,
                                    onClick = { selectedMode = 30 },
                                    label = { Text("Bulanan") }
                                )
                            }
                            item {
                                FilterChip(
                                    selected = selectedMode == -1,
                                    onClick = { selectedMode = -1 },
                                    label = { Text("Custom") }
                                )
                            }
                        }
                        if (selectedMode == -1) {
                            OutlinedTextField(
                                value = customDaysStr,
                                onValueChange = { customDaysStr = it.filter { c -> c.isDigit() } },
                                label = { Text("Nabung berapa hari sekali? (cth: 3)") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                singleLine = true
                            )
                        }
                    }
                }
            },
            confirmButton = {
                val isCustomValid = selectedMode != -1 || (customDaysStr.toIntOrNull() ?: 0) >= 1
                Button(
                    enabled = title.isNotBlank() && (targetStr.toLongOrNull() ?: 0L) > 0L && isCustomValid,
                    onClick = {
                        onCreateGoal(title.trim(), targetStr.toLongOrNull() ?: 0L, reminderEnabled, finalIntervalDays)
                        showCreateDialog = false
                    }
                ) { Text("Buat") }
            },
            dismissButton = {
                TextButton(onClick = { showCreateDialog = false }) { Text("Batal") }
            }
        )
    }

    editScheduleGoal?.let { goal ->
        val initialMode = when (goal.reminderIntervalDays) {
            1 -> 1
            7 -> 7
            30 -> 30
            else -> -1
        }
        var selectedMode by remember { mutableIntStateOf(initialMode) }
        var customDaysStr by remember {
            mutableStateOf(if (initialMode == -1) goal.reminderIntervalDays.toString() else "3")
        }

        val finalIntervalDays = if (selectedMode == -1) {
            (customDaysStr.toIntOrNull() ?: 1).coerceAtLeast(1)
        } else {
            selectedMode
        }

        AlertDialog(
            onDismissRequest = { editScheduleGoal = null },
            title = { Text("Atur Jadwal ${goal.title}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Pilih seberapa sering ingin diingatkan:", style = MaterialTheme.typography.bodySmall)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        item {
                            FilterChip(
                                selected = selectedMode == 1,
                                onClick = { selectedMode = 1 },
                                label = { Text("Harian") }
                            )
                        }
                        item {
                            FilterChip(
                                selected = selectedMode == 7,
                                onClick = { selectedMode = 7 },
                                label = { Text("Mingguan") }
                            )
                        }
                        item {
                            FilterChip(
                                selected = selectedMode == 30,
                                onClick = { selectedMode = 30 },
                                label = { Text("Bulanan") }
                            )
                        }
                        item {
                            FilterChip(
                                selected = selectedMode == -1,
                                onClick = { selectedMode = -1 },
                                label = { Text("Custom") }
                            )
                        }
                    }
                    if (selectedMode == -1) {
                        OutlinedTextField(
                            value = customDaysStr,
                            onValueChange = { customDaysStr = it.filter { c -> c.isDigit() } },
                            label = { Text("Nabung berapa hari sekali? (cth: 3)") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true
                        )
                    }
                }
            },
            confirmButton = {
                val isCustomValid = selectedMode != -1 || (customDaysStr.toIntOrNull() ?: 0) >= 1
                Button(
                    enabled = isCustomValid,
                    onClick = {
                        onUpdateInterval(goal, finalIntervalDays)
                        editScheduleGoal = null
                    }
                ) { Text("Simpan") }
            },
            dismissButton = {
                TextButton(onClick = { editScheduleGoal = null }) { Text("Batal") }
            }
        )
    }

    depositGoal?.let { goal ->
        var amountStr by remember { mutableStateOf("") }
        var chosenWallet by remember { mutableStateOf(wallets.firstOrNull()) }

        AlertDialog(
            onDismissRequest = { depositGoal = null },
            title = { Text("Setor ke ${goal.title}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = amountStr,
                        onValueChange = { amountStr = it.filter { c -> c.isDigit() } },
                        label = { Text("Nominal Tabungan (Rp)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true
                    )
                    Text("Ambil dana dari:", style = MaterialTheme.typography.labelMedium)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(wallets, key = { it.id }) { wallet ->
                            FilterChip(
                                selected = chosenWallet?.id == wallet.id,
                                onClick = { chosenWallet = wallet },
                                label = { Text("${wallet.name} (${formatRupiah(wallet.balance)})") }
                            )
                        }
                    }
                }
            },
            confirmButton = {
                val amt = amountStr.toLongOrNull() ?: 0L
                val w = chosenWallet
                Button(
                    enabled = amt > 0L && w != null,
                    onClick = {
                        if (w != null) {
                            onDepositToGoal(goal, amt, w)
                            depositGoal = null
                        }
                    }
                ) { Text("Tabung Sekarang") }
            },
            dismissButton = {
                TextButton(onClick = { depositGoal = null }) { Text("Batal") }
            }
        )
    }
}

fun formatReminderSchedule(days: Int): String = when (days) {
    1 -> "Harian (tiap hari)"
    7 -> "Mingguan (tiap 7 hari)"
    30 -> "Bulanan (tiap 30 hari)"
    else -> "Tiap $days hari sekali"
}

@Composable
fun TransactionRow(item: TransactionEntity, onDelete: () -> Unit) {
    val isIncome = item.type == "INCOME"
    val dateStr = remember(item.timestamp) {
        SimpleDateFormat("dd MMM yyyy, HH:mm", Locale("id", "ID")).format(Date(item.timestamp))
    }

    val badgeIcon = remember(item.category, item.title, item.type) {
        val combined = "${item.category} ${item.title}".lowercase(Locale.getDefault())
        when {
            listOf("makan", "minum", "nasi", "goreng", "mie", "ayam", "bakso", "soto", "kopi", "teh", "jajan", "warung", "kantin", "snack", "food")
                .any { combined.contains(it) } -> Icons.Rounded.Restaurant
            listOf("transport", "bensin", "pertalite", "pertamax", "gojek", "grab", "ojek", "parkir", "bus", "kereta", "tol")
                .any { combined.contains(it) } -> Icons.Rounded.DirectionsCar
            listOf("belanja", "indomaret", "alfamart", "shopee", "tokopedia", "baju", "sabun", "supermarket")
                .any { combined.contains(it) } -> Icons.Rounded.ShoppingBag
            listOf("tagihan", "listrik", "token", "pulsa", "kuota", "internet", "wifi", "air", "pdam", "kos")
                .any { combined.contains(it) } -> Icons.Rounded.ReceiptLong
            item.category.equals("Tabungan", ignoreCase = true) || combined.contains("nabung") -> Icons.Rounded.Savings
            item.category.equals("Transfer", ignoreCase = true) || combined.contains("transfer") -> Icons.Rounded.SwapHoriz
            isIncome -> Icons.Rounded.Payments
            else -> CategoryBudgetHelper.getCategoryIcon(item.category)
        }
    }

    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(item.title, fontWeight = FontWeight.SemiBold)
                Text(
                    "${item.walletName} • ${item.category} • $dateStr",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(
                text = (if (isIncome) "+ " else "- ") + formatRupiah(item.amount),
                fontWeight = FontWeight.Bold,
                color = if (isIncome) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
            )
            Spacer(modifier = Modifier.width(8.dp))
            Surface(
                shape = CircleShape,
                color = if (isIncome) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.secondaryContainer
                },
                modifier = Modifier.size(34.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = badgeIcon,
                        contentDescription = item.category,
                        modifier = Modifier.size(18.dp),
                        tint = if (isIncome) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSecondaryContainer
                        }
                    )
                }
            }
            IconButton(onClick = onDelete) {
                Icon(
                    Icons.Rounded.DeleteOutline,
                    contentDescription = "Hapus",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
fun DeveloperAboutDialog(context: Context, onDismiss: () -> Unit) {
    val clipboardManager = LocalClipboardManager.current

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 20.dp)
                    ) {
                        Surface(
                            shape = CircleShape,
                            border = BorderStroke(2.5.dp, MaterialTheme.colorScheme.primary),
                            shadowElevation = 2.dp,
                            modifier = Modifier.size(84.dp)
                        ) {
                            Image(
                                painter = painterResource(id = R.drawable.dev_logo),
                                contentDescription = "Logo Developer",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clip(CircleShape)
                            )
                        }

                        Text(
                            text = DevMeta.APP_NAME,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.ExtraBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )

                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.primary
                        ) {
                            Text(
                                text = "Versi ${DevMeta.APP_VERSION}",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                            )
                        }

                        Text(
                            text = "Catatan keuangan harian, dompet digital & target tabungan offline.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                    }
                }

                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 18.dp)
                ) {
                    Text(
                        text = "PENGEMBANG",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )

                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp)
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.primaryContainer,
                                modifier = Modifier.size(40.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Rounded.Person,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = DevMeta.DEVELOPER_NAME,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = "Android & Kotlin Developer",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    if (DevMeta.EMAIL.isNotBlank() ||
                        DevMeta.IG_PRIMARY.isNotBlank() ||
                        DevMeta.IG_SECONDARY.isNotBlank() ||
                        DevMeta.PHONE.isNotBlank()
                    ) {
                        Text(
                            text = "KONTAK & SOSIAL",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(top = 4.dp)
                        )
                    }

                    if (DevMeta.EMAIL.isNotBlank()) {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .clickable {
                                    runCatching {
                                        val intent = Intent(
                                            Intent.ACTION_SENDTO,
                                            Uri.parse("mailto:${DevMeta.EMAIL}")
                                        )
                                        context.startActivity(intent)
                                    }.onFailure {
                                        Toast.makeText(context, "Aplikasi email tidak ditemukan", Toast.LENGTH_SHORT).show()
                                    }
                                }
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp)
                            ) {
                                Surface(
                                    shape = CircleShape,
                                    color = MaterialTheme.colorScheme.secondaryContainer,
                                    modifier = Modifier.size(36.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = Icons.Rounded.Email,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Email",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Text(
                                        text = DevMeta.EMAIL,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                                TextButton(
                                    onClick = {
                                        clipboardManager.setText(AnnotatedString(DevMeta.EMAIL))
                                        Toast.makeText(context, "Email disalin", Toast.LENGTH_SHORT).show()
                                    }
                                ) {
                                    Text("Salin", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }

                    if (DevMeta.IG_PRIMARY.isNotBlank()) {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .clickable {
                                    runCatching {
                                        val intent = Intent(
                                            Intent.ACTION_VIEW,
                                            Uri.parse(DevMeta.IG_PRIMARY_URL)
                                        )
                                        context.startActivity(intent)
                                    }.onFailure {
                                        Toast.makeText(context, "Browser tidak ditemukan", Toast.LENGTH_SHORT).show()
                                    }
                                }
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp)
                            ) {
                                Surface(
                                    shape = CircleShape,
                                    color = MaterialTheme.colorScheme.secondaryContainer,
                                    modifier = Modifier.size(36.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = Icons.Rounded.AlternateEmail,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Instagram Utama",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Text(
                                        text = "@${DevMeta.IG_PRIMARY}",
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                                Icon(
                                    imageVector = Icons.Rounded.ChevronRight,
                                    contentDescription = "Buka Instagram Utama",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }

                    if (DevMeta.IG_SECONDARY.isNotBlank()) {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .clickable {
                                    runCatching {
                                        val intent = Intent(
                                            Intent.ACTION_VIEW,
                                            Uri.parse(DevMeta.IG_SECONDARY_URL)
                                        )
                                        context.startActivity(intent)
                                    }.onFailure {
                                        Toast.makeText(context, "Browser tidak ditemukan", Toast.LENGTH_SHORT).show()
                                    }
                                }
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp)
                            ) {
                                Surface(
                                    shape = CircleShape,
                                    color = MaterialTheme.colorScheme.secondaryContainer,
                                    modifier = Modifier.size(36.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = Icons.Rounded.AlternateEmail,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Instagram Kedua",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Text(
                                        text = "@${DevMeta.IG_SECONDARY}",
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                                Icon(
                                    imageVector = Icons.Rounded.ChevronRight,
                                    contentDescription = "Buka Instagram Kedua",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }

                    if (DevMeta.PHONE.isNotBlank()) {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .clickable {
                                    runCatching {
                                        val intent = Intent(
                                            Intent.ACTION_DIAL,
                                            Uri.parse("tel:+${DevMeta.PHONE}")
                                        )
                                        context.startActivity(intent)
                                    }
                                }
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp)
                            ) {
                                Surface(
                                    shape = CircleShape,
                                    color = MaterialTheme.colorScheme.secondaryContainer,
                                    modifier = Modifier.size(36.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = Icons.Rounded.Call,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Telepon",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Text(
                                        text = "+${DevMeta.PHONE}",
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                                Icon(
                                    imageVector = Icons.Rounded.ChevronRight,
                                    contentDescription = "Hubungi",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(4.dp))

                    Button(
                        onClick = onDismiss,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(46.dp)
                    ) {
                        Text("Tutup", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

fun buildBackupJson(
    wallets: List<WalletEntity>,
    transactions: List<TransactionEntity>,
    goals: List<SavingsGoalEntity>,
    monthlySpendingLimit: Long,
    categoryBudgets: Map<String, Long>
): String {
    val root = JSONObject().apply {
        put("app", "LaciPintar")
        put("version", 3)
        put("exportedAt", System.currentTimeMillis())
        put("monthlySpendingLimit", monthlySpendingLimit)
        put("categoryBudgets", CategoryBudgetHelper.categoryBudgetsToJson(categoryBudgets))
    }

    val walletsArr = JSONArray()
    wallets.forEach { w ->
        walletsArr.put(JSONObject().apply {
            put("name", w.name)
            put("type", w.type)
            put("balance", w.balance)
        })
    }
    root.put("wallets", walletsArr)

    val txArr = JSONArray()
    transactions.forEach { t ->
        txArr.put(JSONObject().apply {
            put("title", t.title)
            put("amount", t.amount)
            put("type", t.type)
            put("category", t.category)
            put("walletName", t.walletName)
            put("timestamp", t.timestamp)
        })
    }
    root.put("transactions", txArr)

    val goalsArr = JSONArray()
    goals.forEach { g ->
        goalsArr.put(JSONObject().apply {
            put("title", g.title)
            put("targetAmount", g.targetAmount)
            put("currentAmount", g.currentAmount)
            put("reminderEnabled", g.reminderEnabled)
            put("reminderIntervalDays", g.reminderIntervalDays)
            put("lastRemindedAt", g.lastRemindedAt)
        })
    }
    root.put("savingsGoals", goalsArr)

    return root.toString(2)
}

fun buildTransactionsCsv(transactions: List<TransactionEntity>): String {
    val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
    val sb = StringBuilder("\uFEFFTanggal,Judul,Tipe,Kategori,Dompet,Nominal\n")
    transactions.forEach { t ->
        val dateStr = dateFormat.format(Date(t.timestamp))
        val safeTitle = "\"${t.title.replace("\"", "\"\"")}\""
        val safeCat = "\"${t.category.replace("\"", "\"\"")}\""
        val safeWallet = "\"${t.walletName.replace("\"", "\"\"")}\""
        val typeLabel = if (t.type == "INCOME") "Pemasukan" else "Pengeluaran"
        sb.append("$dateStr,$safeTitle,$typeLabel,$safeCat,$safeWallet,${t.amount}\n")
    }
    return sb.toString()
}

fun formatRupiah(amount: Long): String {
    val format = NumberFormat.getCurrencyInstance(Locale("id", "ID"))
    format.maximumFractionDigits = 0
    return format.format(amount)
}
