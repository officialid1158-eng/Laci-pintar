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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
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
                        "Anggaran ${entity.category} terlampaui ($pct%): ${formatRupiah(spentThisMonth)} /${formatRupiah(catLimit)}",
                        Toast.LENGTH_LONG
                    ).show()
                    return
                }
                pct >= 80 -> {
                    Toast.makeText(
                        context,
                        "Anggaran ${entity.category} hampir habis ($pct%): ${formatRupiah(spentThisMonth)} /${formatRupiah(catLimit)}",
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
                "Melewati jatah hari ini (${formatRupiah(dailyInfo.spentToday)} /${formatRupiah(dailyInfo.dailyAllowance)})",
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
                    "Transfer ${formatRupiah(entities.first().amount)}: ${entities[0].walletName} →${entities[1].walletName}"
                } else {
                    val entity = entities.first()
                    "$prefix (${entity.walletName}):${entity.title}"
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
                    Toast.makeText(context, "Struk dicatat (${entity.walletName}):${entity.title}", Toast.LENGTH_SHORT).show()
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
                    Toast.makeText(context, "Struk galeri dicatat (${entity.walletName}):${entity.title}", Toast.LENGTH_SHORT).show()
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
                                reminderIntervalDays = intervalDays.coerceAt
