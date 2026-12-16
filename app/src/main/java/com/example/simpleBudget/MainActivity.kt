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

object ExchangeRateApi {
    suspend fun fetchRates(baseCurrency: String): Result<Map<String, Double>> =
        withContext(Dispatchers.IO) {
            try {
                val code = baseCurrency.trim().uppercase(Locale.ROOT)
                val url = URL("https://open.er-api.com/v6/latest/" + code)
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 8000
                    readTimeout = 8000
                }
                conn.inputStream.bufferedReader().use { reader ->
                    val json = JSONObject(reader.readText())
                    if (json.optString("result") != "success") {
                        return@withContext Result.failure(Exception("API error"))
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
        lastRateStatus = "Synced " + currencyRatesToMain.size + " currencies (" + cleanBase + ")"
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

object BudgetIo {
    private val isoDateFormatter: DateTimeFormatter = DateTimeFormatter.ISO_LOCAL_DATE

    private fun twoDecimals(value: Double): String {
        return String.format(Locale.US, "%.2f", value)
    }

    private fun cleanCsvCell(raw: String): String {
        return raw.replace(",", " ").replace("\n", " ").replace("\r", " ").trim()
    }

    fun exportExpensesCsv(context: Context, uri: Uri, state: InMemoryBudgetState): Boolean {
        return try {
            context.contentResolver.openOutputStream(uri)?.use { out ->
                OutputStreamWriter(out).use { writer ->
                    writer.appendLine("id,name,total_amount,currency,main_currency_amount,category,country,start_date,end_date,days")
                    for (entry in state.expenses) {
                        val mainAmt = state.toMainCurrency(entry.totalAmount, entry.currency)
                        val row = listOf(
                            cleanCsvCell(entry.id),
                            cleanCsvCell(entry.name),
                            twoDecimals(entry.totalAmount),
                            cleanCsvCell(entry.currency),
                            twoDecimals(mainAmt),
                            cleanCsvCell(entry.category),
                            cleanCsvCell(entry.country),
                            entry.startDate.format(isoDateFormatter),
                            entry.endDate.format(isoDateFormatter),
                            entry.dayCount.toString()
                        ).joinToString(",")
                        writer.appendLine(row)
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
                    writer.appendLine("metric,key,value_" + cleanCsvCell(mainCurrency))
                    writer.appendLine("summary,total_spent," + twoDecimals(summary.totalInMainCurrency))
                    writer.appendLine("summary,30d_daily_avg," + twoDecimals(summary.last30DaysDailyAvg))
                    writer.appendLine("summary,all_time_daily_avg," + twoDecimals(summary.allTimeDailyAvg))
                    for (monthEntry in summary.byMonth.entries) {
                        writer.appendLine("by_month," + monthEntry.key.toString() + "," + twoDecimals(monthEntry.value))
                    }
                    for (countryEntry in summary.byCountry.entries) {
                        writer.appendLine("by_country," + cleanCsvCell(countryEntry.key) + "," + twoDecimals(countryEntry.value))
                    }
                    for (catEntry in summary.byCategory.entries) {
                        writer.appendLine("by_category," + cleanCsvCell(catEntry.key) + "," + twoDecimals(catEntry.value))
                    }
                }
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    fun importExpensesCsv(context: Context, uri: Uri, state: InMemoryBudgetState): Int {
        var importedCount = 0
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                BufferedReader(InputStreamReader(input)).use { reader ->
                    val currentLine = reader.readLine() ?: return 0
                    val lowered = currentLine.lowercase(Locale.ROOT)
                    val looksLikeHeader = lowered.startsWith("id,") || lowered.startsWith("name,")
                    if (!looksLikeHeader) {
                        if (parseAndAddRow(currentLine, state)) {
                            importedCount++
                        }
                    }
                    while (true) {
                        val nextLine = reader.readLine() ?: break
                        if (nextLine.isBlank()) continue
                        if (parseAndAddRow(nextLine, state)) {
                            importedCount++
                        }
                    }
                }
            }
        } catch (_: Exception) {
        }
        return importedCount
    }

    private fun parseAndAddRow(line: String, state: InMemoryBudgetState): Boolean {
        val parts = line.split(",").map { it.trim().trim { ch -> ch == 34.toChar() } }
        return try {
            if (parts.size >= 9) {
                val name = parts[1]
                val amt = parts[2].toDouble()
                val curr = parts[3].ifBlank { state.mainCurrency }
                val cat = parts[5].ifBlank { "Misc" }
                val country = parts[6].ifBlank { state.lastUsedCountry.ifBlank { "General" } }
                val start = LocalDate.parse(parts[7], isoDateFormatter)
                val end = LocalDate.parse(parts[8], isoDateFormatter)
                state.addExpense(name, amt, curr, cat, country, start, end)
                true
            } else if (parts.size >= 6) {
                val name = parts[0]
                val amt = parts[1].toDouble()
                val curr = parts[2].ifBlank { state.mainCurrency }
                val cat = parts[3].ifBlank { "Misc" }
                val country = parts[4].ifBlank { state.lastUsedCountry.ifBlank { "General" } }
                val start = LocalDate.parse(parts[5], isoDateFormatter)
                val end = if (parts.size >= 7 && parts[6].isNotBlank()) {
                    LocalDate.parse(parts[6], isoDateFormatter)
                } else {
                    start
                }
                state.addExpense(name, amt, curr, cat, country, start, end)
                true
            } else {
                false
            }
        } catch (_: Exception) {
            false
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
            textSize = 25f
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
        canvas.drawText("Budget Report (" + mainCurrency + ")", 60f, y, titlePaint)
        y += 44f
        val headerStats = "Total: " + twoDecimals(summary.totalInMainCurrency) + " " + mainCurrency +
            " | 30D: " + twoDecimals(summary.last30DaysDailyAvg) + "/d" +
            " | All-Time: " + twoDecimals(summary.allTimeDailyAvg) + "/d"
        canvas.drawText(headerStats, 60f, y, subPaint)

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
            for (pair in entries.take(5)) {
                y += 42f
                canvas.drawText(pair.first + ": " + twoDecimals(pair.second) + " " + mainCurrency, 60f, y, labelPaint)
                y += 12f
                canvas.drawRect(60f, y, width - 60f, y + 20f, barBgPaint)
                val barWidth = ((width - 120f) * (pair.second / maxVal)).toFloat().coerceIn(8f, width - 120f)
                canvas.drawRect(60f, y, 60f + barWidth, y + 20f, barFillPaint)
            }
        }

        drawBarSection("By Category", summary.byCategory.entries.map { it.key to it.value })
        drawBarSection("By Country", summary.byCountry.entries.map { it.key to it.value })
        drawBarSection("By Month", summary.byMonth.entries.map { it.key.toString() to it.value })

        val fileName = "budget_report_" + System.currentTimeMillis().toString() + ".jpg"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/SimpleBudget")
            }
        }

        val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        context.contentResolver.openOutputStream(uri)?.use { out ->
            bmp.compress(Bitmap.CompressFormat.JPEG, 92, out)
        }
        bmp.recycle()
        return uri
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                BudgetApp()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BudgetApp() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state = remember { InMemoryBudgetState() }
    var selectedTab by remember { mutableIntStateOf(0) }
    var showAddDialog by remember { mutableStateOf(false) }
    var showSettingsDialog by remember { mutableStateOf(false) }

    var searchQuery by remember { mutableStateOf("") }
    var selectedCategoryFilter by remember { mutableStateOf("All") }
    var selectedCountryFilter by remember { mutableStateOf("All") }
    var minAmountFilter by remember { mutableStateOf("") }

    suspend fun syncRates(targetMain: String = state.mainCurrency, showToast: Boolean = true) {
        val cleanMain = targetMain.trim().uppercase(Locale.ROOT).ifEmpty { "USD" }
        state.isSyncingRates = true
        ExchangeRateApi.fetchRates(cleanMain)
            .onSuccess { rates ->
                state.applyFetchedRates(cleanMain, rates)
                if (showToast) {
                    Toast.makeText(context, "Synced rates for " + cleanMain, Toast.LENGTH_SHORT).show()
                }
            }
            .onFailure {
                state.mainCurrency = cleanMain
                state.currencyRatesToMain.putIfAbsent(cleanMain, 1.0)
                state.lastRateStatus = "Offline / cached rates"
                if (showToast) {
                    Toast.makeText(context, "Using cached rates", Toast.LENGTH_SHORT).show()
                }
            }
        state.isSyncingRates = false
    }

    LaunchedEffect(Unit) {
        syncRates(state.mainCurrency, showToast = false)
    }

    val importCsvLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            val count = BudgetIo.importExpensesCsv(context, uri, state)
            Toast.makeText(context, "Imported " + count + " expenses", Toast.LENGTH_SHORT).show()
        }
    }

    var pendingExportType by remember { mutableStateOf("expenses") }
    val summary = remember(
        state.expenses.size,
        state.mainCurrency,
        state.currencyRatesToMain.size
    ) {
        state.computeAnalytics()
    }

    val exportCsvLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri != null) {
            val ok = if (pendingExportType == "analytics") {
                BudgetIo.exportAnalyticsCsv(context, uri, state.mainCurrency, summary)
            } else {
                BudgetIo.exportExpensesCsv(context, uri, state)
            }
            Toast.makeText(context, if (ok) "Exported CSV" else "CSV export failed", Toast.LENGTH_SHORT).show()
        }
    }

    val filteredExpenses = remember(
        state.expenses.toList(),
        searchQuery,
        selectedCategoryFilter,
        selectedCountryFilter,
        minAmountFilter,
        state.mainCurrency,
        state.currencyRatesToMain.size
    ) {
        val minAmt = minAmountFilter.toDoubleOrNull()
        state.expenses.filter { item ->
            val matchesText = searchQuery.isBlank() ||
                item.name.contains(searchQuery, ignoreCase = true) ||
                item.category.contains(searchQuery, ignoreCase = true) ||
                item.country.contains(searchQuery, ignoreCase = true)
            val matchesCat = selectedCategoryFilter == "All" || item.category == selectedCategoryFilter
            val matchesCountry = selectedCountryFilter == "All" || item.country == selectedCountryFilter
            val itemMainAmt = state.toMainCurrency(item.totalAmount, item.currency)
            val matchesAmt = minAmt == null || itemMainAmt >= minAmt
            matchesText && matchesCat && matchesCountry && matchesAmt
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Budget (" + state.mainCurrency + ")") },
                actions = {
                    IconButton(
                        onClick = { scope.launch { syncRates(state.mainCurrency) } },
                        enabled = !state.isSyncingRates
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = "Sync Exchange Rates")
                    }
                    IconButton(onClick = { importCsvLauncher.launch("text/*") }) {
                        Icon(Icons.Default.FileUpload, contentDescription = "Import CSV")
                    }
                    IconButton(onClick = {
                        pendingExportType = "expenses"
                        exportCsvLauncher.launch("expenses_" + LocalDate.now().toString() + ".csv")
                    }) {
                        Icon(Icons.Default.FileDownload, contentDescription = "Export Expenses CSV")
                    }
                    IconButton(onClick = { showSettingsDialog = true }) {
                        Icon(Icons.Default.CurrencyExchange, contentDescription = "Main Currency")
                    }
                }
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = { showAddDialog = true }) {
                Icon(Icons.Default.Add, contentDescription = "Add Expense")
            }
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Icon(Icons.Default.ReceiptLong, contentDescription = null) },
                    label = { Text("Expenses") }
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = { Icon(Icons.Default.Analytics, contentDescription = null) },
                    label = { Text("Analytics") }
                )
            }
        }
    ) { padding ->
        if (selectedTab == 0) {
            ExpensesScreen(
                modifier = Modifier.padding(padding),
                state = state,
                expenses = filteredExpenses,
                searchQuery = searchQuery,
                onSearchChange = { searchQuery = it },
                selectedCategory = selectedCategoryFilter,
                onCategoryChange = { selectedCategoryFilter = it },
                selectedCountry = selectedCountryFilter,
                onCountryChange = { selectedCountryFilter = it },
                minAmountFilter = minAmountFilter,
                onMinAmountChange = { minAmountFilter = it },
                onDelete = { state.deleteExpense(it) }
            )
        } else {
            AnalyticsScreen(
                modifier = Modifier.padding(padding),
                mainCurrency = state.mainCurrency,
                summary = summary,
                onExportReportCsv = {
                    pendingExportType = "analytics"
                    exportCsvLauncher.launch("report_" + LocalDate.now().toString() + ".csv")
                },
                onExportReportJpg = {
                    val uri = BudgetIo.exportVisualReportJpg(context, state.mainCurrency, summary)
                    Toast.makeText(
                        context,
                        if (uri != null) "Saved JPG to Pictures/SimpleBudget" else "JPG export failed",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            )
        }
    }

    if (showAddDialog) {
        AddExpenseDialog(
            state = state,
            onDismiss = { showAddDialog = false },
            onSave = { name, amt, curr, cat, country, start, end ->
                state.addExpense(name, amt, curr, cat, country, start, end)
                showAddDialog = false
            }
        )
    }

    if (showSettingsDialog) {
        CurrencySettingsDialog(
            state = state,
            onDismiss = { showSettingsDialog = false },
            onApplyMainCurrency = { newMain ->
                scope.launch { syncRates(newMain) }
                showSettingsDialog = false
            }
        )
    }
}

@Composable
fun ExpensesScreen(
    modifier: Modifier,
    state: InMemoryBudgetState,
    expenses: List<ExpenseEntry>,
    searchQuery: String,
    onSearchChange: (String) -> Unit,
    selectedCategory: String,
    onCategoryChange: (String) -> Unit,
    selectedCountry: String,
    onCountryChange: (String) -> Unit,
    minAmountFilter: String,
    onMinAmountChange: (String) -> Unit,
    onDelete: (String) -> Unit
) {
    Column(modifier = modifier.fillMaxSize().padding(12.dp)) {
        Text(state.lastRateStatus, style = MaterialTheme.typography.labelSmall)
        Spacer(Modifier.height(4.dp))
        OutlinedTextField(
            value = searchQuery,
            onValueChange = onSearchChange,
            label = { Text("Search name, category, or country") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = minAmountFilter,
            onValueChange = onMinAmountChange,
            label = { Text("Min expense (" + state.mainCurrency + ")") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(8.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val catOptions = listOf("All") + state.categories
            items(catOptions) { cat ->
                FilterChip(
                    selected = selectedCategory == cat,
                    onClick = { onCategoryChange(cat) },
                    label = { Text(cat) }
                )
            }
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val countryOptions = listOf("All") + state.countries
            items(countryOptions) { c ->
                FilterChip(
                    selected = selectedCountry == c,
                    onClick = { onCountryChange(c) },
                    label = { Text(c) }
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        if (expenses.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("No matching expenses. Tap + to add one.")
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(expenses, key = { it.id }) { item ->
                    val inMain = state.toMainCurrency(item.totalAmount, item.currency)
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier.padding(12.dp).fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(item.name, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(item.category + " • " + item.country, style = MaterialTheme.typography.bodySmall)
                                val spanText = if (item.dayCount > 1) {
                                    item.startDate.toString() + " to " + item.endDate.toString() +
                                        " (" + item.dayCount + "d @ " + fmtDisplay(item.dailyAmount) + " " + item.currency + "/d)"
                                } else {
                                    item.startDate.toString() + " (1d)"
                                }
                                Text(spanText, style = MaterialTheme.typography.bodySmall)
                            }
                            Column(horizontalAlignment = Alignment.End) {
                                Text(fmtDisplay(item.totalAmount) + " " + item.currency, fontWeight = FontWeight.SemiBold)
                                if (item.currency != state.mainCurrency) {
                                    Text("~ " + fmtDisplay(inMain) + " " + state.mainCurrency, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                            IconButton(onClick = { onDelete(item.id) }) {
                                Icon(Icons.Default.Delete, contentDescription = "Delete")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun AnalyticsScreen(
    modifier: Modifier,
    mainCurrency: String,
    summary: AnalyticsSummary,
    onExportReportCsv: () -> Unit,
    onExportReportJpg: () -> Unit
) {
    LazyColumn(
        modifier = modifier.fillMaxSize().padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onExportReportCsv, modifier = Modifier.weight(1f)) {
                    Text("Report CSV")
                }
                Button(onClick = onExportReportJpg, modifier = Modifier.weight(1f)) {
                    Text("Report JPG")
                }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatCard("30D Avg", fmtDisplay(summary.last30DaysDailyAvg) + " " + mainCurrency, Modifier.weight(1f))
                StatCard("All-Time Avg", fmtDisplay(summary.allTimeDailyAvg) + " " + mainCurrency, Modifier.weight(1f))
            }
        }
        item {
            StatCard("Total Spent", fmtDisplay(summary.totalInMainCurrency) + " " + mainCurrency, Modifier.fillMaxWidth())
        }
        item {
            BreakdownCard("Spent per Month", summary.byMonth.mapKeys { it.key.toString() }, mainCurrency)
        }
        item {
            BreakdownCard("Spent per Country", summary.byCountry, mainCurrency)
        }
        item {
            BreakdownCard("Spent per Category", summary.byCategory, mainCurrency)
        }
    }
}

@Composable
fun StatCard(title: String, value: String, modifier: Modifier = Modifier) {
    Card(modifier = modifier) {
        Column(Modifier.padding(12.dp)) {
            Text(title, style = MaterialTheme.typography.labelMedium)
            Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
fun BreakdownCard(title: String, data: Map<String, Double>, mainCurrency: String) {
    val maxVal = max(1.0, data.values.maxOrNull() ?: 1.0)
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            if (data.isEmpty()) {
                Text("No data yet", style = MaterialTheme.typography.bodySmall)
            } else {
                data.forEach { (key, amt) ->
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(key)
                            Text(fmtDisplay(amt) + " " + mainCurrency, fontWeight = FontWeight.Medium)
                        }
                        Box(
                            Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(5.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant)
                        ) {
                            Box(
                                Modifier.fillMaxWidth((amt / maxVal).toFloat().coerceIn(0.02f, 1f))
                                    .fillMaxHeight().background(MaterialTheme.colorScheme.primary)
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CurrencyDropdown(
    label: String,
    selectedCode: String,
    options: List<String>,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    var expanded by remember { mutableStateOf(false) }
    val itemsList = if (options.isEmpty()) listOf(selectedCode) else options
    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { expanded = !expanded },
        modifier = modifier
    ) {
        OutlinedTextField(
            value = selectedCode,
            onValueChange = {},
            readOnly = true,
            label = { Text(label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            singleLine = true,
            modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable).fillMaxWidth()
        )
        ExposedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false }
        ) {
            itemsList.forEach { code ->
                DropdownMenuItem(
                    text = { Text(code) },
                    onClick = {
                        onSelect(code)
                        expanded = false
                    }
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddExpenseDialog(
    state: InMemoryBudgetState,
    onDismiss: () -> Unit,
    onSave: (String, Double, String, String, String, LocalDate, LocalDate) -> Unit
) {
    var name by remember { mutableStateOf("") }
    var amountText by remember { mutableStateOf("") }
    var currency by remember { mutableStateOf(state.mainCurrency) }
    var category by remember { mutableStateOf(state.categories.firstOrNull() ?: "Food") }
    var newCategory by remember { mutableStateOf("") }
    var country by remember { mutableStateOf(state.lastUsedCountry) }

    var startDate by remember { mutableStateOf(LocalDate.now()) }
    var endDate by remember { mutableStateOf(LocalDate.now()) }
    var activeDatePicker by remember { mutableStateOf<String?>(null) }

    if (activeDatePicker != null) {
        val isStart = activeDatePicker == "start"
        val initialDate = if (isStart) startDate else endDate
        val initialMillis = initialDate.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val datePickerState = rememberDatePickerState(initialSelectedDateMillis = initialMillis)

        DatePickerDialog(
            onDismissRequest = { activeDatePicker = null },
            confirmButton = {
                TextButton(onClick = {
                    datePickerState.selectedDateMillis?.let { millis ->
                        val picked = Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate()
                        if (isStart) {
                            startDate = picked
                            if (endDate.isBefore(picked)) endDate = picked
                        } else {
                            endDate = if (picked.isBefore(startDate)) startDate else picked
                        }
                    }
                    activeDatePicker = null
                }) { Text("OK") }
            },
            dismissButton = {
                TextButton(onClick = { activeDatePicker = null }) { Text("Cancel") }
            }
        ) {
            DatePicker(state = datePickerState)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New Expense") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Expense name") },
                    singleLine = true
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = amountText,
                        onValueChange = { amountText = it },
                        label = { Text("Amount") },
                        singleLine = true,
                        modifier = Modifier.weight(1.3f)
                    )
                    CurrencyDropdown(
                        label = "Curr",
                        selectedCode = currency,
                        options = state.availableCurrencies(listOf(currency)),
                        onSelect = { currency = it },
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { activeDatePicker = "start" },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Start: " + startDate.toString(), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    OutlinedButton(
                        onClick = { activeDatePicker = "end" },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("End: " + endDate.toString(), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                OutlinedTextField(
                    value = country,
                    onValueChange = { country = it },
                    label = { Text("Country (default: prev)") },
                    singleLine = true
                )
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(state.categories) { cat ->
                        FilterChip(
                            selected = category == cat && newCategory.isBlank(),
                            onClick = { category = cat; newCategory = "" },
                            label = { Text(cat) }
                        )
                    }
                }
                OutlinedTextField(
                    value = newCategory,
                    onValueChange = { newCategory = it },
                    label = { Text("Or create new category") },
                    singleLine = true
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val amt = amountText.toDoubleOrNull() ?: return@TextButton
                val chosenCat = if (newCategory.isNotBlank()) newCategory else category
                val finalEnd = if (endDate.isBefore(startDate)) startDate else endDate
                onSave(name, amt, currency, chosenCat, country, startDate, finalEnd)
            }) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CurrencySettingsDialog(
    state: InMemoryBudgetState,
    onDismiss: () -> Unit,
    onApplyMainCurrency: (String) -> Unit
) {
    var mainCurr by remember { mutableStateOf(state.mainCurrency) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Project Main Currency") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                CurrencyDropdown(
                    label = "Main Currency",
                    selectedCode = mainCurr,
                    options = state.availableCurrencies(listOf(mainCurr)),
                    onSelect = { mainCurr = it }
                )
                Text(state.lastRateStatus, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton(onClick = { onApplyMainCurrency(mainCurr) }) {
                Text("Sync & Apply")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}

private fun fmtDisplay(value: Double): String = String.format(Locale.US, "%.2f", value)