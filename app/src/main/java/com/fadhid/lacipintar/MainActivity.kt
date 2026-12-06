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
import androidx.compose.foundation.Image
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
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
                        Text(DeveloperInfo.APP_NAME, fontWeight = FontWeight.Bold)
                        Text(
                            "Smart Offline Cashflow, E-Wallet & Savings",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                actions = {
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
        // 1. Navigasi Bulan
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

        // 2. Kartu Total Saldo & Ringkasan Bulan Ini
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

        // 3. Area Catat Cepat (Dinaikkan ke atas agar langsung terlihat tanpa scroll)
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

        // 4. Kartu Jatah Hari Ini
        if (dailyAllowanceInfo != null) {
            item {
                DailyAllowanceCard(info = dailyAllowanceInfo)
            }
        }

        // 5. Kartu Anggaran Kategori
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

        // 6. Kartu Grafik Ringkas
        item {
            SummaryChartCard(
                periodLabel = periodLabel,
                periodTransactions = filteredTransactions
            )
        }

        // 7. Riwayat Transaksi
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
    val
