package com.example.simpleBudget

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Analytics
import androidx.compose.material.icons.filled.CurrencyExchange
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.ReceiptLong
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.UUID
import kotlin.math.max

// ---------------- MODELS ----------------

data class ExpenseEntry(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val totalAmount: Double,
    val currency: String,
    val category: String,
    val country: String,
    val startDate: LocalDate,
    val endDate: LocalDate
) {
    val dayCount: Int
        get() = max(1, (ChronoUnit.DAYS.between(startDate, endDate) + 1).toInt())

    val dailyAmount: Double
        get() = totalAmount / dayCount
}

data class AnalyticsSummary(
    val last30DaysDailyAvg: Double,
    val allTimeDailyAvg: Double,
    val totalInMainCurrency: Double,
    val byMonth: Map<YearMonth, Double>,
    val byCountry: Map<String, Double>,
    val byCategory: Map<String, Double>
)

// ---------------- PUBLIC RATE API ----------------

object ExchangeRateApi {
    suspend fun fetchRates(baseCurrency: String): Result<Map<String, Double>> =
        withContext(Dispatchers.IO) {
            try {
                val code = baseCurrency.trim().uppercase(Locale.ROOT)
                val url = URL("https://open.er-api.com/v6/latest/$code")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 8000
                    readTimeout = 8000
                }
                conn.inputStream.bufferedReader().use { reader ->
                    val json = JSONObject(reader.readText())
                    if (json.optString("result") != "success") {
                        return@withContext Result.failure(Exception("API returned non-success status"))
                    }
                    val ratesObj = json.getJSONObject("rates")
                    val map = mutableMapOf<String, Double>()
                    val keys = ratesObj.keys()
                    while (keys.hasNext()) {
                        val key = keys.next().uppercase(Locale.ROOT)
                        val valRate = ratesObj.optDouble(key, Double.NaN)
                        if (!valRate.isNaN() && valRate > 0.0) {
                            map[key] = valRate
                        }
                    }
                    map[code] = 1.0
                    Result.success(map)
                }
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
}

// ---------------- IN-MEMORY ENGINE ----------------

class InMemoryBudgetState {
    var mainCurrency: String by mutableStateOf("USD")
    val currencyRatesToMain: SnapshotStateMap<String, Double> = mutableStateMapOf("USD" to 1.0)
    var isSyncingRates: Boolean by mutableStateOf(false)
    var lastRateStatus: String by mutableStateOf("Not synced yet")

    val categories: SnapshotStateList<String> =
        mutableStateListOf("Food", "Transport", "Lodging", "Gear", "Activities", "Misc")
    val countries: SnapshotStateList<String> = mutableStateListOf()
    var lastUsedCountry: String by mutableStateOf("")

    val expenses: SnapshotStateList<ExpenseEntry> = mutableStateListOf()

    fun availableCurrencies(extra: List<String> = emptyList()): List<String> {
        return (currencyRatesToMain.keys + mainCurrency + expenses.map { it.currency } + extra)
            .map { it.trim().uppercase(Locale.ROOT) }
            .filter { it.isNotEmpty() }
            .distinct()
            .sorted()
    }

    fun applyFetchedRates(base: String, rates: Map<String, Double>) {
        val cleanBase = base.trim().uppercase(Locale.ROOT).ifEmpty { "USD" }
        mainCurrency = cleanBase
        currencyRatesToMain.clear()
        currencyRatesToMain.putAll(rates)
        currencyRatesToMain[cleanBase] = 1.0
        lastRateStatus = "Synced ${currencyRatesToMain.size} currencies ($cleanBase)"
    }

    fun toMainCurrency(amount: Double, fromCurrency: String): Double {
        val code = fromCurrency.trim().uppercase(Locale.ROOT)
        if (code == mainCurrency) return amount
        val rate = currencyRatesToMain[code] ?: return amount
        return if (rate == 0.0) amount else amount / rate
    }

    fun addExpense(
        name: String,
        totalAmount: Double,
        currency: String,
        category: String,
        country: String,
        startDate: LocalDate,
        endDate: LocalDate
    ) {
        val cleanCategory = category.trim().ifEmpty { "Misc" }
        if (cleanCategory !in categories) categories.add(cleanCategory)

        val cleanCountry = country.trim().ifEmpty { "General" }
        if (cleanCountry !in countries) countries.add(cleanCountry)

        val cleanCurr = currency.trim().uppercase(Locale.ROOT).ifEmpty { mainCurrency }
        if (cleanCurr !in currencyRatesToMain) currencyRatesToMain[cleanCurr] = 1.0

        val actualEnd = if (endDate.isBefore(startDate)) startDate else endDate
        expenses.add(
            0,
            ExpenseEntry(
                name = name.trim().ifEmpty { "Expense" },
                totalAmount = totalAmount,
                currency = cleanCurr,
                category = cleanCategory,
                country = cleanCountry,
                startDate = startDate,
                endDate = actualEnd
            )
        )
        lastUsedCountry = cleanCountry
    }

