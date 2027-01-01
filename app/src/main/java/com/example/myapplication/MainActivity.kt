package com.example.myapplication

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.ViewModelProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.example.myapplication.data.v9.db.PharmacyDatabaseV9
import com.example.myapplication.ui.ItemsViewModel
import com.example.myapplication.ui.DailyBackupWorker
import com.example.myapplication.ui.ItemsViewModelFactory
import com.example.myapplication.ui.screens.*
import com.example.myapplication.ui.screens.PurchasesScreenV9
import com.example.myapplication.ui.theme.MyApplication2Theme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

// 👇 استيرادات جديدة لإجبار الاتجاه العربي
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val workManager = WorkManager.getInstance(this)
        workManager.cancelUniqueWork("DailyPharmacyNotification")
        val dailyBackupRequest = PeriodicWorkRequestBuilder<DailyBackupWorker>(1, TimeUnit.DAYS).build()
        workManager.enqueueUniquePeriodicWork(
            "DailyV9Backup",
            ExistingPeriodicWorkPolicy.KEEP,
            dailyBackupRequest
        )

        val themePreferences = getSharedPreferences("app_preferences", MODE_PRIVATE)
        val savedHomeScreen = themePreferences.getString("home_screen", "dashboard")
        val initialHomeScreen = savedHomeScreen?.takeIf {
            it == "dashboard" || it == "items" || it == "sales"
        } ?: "dashboard"

        setContent {
            var darkTheme by remember {
                mutableStateOf(themePreferences.getBoolean("dark_theme", true))
            }
            var selectedHomeScreen by remember {
                mutableStateOf(initialHomeScreen)
            }
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                MyApplication2Theme(darkTheme = darkTheme) {
                    AppMainShell(
                        homeScreen = selectedHomeScreen,
                        onHomeScreenChange = { route ->
                            selectedHomeScreen = route
                            themePreferences.edit().putString("home_screen", route).apply()
                        },
                        darkTheme = darkTheme,
                        onDarkThemeChange = { enabled ->
                            darkTheme = enabled
                            themePreferences.edit().putBoolean("dark_theme", enabled).apply()
                        }
                    )
                }
            }
        }
    }
}

