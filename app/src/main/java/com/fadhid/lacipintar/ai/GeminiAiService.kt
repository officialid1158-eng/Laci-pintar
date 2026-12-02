package com.fadhid.lacipintar.ai

import android.graphics.Bitmap
import com.fadhid.lacipintar.data.TransactionEntity
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.roundToLong

class GeminiAiService {

    suspend fun parseTextCommand(
        apiKey: String,
        command: String,
        availableWallets: List<String>,
        defaultWallet: String
    ): Result<List<TransactionEntity>> = withContext(Dispatchers.Default) {
        try {
            val cleanCommand = command.trim()
            if (cleanCommand.isBlank()) {
                return@withContext Result.failure(Exception("Perintah transaksi tidak boleh kosong."))
            }

            val lower = cleanCommand.lowercase(Locale.ROOT)
            val amountResult = extractAmount(lower)
            if (amountResult.amount <= 0L) {
                return@withContext Result.failure(Exception("Nominal tidak terbaca jelas, contoh: pindah dana 50rb dari atm pribadi ke seabank"))
            }

            // Netralkan frasa umum "pindah dana" / "tarik dana" agar tidak bentrok dengan e-wallet DANA
            val normalizedLower = lower
                .replace("pindah dana", "pindah saldo")
                .replace("pemindahan dana", "pindah saldo")
                .replace("tarik dana", "tarik saldo")
                .replace("kirim dana", "kirim saldo")

            // Cek apakah ini perintah transfer / pindah saldo antar-dompet
            val transferKeywords = listOf("pindah", "transfer", "tf ", "geser")
            val isTransferIntent = transferKeywords.any { normalizedLower.contains(it) } &&
                (normalizedLower.contains(" ke ") || normalizedLower.contains(" dari "))

            if (isTransferIntent) {
                val (sourceWallet, targetWallet) = detectTransferWallets(normalizedLower, availableWallets, defaultWallet)
                if (targetWallet != null) {
                    if (sourceWallet.equals(targetWallet, ignoreCase = true)) {
                        return@withContext Result.failure(Exception("Dompet asal dan tujuan tidak boleh sama ($sourceWallet)."))
                    }
                    val outTx = TransactionEntity(
                        title = "Transfer ke $targetWallet",
                        amount = amountResult.amount,
                        type = "EXPENSE",
                        category = "Transfer",
                        walletName = sourceWallet
                    )
                    val inTx = TransactionEntity(
                        title = "Transfer dari $sourceWallet",
                        amount = amountResult.amount,
                        type = "INCOME",
                        category = "Transfer",
                        walletName = targetWallet
                    )
                    return@withContext Result.success(listOf(outTx, inTx))
                }
            }

            // Transaksi tunggal biasa (Pemasukan / Pengeluaran)
            val incomeKeywords = listOf(
                "terima", "diterima", "gaji", "uang saku", "saku",
                "dikasih", "masuk", "pemasukan", "bonus", "hadiah",
                "refund", "cashback", "dapat", "dapet"
            )
            val isIncome = incomeKeywords.any { normalizedLower.contains(it) }
            val type = if (isIncome) "INCOME" else "EXPENSE"

            val detectedWallet = matchWalletName(normalizedLower, availableWallets) ?: defaultWallet
            val category = detectCategory(normalizedLower, isIncome)
            val title = buildTitle(cleanCommand, amountResult.matchedToken, availableWallets)

            Result.success(
                listOf(
                    TransactionEntity(
                        title = title,
                        amount = amountResult.amount,
                        type = type,
                        category = category,
                        walletName = detectedWallet
                    )
                )
            )
        } catch (e: Exception) {
            Result.failure(Exception("Gagal memproses teks: ${e.message}"))
        }
    }