    fun deleteExpense(id: String) {
        expenses.removeAll { it.id == id }
    }

    fun computeAnalytics(today: LocalDate = LocalDate.now()): AnalyticsSummary {
        if (expenses.isEmpty()) {
            return AnalyticsSummary(0.0, 0.0, 0.0, emptyMap(), emptyMap(), emptyMap())
        }

        val minStart = expenses.minOf { it.startDate }
        val maxEnd = maxOf(today, expenses.maxOf { it.endDate })
        val allDaysCount = max(1L, ChronoUnit.DAYS.between(minStart, maxEnd) + 1)

        val last30Start = today.minusDays(29)

        var totalMain = 0.0
        var last30TotalMain = 0.0
        val monthMap = sortedMapOf<YearMonth, Double>()
        val countryMap = mutableMapOf<String, Double>()
        val categoryMap = mutableMapOf<String, Double>()

        for (entry in expenses) {
            val dailyMain = toMainCurrency(entry.dailyAmount, entry.currency)
            val entryMainTotal = toMainCurrency(entry.totalAmount, entry.currency)
            totalMain += entryMainTotal

            countryMap[entry.country] = (countryMap[entry.country] ?: 0.0) + entryMainTotal
            categoryMap[entry.category] = (categoryMap[entry.category] ?: 0.0) + entryMainTotal

            var cursor = entry.startDate
            while (!cursor.isAfter(entry.endDate)) {
                val ym = YearMonth.from(cursor)
                monthMap[ym] = (monthMap[ym] ?: 0.0) + dailyMain
                if (!cursor.isBefore(last30Start) && !cursor.isAfter(today)) {
                    last30TotalMain += dailyMain
                }
                cursor = cursor.plusDays(1)
            }
        }

        return AnalyticsSummary(
            last30DaysDailyAvg = last30TotalMain / 30.0,
            allTimeDailyAvg = totalMain / allDaysCount,
            totalInMainCurrency = totalMain,
            byMonth = monthMap.toSortedMap(reverseOrder()),
            byCountry = countryMap.toList().sortedByDescending { it.second }.toMap(),
            byCategory = categoryMap.toList().sortedByDescending { it.second }.toMap()
        )
    }
}

// ---------------- CSV & JPG EXPORT/IMPORT ----------------

object BudgetIo {
    private val fmt = DateTimeFormatter.ISO_LOCAL_DATE