data class NavItem(val title: String, val icon: ImageVector, val route: String)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppMainShell(
    homeScreen: String,
    onHomeScreenChange: (String) -> Unit,
    darkTheme: Boolean,
    onDarkThemeChange: (Boolean) -> Unit
) {
    var currentScreen by remember { mutableStateOf(homeScreen) }
    var itemsViewModel by remember { mutableStateOf<ItemsViewModel?>(null) }
    var v9Database by remember { mutableStateOf<PharmacyDatabaseV9?>(null) }
    var itemsLoadError by remember { mutableStateOf<String?>(null) }
    var itemsLoadAttempt by remember { mutableStateOf(0) }
    var dashboardScanAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    var inventoryTopBarAction by remember { mutableStateOf<InventoryTopBarAction?>(null) }
    var inventoryMenuExpanded by remember { mutableStateOf(false) }
    var reportsSelectedTab by rememberSaveable { mutableIntStateOf(0) }
    var reportsRefreshRequest by remember { mutableIntStateOf(0) }
    var reportsMenuExpanded by remember { mutableStateOf(false) }
    // Parent-owned in-memory state keeps the sale cart while other screens are shown.
    val salesScreenState = remember { SalesScreenStateV9() }
    val context = LocalContext.current

    LaunchedEffect(itemsLoadAttempt) {
        try {
            val database = withContext(Dispatchers.IO) {
                PharmacyDatabaseV9.getDatabase(context.applicationContext)
            }
            v9Database = database
            val activity = context as? ComponentActivity
                ?: error("تعذر تحديد Activity لإنشاء ItemsViewModel.")
            itemsViewModel = ViewModelProvider(
                activity,
                ItemsViewModelFactory(database)
            )[ItemsViewModel::class.java]
            itemsLoadError = null
        } catch (failure: Exception) {
            v9Database = null
            itemsViewModel = null
            itemsLoadError = failure.message ?: "تعذر فتح قاعدة بيانات V9."
        }
    }


    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val scope = rememberCoroutineScope()

    val bottomNavItems = listOf(
        NavItem("الرئيسية", Icons.Default.Home, "dashboard"),
        NavItem("المبيعات", Icons.Default.PointOfSale, "sales"),
        NavItem("المشتريات", Icons.Default.AddShoppingCart, "purchases"),
        NavItem("المخزون", Icons.Default.Inventory2, "inventory"),
        NavItem("المزيد", Icons.Default.Menu, "more")
    )

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            ModalDrawerSheet(
                modifier = Modifier.width(280.dp),
                drawerContainerColor = MaterialTheme.colorScheme.surface
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Image(painter = painterResource(id = R.drawable.ic_launcher_foreground), contentDescription = null, modifier = Modifier.size(48.dp))
                    Spacer(modifier = Modifier.height(4.dp))
                    Text("My Pharmacy", style = MaterialTheme.typography.headlineLarge, color = MaterialTheme.colorScheme.primary)
                    Text("إدارة المبيعات والمخزون", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                Spacer(modifier = Modifier.height(4.dp))

                Text("الرئيسية", modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                DrawerItem("لوحة التحكم", Icons.Default.Home, currentScreen == "dashboard") { currentScreen = "dashboard"; scope.launch { drawerState.close() } }
                DrawerItem("المبيعات", Icons.Default.PointOfSale, currentScreen == "sales") { currentScreen = "sales"; scope.launch { drawerState.close() } }
                DrawerItem("سجل المبيعات", Icons.Default.ReceiptLong, currentScreen == "sales_log") { currentScreen = "sales_log"; scope.launch { drawerState.close() } }

                Text("الإدارة", modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                DrawerItem("الأصناف", Icons.Default.Category, currentScreen == "items") { currentScreen = "items"; scope.launch { drawerState.close() } }
                DrawerItem("المخزون", Icons.Default.Inventory2, currentScreen == "inventory") { currentScreen = "inventory"; scope.launch { drawerState.close() } }
                DrawerItem("نواقص المخزون", Icons.Default.Warning, currentScreen == "shortages") { currentScreen = "shortages"; scope.launch { drawerState.close() } }
                DrawerItem("المشتريات", Icons.Default.AddShoppingCart, currentScreen == "purchases") { currentScreen = "purchases"; scope.launch { drawerState.close() } }
                DrawerItem("الموردون", Icons.Default.Person, currentScreen == "suppliers") { currentScreen = "suppliers"; scope.launch { drawerState.close() } }
                DrawerItem("التقارير", Icons.Default.Assessment, currentScreen == "reports") { currentScreen = "reports"; scope.launch { drawerState.close() } }
                DrawerItem("المصاريف", Icons.Default.Paid, currentScreen == "expenses") { currentScreen = "expenses"; scope.launch { drawerState.close() } }
                DrawerItem("الإعدادات", Icons.Default.Settings, currentScreen == "settings") { currentScreen = "settings"; scope.launch { drawerState.close() } }
                }
            }
        }
    ) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background, // استخدمنا لون الخلفية من الثيم
            topBar = {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shadowElevation = 1.dp
                ) {
                    Column(modifier = Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.statusBars)) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp).heightIn(min = 52.dp),
                            horizontalArrangement = Arrangement.Start,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                modifier = Modifier.weight(1f),
                                horizontalArrangement = Arrangement.Start,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    getScreenTitle(currentScreen),
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Icon(
                                    imageVector = getScreenIcon(currentScreen),
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.size(24.dp)
                                )
                            }
                            if (currentScreen == "dashboard") {
                                Button(
                                    onClick = { dashboardScanAction?.invoke() },
                                    enabled = dashboardScanAction != null
                                ) { Text("مسح باركود") }
                            }
                            if (currentScreen == "inventory") {
                                Box {
                                    IconButton(onClick = { inventoryMenuExpanded = true }) {
                                        Icon(Icons.Default.MoreVert, contentDescription = "إجراءات المخزون")
                                    }
                                    DropdownMenu(
                                        expanded = inventoryMenuExpanded,
                                        onDismissRequest = { inventoryMenuExpanded = false }
                                    ) {
                                        DropdownMenuItem(
                                            text = { Text("رصيد افتتاحي") },
                                            onClick = {
                                                inventoryMenuExpanded = false
                                                inventoryTopBarAction = InventoryTopBarAction.OPENING_STOCK
                                            }
                                        )
                                        DropdownMenuItem(
                                            text = { Text("شطب") },
                                            onClick = {
                                                inventoryMenuExpanded = false
                                                inventoryTopBarAction = InventoryTopBarAction.STOCK_OUT
                                            }
                                        )
                                        DropdownMenuItem(
                                            text = { Text("سجل الحركات / العودة للمخزون") },
                                            onClick = {
                                                inventoryMenuExpanded = false
                                                inventoryTopBarAction = InventoryTopBarAction.TOGGLE_MOVEMENT_HISTORY
                                            }
                                        )
                                    }
                                }
                            }
                            if (currentScreen == "reports") {
                                IconButton(onClick = { reportsRefreshRequest++ }) {
                                    Icon(Icons.Default.Refresh, contentDescription = "تحديث التقارير")
                                }
                            }
                        }
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.8f),
                            thickness = 1.dp
                        )
                        if (currentScreen == "reports") {
                            Box(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                                contentAlignment = Alignment.CenterEnd
                            ) {
                                Box {
                                    TextButton(onClick = { reportsMenuExpanded = true }) {
                                        Text(
                                            V9_REPORT_TITLES.getOrElse(reportsSelectedTab) { "التقارير" },
                                            maxLines = 1,
                                            style = MaterialTheme.typography.labelLarge
                                        )
                                        Icon(Icons.Default.ExpandMore, contentDescription = "اختيار التقرير")
                                    }
                                    DropdownMenu(
                                        expanded = reportsMenuExpanded,
                                        onDismissRequest = { reportsMenuExpanded = false }
                                    ) {
                                        V9_REPORT_TITLES.forEachIndexed { index, title ->
                                            DropdownMenuItem(
                                                text = {
                                                    Text(
                                                        title,
                                                        fontWeight = if (index == reportsSelectedTab) FontWeight.Bold else FontWeight.Normal,
                                                        color = if (index == reportsSelectedTab) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                                                    )
                                                },
                                                leadingIcon = {
                                                    if (index == reportsSelectedTab) {
                                                        Icon(
                                                            Icons.Default.Check,
                                                            contentDescription = "التقرير المحدد",
                                                            tint = MaterialTheme.colorScheme.primary
                                                        )
                                                    }
                                                },
                                                onClick = {
                                                    reportsSelectedTab = index
                                                    reportsMenuExpanded = false
                                                }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            },
            bottomBar = {
                NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                    bottomNavItems.forEach { item ->
                        NavigationBarItem(
                            icon = { Icon(item.icon, contentDescription = item.title) },
                            label = { Text(item.title, style = MaterialTheme.typography.labelMedium) },
                            selected = currentScreen == item.route,
                            onClick = {
                                if (item.route == "more") scope.launch { drawerState.open() }
                                else currentScreen = item.route
                            },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = MaterialTheme.colorScheme.primary,
                                selectedTextColor = MaterialTheme.colorScheme.primary,
                                indicatorColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.3f), // خففنا لون المؤشر
                                unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        )
                    }
                }
            }
        ) { paddingValues ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
            ) {
                when (currentScreen) {
                    "dashboard" -> {
                        when {
                            v9Database != null -> DashboardScreenV9(database = v9Database!!, onNavigate = { route -> currentScreen = route }, onScanActionReady = { action -> dashboardScanAction = action })
                            itemsLoadError != null -> Column(
                                modifier = Modifier.fillMaxSize().padding(24.dp),
                                verticalArrangement = Arrangement.Center,
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text("تعذر فتح قاعدة بيانات لوحة التحكم V9.")
                                Text(itemsLoadError.orEmpty(), color = MaterialTheme.colorScheme.error)
                                TextButton(onClick = { itemsLoadError = null; itemsLoadAttempt += 1 }) { Text("إعادة المحاولة") }
                            }
                            else -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                        }
                    }
                    "sales" -> {
                        when {
                            v9Database != null -> SalesScreenV9(database = v9Database!!, state = salesScreenState)
                            itemsLoadError != null -> Column(
                                modifier = Modifier.fillMaxSize().padding(24.dp),
                                verticalArrangement = Arrangement.Center,
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text("تعذر فتح قاعدة بيانات المبيعات V9.")
                                Text(itemsLoadError.orEmpty(), color = MaterialTheme.colorScheme.error)
                                TextButton(onClick = { itemsLoadError = null; itemsLoadAttempt += 1 }) {
                                    Text("إعادة المحاولة")
                                }
                            }
                            else -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator()
                            }
                        }
                    }
                    "items" -> {
                        when {
                            itemsViewModel != null && v9Database != null -> ItemsScreen(viewModel = itemsViewModel!!, database = v9Database!!)
                            itemsLoadError != null -> Column(
                                modifier = Modifier.fillMaxSize().padding(24.dp),
                                verticalArrangement = Arrangement.Center,
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text("تعذر فتح قاعدة بيانات الأصناف V9.")
                                Text(
                                    itemsLoadError.orEmpty(),
                                    color = MaterialTheme.colorScheme.error,
                                    style = MaterialTheme.typography.bodySmall
                                )
                                TextButton(onClick = {
                                    itemsLoadError = null
                                    itemsLoadAttempt += 1
                                }) { Text("إعادة المحاولة") }
                            }
                            else -> Box(
                                modifier = Modifier.fillMaxSize(),
                                contentAlignment = Alignment.Center
                            ) { CircularProgressIndicator() }
                        }
                    }
                    "purchases" -> {
                        when {
                            v9Database != null -> PurchasesScreenV9(database = v9Database!!)
                            itemsLoadError != null -> Column(
                                modifier = Modifier.fillMaxSize().padding(24.dp),
                                verticalArrangement = Arrangement.Center,
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text("تعذر فتح قاعدة بيانات المشتريات V9.")
                                Text(itemsLoadError.orEmpty(), color = MaterialTheme.colorScheme.error)
                                TextButton(onClick = { itemsLoadError = null; itemsLoadAttempt += 1 }) {
                                    Text("إعادة المحاولة")
                                }
                            }
                            else -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator()
                            }
                        }
                    }
                    "expenses" -> {
                        when {
                            v9Database != null -> ExpensesScreenV9(
                                database = v9Database!!,
                            )
                            itemsLoadError != null -> Text("تعذر فتح قاعدة بيانات المصاريف V9: ${itemsLoadError}")
                            else -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                        }
                    }
                    "inventory" -> {
                        when {
                            itemsViewModel != null && v9Database != null -> InventoryScreenV9(
                                database = v9Database!!,
                                viewModel = itemsViewModel!!,
                                topBarAction = inventoryTopBarAction,
                                onTopBarActionHandled = { inventoryTopBarAction = null }
                            )
                            itemsLoadError != null -> Column(
                                modifier = Modifier.fillMaxSize().padding(24.dp),
                                verticalArrangement = Arrangement.Center,
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text("تعذر فتح قاعدة بيانات المخزون V9.")
                                Text(itemsLoadError.orEmpty(), color = MaterialTheme.colorScheme.error)
                                TextButton(onClick = { itemsLoadError = null; itemsLoadAttempt += 1 }) {
                                    Text("إعادة المحاولة")
                                }
                            }
                            else -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator()
                            }
                        }
                    }
                    "shortages" -> {
                        when {
                            v9Database != null -> ShortagesScreenV9(database = v9Database!!)
                            itemsLoadError != null -> Text("تعذر فتح قاعدة بيانات النواقص V9: ${itemsLoadError}")
                            else -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                        }
                    }
                    "sales_log" -> {
                        when {
                            v9Database != null -> SalesHistoryScreenV9(database = v9Database!!)
                            itemsLoadError != null -> Column(
                                modifier = Modifier.fillMaxSize().padding(24.dp),
                                verticalArrangement = Arrangement.Center,
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text("تعذر فتح قاعدة بيانات سجل المبيعات V9.")
                                Text(itemsLoadError.orEmpty(), color = MaterialTheme.colorScheme.error)
                                TextButton(onClick = { itemsLoadError = null; itemsLoadAttempt += 1 }) {
                                    Text("إعادة المحاولة")
                                }
                            }
                            else -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator()
                            }
                        }
                    }
                    "suppliers" -> {
                        when {
                            v9Database != null -> SuppliersScreenV9(database = v9Database!!)
                            itemsLoadError != null -> Text("تعذر فتح قاعدة بيانات الموردين V9: ${itemsLoadError}")
                            else -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                        }
                    }
                    "reports" -> {
                        when {
                            v9Database != null -> ReportsScreenV9(
                                database = v9Database!!,
                                selectedTab = reportsSelectedTab,
                                refreshRequest = reportsRefreshRequest
                            )
                            itemsLoadError != null -> Text("تعذر فتح قاعدة بيانات التقارير V9: ${itemsLoadError}")
                            else -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                        }
                    }
                    "settings" -> {
                        when {
                            v9Database != null -> SettingsScreenV9(
                                database = v9Database!!,
                                homeScreen = homeScreen,
                                onHomeScreenChange = onHomeScreenChange,
                                isDarkTheme = darkTheme,
                                onDarkThemeChange = onDarkThemeChange
                            )
                            itemsLoadError != null -> SettingsScreenV9(
                                database = null,
                                safeModeMessage = itemsLoadError,
                                homeScreen = homeScreen,
                                onHomeScreenChange = onHomeScreenChange,
                                isDarkTheme = darkTheme,
                                onDarkThemeChange = onDarkThemeChange
                            )
                            else -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                        }
                    }
                    else -> PlaceholderScreen("شاشة أخرى")
                }
            }
        }
    }
}

