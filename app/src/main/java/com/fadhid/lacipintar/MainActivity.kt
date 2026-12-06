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
            notificationPermission