    fun exportExpensesCsv(context: Context, uri: Uri, state: InMemoryBudgetState): Boolean {
        return try {
            context.contentResolver.openOutputStream(uri)?.use { out ->
                OutputStreamWriter(out).use { writer ->
                    writer.appendLine("id,name,total_amount,currency,main_currency_amount,category,country,start_date,end_date,days")
                    for (e in state.expenses) {
                        val mainAmt = state.toMainCurrency(e.totalAmount, e.currency)
                        writer.appendLine(
                            listOf(
                                escapeCsv(e.id),
                                escapeCsv(e.name),
                                e.totalAmount.toString(),
                                escapeCsv(e.currency),
                                String.format(Locale.US, "%.2f", mainAmt),
                                escapeCsv(e.category),
                                escapeCsv(e.country),
                                e.startDate.format(fmt),
                                e.endDate.format(fmt),
                                e.dayCount.toString()
                            ).joinToString(",")
                        )
                    }
                }
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    fun exportAnalyticsCsv(context: Context, uri: Uri, mainCurrency: String, summary: AnalyticsSummary): Boolean {
        return try {
            context.contentResolver.openOutputStream(uri)?.use { out ->
                OutputStreamWriter(out).use { writer ->
                    writer.appendLine("metric,key,value_$mainCurrency")
                    writer.appendLine("summary,total_spent,${String.format(Locale.US, "%.2f", summary.totalInMainCurrency)}")
                    writer.appendLine("summary,30d_daily_avg,${String.format(Locale.US, "%.2f", summary.last30DaysDailyAvg)}")
                    writer.appendLine("summary,all_time_daily_avg,${String.format(Locale.US, "%.2f", summary.allTimeDailyAvg)}")
                    summary.byMonth.forEach { (ym, v) ->
                        writer.appendLine("by_month,$ym,${String.format(Locale.US, "%.2f", v)}")
                    }
                    summary.byCountry.forEach { (c, v) ->
                        writer.appendLine("by_country,${escapeCsv(c)},${String.format(Locale.US, "%.2f", v)}")
                    }
                    summary.byCategory.forEach { (cat, v) ->
                        writer.appendLine("by_category,${escapeCsv(cat)},${String.format(Locale.US, "%.2f", v)}")
                    }
                }
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    fun importExpensesCsv(context: Context, uri: Uri, state: InMemoryBudgetState): Int {
        var imported = 0
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                BufferedReader(InputStreamReader(input)).use { reader ->
                    var line = reader.readLine() ?: return 0
                    val lower = line.lowercase(Locale.ROOT)
                    val isHeader = lower.startsWith("id,") || lower.startsWith("name,")
                    if (!isHeader) {
                        if (parseCsvRow(line, state) != null) imported++
                    }
                    while (true) {
                        line = reader.readLine() ?: break
                        if (line.isBlank()) continue
                        if (parseCsvRow(line, state) != null) imported++
                    }
                }
            }
        } catch (_: Exception) {
        }
        return imported
    }

    private fun parseCsvRow(line: String, state: InMemoryBudgetState): ExpenseEntry? {
        val cols = splitCsvLine(line)
        return try {
            if (cols.size >= 9) {
                val name = cols[1]
                val amt = cols[2].toDouble()
                val curr = cols[3].ifBlank { state.mainCurrency }
                val cat = cols[5].ifBlank { "Misc" }
                val country = cols[6].ifBlank { state.lastUsedCountry.ifBlank { "General" } }
                val start = LocalDate.parse(cols[7], fmt)
                val end = LocalDate.parse(cols[8], fmt)
                state.addExpense(name, amt, curr, cat, country, start, end)
                state.expenses.first()
            } else if (cols.size >= 6) {
                val name = cols[0]
                val amt = cols[1].toDouble()
                val curr = cols[2].ifBlank { state.mainCurrency }
                val cat = cols[3].ifBlank { "Misc" }
                val country = cols[4].ifBlank { state.lastUsedCountry.ifBlank { "General" } }
                val start = LocalDate.parse(cols[5], fmt)
                val end = if (cols.size >= 7 && cols[6].isNotBlank()) LocalDate.parse(cols[6], fmt) else start
                state.addExpense(name, amt, curr, cat, country, start, end)
                state.expenses.first()
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    fun exportVisualReportJpg(
        context: Context,
        mainCurrency: String,
        summary: AnalyticsSummary
    ): Uri? {
        val width = 1080
        val height = 1360
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(AndroidColor.parseColor("#F8FAFC"))

        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = AndroidColor.parseColor("#0F172A")
            textSize = 42f
            isFakeBoldText = true
        }
        val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = AndroidColor.parseColor("#475569")
            textSize = 26f
        }
        val sectionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = AndroidColor.parseColor("#0F172A")
            textSize = 32f
            isFakeBoldText = true
        }
        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = AndroidColor.parseColor("#1E293B")
            textSize = 25f
        }
        val barBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = AndroidColor.parseColor("#E2E8F0")
        }
        val barFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = AndroidColor.parseColor("#2563EB")
        }

        var y = 78f
        canvas.drawText("Budget Report ($mainCurrency)", 60f, y, titlePaint)
        y += 44f
        canvas.drawText(
            "Total: ${fmtAmt(summary.totalInMainCurrency)} $mainCurrency | 30D: ${fmtAmt(summary.last30DaysDailyAvg)}/d | All-Time: ${fmtAmt(summary.allTimeDailyAvg)}/d",
            60f,
            y,
            subPaint
        )

        fun drawBarSection(sectionTitle: String, entries: List<Pair<String, Double>>) {
            y += 62f
            canvas.drawText(sectionTitle, 60f, y, sectionPaint)
            y += 22f
            if (entries.isEmpty()) {
                y += 38f
                canvas.drawText("No entries", 60f, y, labelPaint)
                return
            }
            val maxVal = max(1.0, entries.maxOf { it.second })
            entries.take(5).forEach { (k, v) ->
                y += 42f
                canvas.drawText("$k: ${fmtAmt(v)} $mainCurrency", 60f, y, labelPaint)
                y += 12f
                canvas.drawRect(60f, y, width - 60f, y + 20f, barBgPaint)
                val barWidth = ((width - 120f) * (v / maxVal)).toFloat().coerceIn(8f, width - 120f)
                canvas.drawRect(60f, y, 60f + barWidth, y + 20f, barFillPaint)
            }
        }

        drawBarSection("By Category", summary.byCategory.entries.map { it.key to it.value })
        drawBarSection("By Country", summary.byCountry.entries.map { it.key to it.value })
        drawBarSection("By Month", summary.byMonth.entries.map { it.key.toString() to it.value })

        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "budget_report_${Sys