@Composable
fun DrawerItem(title: String, icon: ImageVector, isSelected: Boolean, onClick: () -> Unit) {
    NavigationDrawerItem(
        label = { Text(title, fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal) },
        icon = { Icon(icon, contentDescription = title) },
        selected = isSelected,
        onClick = onClick,
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 1.dp).height(48.dp),
        colors = NavigationDrawerItemDefaults.colors(
            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f),
            selectedIconColor = MaterialTheme.colorScheme.primary,
            selectedTextColor = MaterialTheme.colorScheme.primary,
            unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
            unselectedTextColor = MaterialTheme.colorScheme.onSurface
        )
    )
}

@Composable
fun PlaceholderScreen(title: String) {
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(text = title, fontSize = 24.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onBackground)
        Text(text = "هنا سنبني الواجهة قريباً", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp)
    }
}

fun getScreenTitle(route: String): String {
    return when(route) {
        "dashboard" -> "الرئيسية"
        "sales" -> "المبيعات"
        "items" -> "الأصناف"
        "shortages" -> "طلبية النواقص"
        "purchases" -> "المشتريات"
        "expenses" -> "المصاريف"
        "inventory" -> "المخزون"
        "sales_log" -> "سجل المبيعات"
        "suppliers" -> "الموردون"
        "reports" -> "التقارير"
        "settings" -> "الإعدادات"
        else -> "صيدليتي"
    }
}

fun getScreenIcon(route: String): ImageVector {
    return when (route) {
        "dashboard" -> Icons.Default.Home
        "sales" -> Icons.Default.ShoppingCart
        "items" -> Icons.Default.List
        "shortages" -> Icons.Default.Warning
        "purchases" -> Icons.Default.ShoppingCart
        "expenses" -> Icons.Default.Receipt
        "inventory" -> Icons.Default.Inventory
        "sales_log" -> Icons.Default.Receipt
        "suppliers" -> Icons.Default.LocalShipping
        "reports" -> Icons.Default.Assessment
        "settings" -> Icons.Default.Settings
        else -> Icons.Default.Info
    }
}