    suspend fun parseReceiptImage(
        apiKey: String,
        bitmap: Bitmap,
        defaultWallet: String
    ): Result<TransactionEntity> = withContext(Dispatchers.Default) {
        try {
            val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
            val image = InputImage.fromBitmap(bitmap, 0)
            val visionText = suspendCancellableCoroutine<String> { cont ->
                recognizer.process(image)
                    .addOnSuccessListener { result ->
                        if (cont.isActive) cont.resume(result.text)
                    }
                    .addOnFailureListener { e ->
                        if (cont.isActive) cont.resumeWithException(e)
                    }
            }

            if (visionText.isBlank()) {
                return@withContext Result.failure(Exception("Teks pada struk tidak terbaca. Pastikan foto jelas dan terang."))
            }

            val lines = visionText.lines().map { it.trim() }.filter { it.isNotBlank() }
            val totalAmount = extractReceiptTotal(lines)

            if (totalAmount <= 0L) {
                return@withContext Result.failure(Exception("Total belanja pada struk tidak ditemukan."))
            }

            val storeName = detectStoreName(lines)
            val title = if (storeName.isNotBlank()) "$storeName - Belanja" else "Scan Struk Belanja"

            Result.success(
                TransactionEntity(
                    title = title,
                    amount = totalAmount,
                    type = "EXPENSE",
                    category = "Belanja Supermarket",
                    walletName = defaultWallet
                )
            )
        } catch (e: Exception) {
            Result.failure(Exception("Gagal memindai struk: ${e.message}"))
        }
    }

    private fun detectTransferWallets(
        normalizedLower: String,
        availableWallets: List<String>,
        defaultWallet: String
    ): Pair<String, String?> {
        val afterKe = normalizedLower.substringAfter(" ke ", "")
        val targetWallet = if (afterKe.isNotBlank()) matchWalletName(afterKe, availableWallets) else null

        val afterDari = normalizedLower.substringAfter(" dari ", "")
        val sourceSegment = if (afterDari.isNotBlank()) afterDari.substringBefore(" ke ") else normalizedLower.substringBefore(" ke ")
        val sourceWallet = matchWalletName(sourceSegment, availableWallets) ?: defaultWallet

        return Pair(sourceWallet, targetWallet)
    }

    private fun matchWalletName(segment: String, availableWallets: List<String>): String? {
        val sortedWallets = availableWallets.sortedByDescending { it.length }
        for (wallet in sortedWallets) {
            if (segment.contains(wallet.lowercase(Locale.ROOT))) return wallet
        }
        if (segment.contains("tunai") || segment.contains("cash")) {
            sortedWallets.firstOrNull { it.lowercase(Locale.ROOT).contains("tunai") }?.let { return it }
        }
        if (segment.contains("atm") || segment.contains("bank") || segment.contains("debit")) {
            sortedWallets.firstOrNull { it.lowercase(Locale.ROOT).contains("atm") }?.let { return it }
        }
        return null
    }

    private data class AmountMatch(val amount: Long, val matchedToken: String)

    private fun extractAmount(text: String): AmountMatch {
        val unitRegex = Regex("""(?:rp\.?\s*)?(\d+(?:[.,]\d+)?)\s*(jt|juta|rb|ribu|k)\b""")
        val unitMatch = unitRegex.find(text)
        if (unitMatch != null) {
            val numRaw = unitMatch.groupValues[1].replace(',', '.')
            val unit = unitMatch.groupValues[2]
            val number = numRaw.toDoubleOrNull() ?: 0.0
            val multiplier = when (unit) {
                "jt", "juta" -> 1_000_000.0
                "rb", "ribu", "k" -> 1_000.0
                else -> 1.0
            }
            return AmountMatch((number * multiplier).roundToLong(), unitMatch.value)
        }

        val plainRegex = Regex("""(?:rp\.?\s*)?(\d{1,3}(?:[.,]\d{3})+|\d{3,})""")
        val plainMatch = plainRegex.find(text)
        if (plainMatch != null) {
            val digitsOnly = plainMatch.groupValues[1].replace(".", "").replace(",", "")
            val value = digitsOnly.toLongOrNull() ?: 0L
            return AmountMatch(value, plainMatch.value)
        }

        return AmountMatch(0L, "")
    }

