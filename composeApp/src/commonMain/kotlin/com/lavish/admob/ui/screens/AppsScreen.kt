package com.lavish.admob.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import com.lavish.admob.ui.components.uniqueKeys
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.TrendingDown
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.PhoneIphone
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import com.lavish.admob.model.AppMonetization
import com.lavish.admob.model.PlatformFilter
import com.lavish.admob.ui.components.AnimatedNumberText
import com.lavish.admob.ui.components.AppIcon
import com.lavish.admob.theme.BorderMedium
import com.lavish.admob.theme.BorderSubtle
import com.lavish.admob.theme.BotanicalGreen
import com.lavish.admob.theme.BotanicalGreenLight
import com.lavish.admob.theme.CoralCrimson
import com.lavish.admob.theme.CoralCrimsonLight
import com.lavish.admob.theme.EspressoSlate
import com.lavish.admob.theme.LinenSand
import com.lavish.admob.theme.MutedSlate
import com.lavish.admob.theme.OceanAzure
import com.lavish.admob.theme.OceanAzureLight
import com.lavish.admob.theme.PureWhite
import com.lavish.admob.theme.SolarAmber
import com.lavish.admob.theme.SolarTheme
import com.lavish.admob.ui.components.FormatSegmentedBar
import com.lavish.admob.ui.components.SolarHeader
import com.lavish.admob.ui.components.SolarPillTabs
import com.lavish.admob.ui.utils.formatAmount
import com.lavish.admob.ui.utils.formatCompactNumber

