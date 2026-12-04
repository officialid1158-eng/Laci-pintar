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
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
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
import kotlinx.coroutines.launch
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
    var commandText by remember { mutableStateOf("") }
    var isLoading by remember { mutableStateOf(false) }
    var showDeveloperDialog by remember { mutableStateOf(false) }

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

        if (fromVoice) {
            commandText = trimmed
        } else {
            commandText = ""
        }

        scope.launch {
            isLoading = true
            val walletNames = wallets.map { it.name }
            val result = aiService.parseTextCommand("", trimmed, walletNames, selectedWalletName)
            isLoading = false
            result.onSuccess { entities ->
                commandText = ""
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
                commandText = commandText,
                onCommandChange = { commandText = it },
                isLoading = isLoading,
                onSendCommand = { executeTextCommand(commandText, fromVoice = false) },
                onVoiceCommand = {
                    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE, "id-ID")
                        putExtra(RecognizerIntent.EXTRA_PROMPT, "Ucapkan transaksi, cth: beli makan 15 ribu pakai DANA")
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

    if (showDeveloperDialog) {
        DeveloperAboutDialog(
            context = context,
            onDismiss = { showDeveloperDialog = false }
        )
    }
}

@Composable
fun HomeAiTab(
    modifier: Modifier = Modifier,
    transactions: List<TransactionEntity>,
    wallets: List<WalletEntity>,
    selectedWalletName: String,
    onSelectWallet: (String) -> Unit,
    commandText: String,
    onCommandChange: (String) -> Unit,
    isLoading: Boolean,
    onSendCommand: () -> Unit,
    onVoiceCommand: () -> Unit,
    onScanCamera: () -> Unit,
    onPickGallery: () -> Unit,
    onDeleteTransaction: (TransactionEntity) -> Unit
) {
    val totalWalletBalance = wallets.sumOf { it.balance }
    val totalIncome = transactions.filter { it.type == "INCOME" && it.category != "Transfer" }.sumOf { it.amount }
    val totalExpense = transactions.filter { it.type == "EXPENSE" && it.category != "Transfer" }.sumOf { it.amount }
    val expenseRatio = if (totalIncome > 0) (totalExpense.toFloat() / totalIncome.toFloat()).coerceIn(0f, 1f) else 0f

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            ElevatedCard(
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.elevatedCardColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(20.dp)) {
                    Text(
                        "Total Saldo Semua Dompet & ATM",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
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
                            Text("Total Pemasukan", style = MaterialTheme.typography.labelSmall)
                            Text(
                                "+ ${formatRupiah(totalIncome)}",
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Text("Total Pengeluaran", style = MaterialTheme.typography.labelSmall)
                            Text(
                                "- ${formatRupiah(totalExpense)}",
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                    if (totalIncome > 0) {
                        Spacer(modifier = Modifier.height(10.dp))
                        LinearProgressIndicator(
                            progress = { expenseRatio },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(8.dp),
                            color = if (expenseRatio > 0.8f) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                        )
                        Text(
                            "Rasio terpakai: ${(expenseRatio * 100).toInt()}% dari pemasukan",
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(top = 4.dp)
                        )
                    }
                }
            }
        }

        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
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
            }
        }

        item {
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
        }

        item {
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
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            }
        }

        item {
            Text(
                "Riwayat Cashflow (${transactions.size})",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
        }

        items(transactions, key = { it.id }) { item ->
            TransactionRow(
                item = item,
                onDelete = { onDeleteTransaction(item) }
            )
        }

        item { Spacer(modifier = Modifier.height(24.dp)) }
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
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.VerifiedUser, contentDescription = null) },
        title = { Text("Tentang Developer") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    DeveloperInfo.DEVELOPER_NAME,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    "Pengembang ${DeveloperInfo.APP_NAME} v${DeveloperInfo.APP_VERSION}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                HorizontalDivider()

                TextButton(onClick = {
                    val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:${DeveloperInfo.EMAIL}"))
                    context.startActivity(intent)
                }) {
                    Icon(Icons.Rounded.Email, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(DeveloperInfo.EMAIL)
                }

                TextButton(onClick = {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(DeveloperInfo.INSTAGRAM_URL))
                    context.startActivity(intent)
                }) {
                    Icon(Icons.Rounded.AlternateEmail, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("@${DeveloperInfo.INSTAGRAM_USERNAME}")
                }

                TextButton(onClick = {
                    val intent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:+${DeveloperInfo.PHONE_NUMBER}"))
                    context.startActivity(intent)
                }) {
                    Icon(Icons.Rounded.Call, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("+${DeveloperInfo.PHONE_NUMBER}")
                }
            }
        },
        confirmButton = {
            Button(onClick = onDismiss) {
                Text("Tutup")
            }
        }
    )
}

fun formatRupiah(amount: Long): String {
    val format = NumberFormat.getCurrencyInstance(Locale("id", "ID"))
    format.maximumFractionDigits = 0
    return format.format(amount)
}