    private fun detectCategory(lowerText: String, isIncome: Boolean): String {
        if (listOf("tabung", "nabung", "tabungan", "emas", "investasi").any { lowerText.contains(it) }) {
            return "Tabungan"
        }
        if (isIncome) return "Pemasukan"

        val foodKeywords = listOf(
            "mie", "mi ", "makan", "bakso", "soto", "nasi", "ayam", "kopi",
            "es ", "teh", "minum", "jajan", "snack", "roti", "geprek", "pecel",
            "sate", "warteg", "kantin", "cafe", "boba", "matcha", "sarapan", "gorengan"
        )
        if (foodKeywords.any { lowerText.contains(it) }) return "Makanan & Minuman"

        val transportKeywords = listOf(
            "bensin", "pertalite", "pertamax", "parkir", "ojek", "gojek",
            "grab", "maxim", "bus", "bis", "kereta", "tol", "servis", "oli", "ongkir"
        )
        if (transportKeywords.any { lowerText.contains(it) }) return "Transportasi"

        val martKeywords = listOf(
            "indomaret", "alfamart", "alfamidi", "supermarket", "minimarket",
            "sabun", "shampo", "odol", "tisu", "detergen", "sembako", "beras", "galon", "belanja"
        )
        if (martKeywords.any { lowerText.contains(it) }) return "Belanja Supermarket"

        val billKeywords = listOf(
            "pulsa", "kuota", "paket data", "listrik", "token", "pln",
            "pdam", "wifi", "internet", "cicilan", "tagihan", "kos", "spp", "ukt"
        )
        if (billKeywords.any { lowerText.contains(it) }) return "Tagihan"

        return "Lainnya"
    }

    private fun buildTitle(
        originalCommand: String,
        amountToken: String,
        availableWallets: List<String>
    ): String {
        var cleaned = originalCommand
        if (amountToken.isNotBlank()) {
            cleaned = cleaned.replace(amountToken, "", ignoreCase = true)
        }

        val walletNames = availableWallets + listOf("tunai", "cash", "atm", "seabank", "dana", "shopeepay")
        for (w in walletNames) {
            cleaned = cleaned.replace(
                Regex("""\b(?:pakai|pake|via|dari|ke|di|lewat|menggunakan)?\s*${Regex.escape(w)}\b""", RegexOption.IGNORE_CASE),
                ""
            )
        }

        val words = cleaned
            .replace(Regex("""[^\p{L}\p{N}\s-]"""), " ")
            .trim()
            .split(Regex("""\s+"""))
            .filter { it.isNotBlank() }
            .take(4)

        if (words.isEmpty()) return "Transaksi"

        val joined = words.joinToString(" ")
        return joined.replaceFirstChar {
            if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString()
        }
    }

    private fun extractReceiptTotal(lines: List<String>): Long {
        val priorityKeywords = listOf("grand total", "total bayar", "total belanja", "total")
        val ignoreKeywords = listOf("subtotal", "sub total", "tunai", "kembali", "kembalian", "cash", "ppn", "diskon")

        for (keyword in priorityKeywords) {
            for (i in lines.indices) {
                val lineLower = lines[i].lowercase(Locale.ROOT)
                if (lineLower.contains(keyword) && ignoreKeywords.none { lineLower.contains(it) }) {
                    val amountOnLine = extractLargestNumberInLine(lines[i])
                    if (amountOnLine >= 100L) return amountOnLine

                    if (i + 1 < lines.size) {
                        val amountNextLine = extractLargestNumberInLine(lines[i + 1])
                        if (amountNextLine >= 100L) return amountNextLine
                    }
                }
            }
        }

        return lines.mapNotNull { line ->
            val lower = line.lowercase(Locale.ROOT)
            if (ignoreKeywords.any { lower.contains(it) }) null
            else extractLargestNumberInLine(line).takeIf { it in 100L..100_000_000L }
        }.maxOrNull() ?: 0L
    }

    private fun extractLargestNumberInLine(line: String): Long {
        val regex = Regex("""\d{1,3}(?:[.,]\d{3})+|\d{3,}""")
        return regex.findAll(line)
            .mapNotNull { it.value.replace(".", "").replace(",", "").toLongOrNull() }
            .maxOrNull() ?: 0L
    }

    private fun detectStoreName(lines: List<String>): String {
        val knownStores = listOf("Indomaret", "Alfamart", "Alfamidi", "Superindo", "Hypermart", "Lawson", "FamilyMart")
        for (line in lines.take(6)) {
            knownStores.firstOrNull { line.contains(it, ignoreCase = true) }?.let { return it }
        }
        val firstLine = lines.firstOrNull { it.any { ch -> ch.isLetter() } } ?: return ""
        return firstLine.take(20).trim()
    }
}