@Composable
fun AppsScreen(
    apps: List<AppMonetization>,
    accountName: String = "AdDash",
    avatarUrl: String? = null,
    isOffline: Boolean = false,
    hiddenAppIds: Set<String> = emptySet(),
    onSelectApp: (AppMonetization) -> Unit,
    onAddApp: (name: String, platform: String) -> Unit,
    onAccountClick: () -> Unit,
    onToggleHideApp: ((AppMonetization) -> Unit)? = null
) {
    var searchQuery by remember { mutableStateOf("") }
    var selectedPlatform by remember { mutableStateOf(PlatformFilter.ALL) }
    var showAllApps by remember { mutableStateOf(false) }
    var showAddDialog by remember { mutableStateOf(false) }
    var newAppName by remember { mutableStateOf("") }
    var newAppPlatform by remember { mutableStateOf("Android") }

    val hiddenCount = remember(apps, hiddenAppIds) { apps.count { it.id in hiddenAppIds } }
    val filteredApps = remember(apps, searchQuery, selectedPlatform, hiddenAppIds, showAllApps) {
        apps.filter { app ->
            val matchesVisibility = showAllApps || app.id !in hiddenAppIds
            val matchesPlatform = when (selectedPlatform) {
                PlatformFilter.ALL -> true
                PlatformFilter.IOS -> app.platform.equals("iOS", ignoreCase = true)
                PlatformFilter.ANDROID -> app.platform.equals("Android", ignoreCase = true)
            }
            val matchesQuery = searchQuery.isBlank() || app.name.contains(searchQuery, ignoreCase = true)
            matchesVisibility && matchesPlatform && matchesQuery
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(SolarTheme.colors.background),
        contentPadding = PaddingValues(bottom = 84.dp)
    ) {
        // Header
        item {
            val activeCount = apps.size - hiddenCount
            val subtitleText = when {
                hiddenCount > 0 && isOffline -> "$activeCount Active • $hiddenCount Hidden (Cached)"
                hiddenCount > 0 -> "$activeCount Active • $hiddenCount Hidden"
                isOffline -> "${apps.size} Connected Apps (Cached)"
                else -> "${apps.size} Connected AdMob Applications"
            }
            SolarHeader(
                title = "Your Apps",
                subtitle = subtitleText,
                accountName = accountName,
                avatarUrl = avatarUrl,
                isOffline = isOffline,
                onAccountClick = onAccountClick
            )
        }

        // Search Bar + Show All Filter Toggle
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(999.dp))
                        .border(1.dp, SolarTheme.colors.borderMedium, RoundedCornerShape(999.dp)),
                    color = SolarTheme.colors.cardBackground
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = "Search",
                            tint = SolarTheme.colors.textSecondary,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Box(modifier = Modifier.weight(1f)) {
                            if (searchQuery.isEmpty()) {
                                Text(
                                    text = "Search apps...",
                                    fontSize = 13.sp,
                                    color = SolarTheme.colors.textSecondary
                                )
                            }
                            androidx.compose.foundation.text.BasicTextField(
                                value = searchQuery,
                                onValueChange = { searchQuery = it },
                                singleLine = true,
                                textStyle = androidx.compose.ui.text.TextStyle(
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = SolarTheme.colors.textPrimary
                                ),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }

                val filterBg = if (showAllApps) SolarTheme.colors.primaryContainer else SolarTheme.colors.cardBackground
                val filterBorder = if (showAllApps) {
                    if (SolarTheme.colors.isDark) SolarTheme.colors.primary.copy(alpha = 0.5f)
                    else com.lavish.admob.theme.AdMobSelectedBorder
                } else {
                    SolarTheme.colors.borderMedium
                }
                val filterTextColor = if (showAllApps) {
                    if (SolarTheme.colors.isDark) SolarTheme.colors.onPrimaryContainer else com.lavish.admob.theme.AdMobSelectedText
                } else {
                    SolarTheme.colors.textSecondary
                }

                Surface(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .border(1.dp, filterBorder, RoundedCornerShape(999.dp))
                        .clickable { showAllApps = !showAllApps },
                    color = filterBg,
                    shape = RoundedCornerShape(999.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = if (showAllApps) Icons.Outlined.Visibility else Icons.Outlined.VisibilityOff,
                            contentDescription = "Show all apps",
                            tint = filterTextColor,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = if (hiddenCount > 0 && !showAllApps) "Show all (+$hiddenCount)" else "Show all",
                            fontSize = 11.sp,
                            fontWeight = if (showAllApps) FontWeight.Bold else FontWeight.Medium,
                            color = filterTextColor,
                            maxLines = 1
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(6.dp))
        }

        // Platform Filter Tabs
        item {
            SolarPillTabs(
                items = PlatformFilter.entries,
                selectedItem = selectedPlatform,
                labelProvider = { it.label },
                onSelect = { selectedPlatform = it }
            )
            Spacer(modifier = Modifier.height(8.dp))
        }

        if (filteredApps.isEmpty()) {
            item {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    color = SolarTheme.colors.cardBackground,
                    shape = RoundedCornerShape(12.dp),
                    border = androidx.compose.foundation.BorderStroke(1.dp, SolarTheme.colors.borderSubtle)
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        val allHidden = apps.isNotEmpty() && hiddenCount == apps.size && !showAllApps && searchQuery.isBlank()
                        Text(
                            text = when {
                                allHidden -> "All apps are hidden"
                                searchQuery.isNotBlank() -> "No matching apps found"
                                else -> "No AdMob apps registered yet"
                            },
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            color = SolarTheme.colors.textPrimary
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = when {
                                allHidden -> "Enable \"Show all\" above to view and unhide your apps."
                                searchQuery.isNotBlank() -> "Try clearing your search query or filter"
                                else -> "Link an application registered in your AdMob console below."
                            },
                            fontSize = 12.sp,
                            color = SolarTheme.colors.textSecondary,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center
                        )
                        if (allHidden || (hiddenCount > 0 && !showAllApps)) {
                            Spacer(modifier = Modifier.height(8.dp))
                            TextButton(onClick = { showAllApps = true }) {
                                Text("Show all apps", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = SolarAmber)
                            }
                        }
                    }
                }
            }
        } else {
            // Detailed App Cards
            val appKeys = uniqueKeys(filteredApps) { it.id }
            itemsIndexed(filteredApps, key = { i, _ -> appKeys[i] }, contentType = { _, _ -> "app" }) { _, app ->
                val isHidden = app.id in hiddenAppIds
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 3.dp)
                        .border(1.dp, SolarTheme.colors.borderSubtle, RoundedCornerShape(12.dp))
                        .clickable { onSelectApp(app) },
                    color = if (isHidden) SolarTheme.colors.surfaceVariant.copy(alpha = 0.55f) else SolarTheme.colors.cardBackground,
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        // App Card Header Row
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f, fill = false)
                            ) {
                                AppIcon(app = app, size = 32.dp)
                                Spacer(modifier = Modifier.width(8.dp))
                                Column(modifier = Modifier.weight(1f, fill = false)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = app.name,
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = SolarTheme.colors.textPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false)
                                        )
                                        if (isHidden) {
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Surface(
                                                color = SolarTheme.colors.surfaceVariant,
                                                shape = RoundedCornerShape(999.dp)
                                            ) {
                                                Text(
                                                    text = "Hidden",
                                                    fontSize = 9.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = SolarTheme.colors.textSecondary,
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                                                )
                                            }
                                        }
                                    }
                                    Text(
                                        text = "${app.platform} • ${app.category}",
                                        fontSize = 11.sp,
                                        color = SolarTheme.colors.textSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }

                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (onToggleHideApp != null) {
                                    Icon(
                                        imageVector = if (isHidden) Icons.Outlined.Visibility else Icons.Outlined.VisibilityOff,
                                        contentDescription = if (isHidden) "Unhide ${app.name}" else "Hide ${app.name}",
                                        tint = if (isHidden) SolarAmber else SolarTheme.colors.textMuted,
                                        modifier = Modifier
                                            .size(28.dp)
                                            .clip(CircleShape)
                                            .clickable { onToggleHideApp(app) }
                                            .padding(5.dp)
                                    )
                                }
                                Icon(
                                    imageVector = Icons.Default.ChevronRight,
                                    contentDescription = "Details",
                                    tint = SolarTheme.colors.textSecondary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(6.dp))

                        // Revenue and Delta Row
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column {
                                Text(
                                    text = "Today's Revenue",
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = SolarTheme.colors.textSecondary
                                )
                                AnimatedNumberText(
                                    targetValue = app.todayRevenue,
                                    formatter = { "$${formatAmount(it)}" },
                                    fontSize = 19.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = SolarTheme.colors.textPrimary,
                                    maxLines = 1
                                )
                            }

                            val isAppPositive = app.deltaVsYesterday >= 0.0
                            Surface(
                                color = if (isAppPositive) SolarTheme.colors.successContainer else SolarTheme.colors.errorContainer,
                                shape = RoundedCornerShape(999.dp)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = if (isAppPositive) Icons.AutoMirrored.Filled.TrendingUp else Icons.AutoMirrored.Filled.TrendingDown,
                                        contentDescription = null,
                                        tint = if (isAppPositive) BotanicalGreen else CoralCrimson,
                                        modifier = Modifier.size(11.dp)
                                    )
                                    Spacer(modifier = Modifier.width(3.dp))
                                    AnimatedNumberText(
                                        targetValue = abs(app.deltaVsYesterday),
                                        formatter = { "${if (isAppPositive) "+" else "-"}$${formatAmount(it)} vs y'day" },
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (isAppPositive) BotanicalGreen else CoralCrimson,
                                        maxLines = 1
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(6.dp))

                        // Ad Unit Format Split Bar & Breakdown
                        FormatSegmentedBar(formats = app.formats)

                        Spacer(modifier = Modifier.height(6.dp))

                        // Quick Metrics Footer Row - 3 equal columns for perfect compact screen fit
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            color = SolarTheme.colors.surfaceVariant,
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 8.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(
                                    modifier = Modifier.weight(1f),
                                    horizontalAlignment = Alignment.Start
                                ) {
                                    Text("Impressions", fontSize = 10.sp, color = SolarTheme.colors.textSecondary, maxLines = 1)
                                    AnimatedNumberText(
                                        targetValue = app.totalImpressions,
                                        formatter = { formatCompactNumber(it) },
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = SolarTheme.colors.textPrimary,
                                        maxLines = 1
                                    )
                                }

                                Column(
                                    modifier = Modifier.weight(1f),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Text("Fill Rate", fontSize = 10.sp, color = SolarTheme.colors.textSecondary, maxLines = 1)
                                    AnimatedNumberText(
                                        targetValue = app.fillRate,
                                        formatter = { "$it%" },
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = BotanicalGreen,
                                        maxLines = 1
                                    )
                                }

                                Column(
                                    modifier = Modifier.weight(1f),
                                    horizontalAlignment = Alignment.End
                                ) {
                                    Text("Avg eCPM", fontSize = 10.sp, color = SolarTheme.colors.textSecondary, maxLines = 1)
                                    AnimatedNumberText(
                                        targetValue = app.avgEcpm,
                                        formatter = { "$${formatAmount(it)}" },
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = OceanAzure,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Link New App Action Button
        item {
            Spacer(modifier = Modifier.height(6.dp))
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .border(1.dp, SolarAmber.copy(alpha = 0.5f), RoundedCornerShape(999.dp))
                    .clickable { showAddDialog = true },
                color = SolarTheme.colors.cardBackground
            ) {
                Row(
                    modifier = Modifier.padding(vertical = 10.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = null,
                        tint = SolarAmber,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Link New AdMob App",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = SolarAmber
                    )
                }
            }
        }
    }

    if (showAddDialog) {
        AlertDialog(
            onDismissRequest = { showAddDialog = false },
            title = {
                Text(
                    text = "Link AdMob Application",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    color = SolarTheme.colors.textPrimary
                )
            },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState())
                ) {
                    Text(
                        text = "Enter your application title as registered in Google AdMob:",
                        fontSize = 12.sp,
                        color = SolarTheme.colors.textSecondary
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(
                        value = newAppName,
                        onValueChange = { newAppName = it },
                        label = { Text("App Name", fontSize = 12.sp) },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        listOf("Android", "iOS").forEach { plat ->
                            val isSelected = newAppPlatform == plat
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(999.dp))
                                    .border(
                                        1.dp,
                                        if (isSelected) SolarAmber else SolarTheme.colors.borderMedium,
                                        RoundedCornerShape(999.dp)
                                    )
                                    .clickable { newAppPlatform = plat },
                                color = if (isSelected) SolarAmber else SolarTheme.colors.surfaceVariant
                            ) {
                                Text(
                                    text = plat,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (isSelected) {
                                        PureWhite
                                    } else {
                                        SolarTheme.colors.textPrimary
                                    },
                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                    modifier = Modifier.padding(vertical = 7.dp)
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (newAppName.isNotBlank()) {
                            onAddApp(newAppName, newAppPlatform)
                            newAppName = ""
                            showAddDialog = false
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = SolarAmber),
                    enabled = newAppName.trim().isNotBlank()
                ) {
                    Text("Add App", color = PureWhite, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                }
            },
            dismissButton = {
                TextButton(onClick = { showAddDialog = false }) {
                    Text("Cancel", color = SolarTheme.colors.textSecondary, fontSize = 13.sp)
                }
            },
            containerColor = SolarTheme.colors.cardBackground,
            shape = RoundedCornerShape(20.dp)
        )
    }
}
