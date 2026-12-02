package com.lavish.admob.sync

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lavish.admob.data.AdMobRepository
import com.lavish.admob.model.BackgroundSyncInterval
import com.lavish.admob.theme.BotanicalGreen
import com.lavish.admob.theme.PureWhite
import com.lavish.admob.theme.SolarAmber
import com.lavish.admob.theme.SolarTheme

/**
 * Settings card with a switch and interval selector to control periodic WorkManager background syncing.
 */
@Composable
fun BackgroundSyncSettingsCard(repository: AdMobRepository) {
    val enabled by repository.backgroundSyncEnabled.collectAsState()
    val interval by repository.backgroundSyncInterval.collectAsState()

    Surface(
        color = SolarTheme.colors.surfaceVariant,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "BACKGROUND SYNC",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = SolarTheme.colors.textSecondary,
                            letterSpacing = 1.sp
                        )
                        Text(
                            text = if (enabled) "Active (${interval.label})" else "Paused",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (enabled) BotanicalGreen else SolarTheme.colors.textSecondary
                        )
                    }
                    Spacer(modifier = Modifier.height(3.dp))
                    Text(
                        text = "Syncs AdMob data via WorkManager and logs timed runs in Reports",
                        fontSize = 11.sp,
                        color = SolarTheme.colors.textSecondary
                    )
                }

                Switch(
                    checked = enabled,
                    onCheckedChange = { repository.setBackgroundSyncEnabled(it) },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = PureWhite,
                        checkedTrackColor = SolarAmber
                    )
                )
            }

            if (enabled) {
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    BackgroundSyncInterval.entries.forEach { option ->
                        val isSelected = option == interval
                        Surface(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { repository.setBackgroundSyncInterval(option) },
                            color = if (isSelected) SolarTheme.colors.pillSelectedBg else SolarTheme.colors.cardBackground,
                            border = BorderStroke(
                                1.dp,
                                if (isSelected) SolarAmber else SolarTheme.colors.borderSubtle
                            ),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Box(
                                modifier = Modifier.padding(vertical = 7.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = option.label,
                                    fontSize = 11.sp,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (isSelected) SolarTheme.colors.pillSelectedText else SolarTheme.colors.textPrimary
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
