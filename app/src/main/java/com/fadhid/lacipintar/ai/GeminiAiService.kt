package com.fadhid.lacipintar.ai

import android.graphics.Bitmap
import android.util.Base64
import com.fadhid.lacipintar.data.TransactionEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

class GeminiAiService {
    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    suspend fun parseTextCommand(
        apiKey: String,
        command: String,
        availableWallets: List<String>,
        defaultWallet: String
    ): Result<TransactionEntity> {
        val walletListStr = availableWallets.joinToString(", ")
        val prompt = """
            Ekstrak data transaksi keuangan dari kalimat bahasa Indonesia berikut menjadi JSON valid.
            Kalimat: "$command"
            Daftar dompet/rekening pengguna yang tersedia: [$walletListStr]
            Dompet default saat ini: "$defaultWallet"

            Aturan JSON:
            - "type": "INCOME" (jika pemasukan/gaji/uang saku/dikasih) atau "EXPENSE" (jika pengeluaran/beli/bayar).
            - "amount": angka bulat Rupiah tanpa titik/koma (contoh: 18000).
            - "category": pilih satu dari ["Makanan & Minuman", "Belanja Supermarket", "Transportasi", "Tagihan", "Tabungan", "Pemasukan", "Lainnya"].
            - "title": ringkasan singkat transaksi maksimal 4 kata.
            - "walletName": pilih nama dompet yang paling cocok dari daftar dompet pengguna jika disebutkan di kalimat (misal DANA, ShopeePay, SeaBank, ATM, Tunai). Jika tidak disebutkan, isi persis dengan "$defaultWallet".
        """.trimIndent()

        return callGemini(apiKey, prompt, null, defaultWallet)
    }

    suspend fun parseReceiptImage(
        apiKey: String,
        bitmap: Bitmap,
        defaultWallet: String
    ): Result<TransactionEntity> {
        val prompt = """
            Baca foto struk belanja ini dan ekstrak ke dalam JSON valid:
            - "type": "EXPENSE"
            - "amount": total akhir pembayaran (Grand Total) dalam angka bulat Rupiah tanpa titik/koma.
            - "category": "Belanja Supermarket"
            - "title": nama toko + 1-2 barang utama (contoh: "Indomaret - Susu & Roti").
            - "walletName": "$defaultWallet"
        """.trimIndent()

        return callGemini(apiKey, prompt, bitmap, defaultWallet)
    }

    private suspend fun callGemini(
        apiKey: String,
        prompt: String,
        bitmap: Bitmap?,
        defaultWallet: String
    ): Result<TransactionEntity> = withContext(Dispatchers.IO) {
        try {
            if (apiKey.isBlank()) {
                return@withContext Result.failure(Exception("API Key Gemini belum diisi di menu Pengaturan."))
            }

            val partsArray = JSONArray().apply {
                put(JSONObject().put("text", prompt))
                if (bitmap != null) {
                    val base64Image = bitmapToBase64(bitmap)
                    put(
                        JSONObject().put(
                            "inline_data",
                            JSONObject()
                                .put("mime_type", "image/jpeg")
                                .put("data", base64Image)
                        )
                    )
                }
            }

            val requestBodyJson = JSONObject()
                .put("contents", JSONArray().put(JSONObject().put("parts", partsArray)))
                .put(
                    "generationConfig",
                    JSONObject().put("responseMimeType", "application/json")
                )

            val url =
                "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=${apiKey.trim()}"
            val request = Request.Builder()
                .url(url)
                .post(requestBodyJson.toString().toRequestBody("application/json".toMediaType()))
                .build()

            client.newCall(request).execute().use { response ->
                val bodyStr = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    return@withContext Result.failure(Exception("Gagal terhubung ke AI (${response.code})"))
                }

                val root = JSONObject(bodyStr)
                val rawText = root.getJSONArray("candidates")
                    .getJSONObject(0)
                    .getJSONObject("content")
                    .getJSONArray("parts")
                    .getJSONObject(0)
                    .getString("text")

                val parsed = JSONObject(rawText)
                val detectedWallet = parsed.optString("walletName", defaultWallet).ifBlank { defaultWallet }
                val entity = TransactionEntity(
                    title = parsed.optString("title", "Transaksi AI"),
                    amount = parsed.optLong("amount", 0L),
                    type = parsed.optString("type", "EXPENSE"),
                    category = parsed.optString("category", "Lainnya"),
                    walletName = detectedWallet
                )

                if (entity.amount <= 0L) {
                    Result.failure(Exception("Nominal tidak terbaca jelas, coba ulangi."))
                } else {
                    Result.success(entity)
                }
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun bitmapToBase64(bitmap: Bitmap): String {
        val scaled = Bitmap.createScaledBitmap(
            bitmap,
            1024,
            (1024f * bitmap.height / bitmap.width).toInt().coerceAtLeast(1),
            true
        )
        val outputStream = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, 80, outputStream)
        return Base64.encodeToString(outputStream.toByteArray(), Base64.NO_WRAP)
    }
}
