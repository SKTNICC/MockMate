package com.mockmate.app.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mockmate.app.R
import com.mockmate.app.ui.MainTab

@Composable
internal fun PorcelainBottomBar(
    selectedTab: MainTab,
    enabled: Boolean,
    onSelect: (MainTab) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(11.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 13.dp, vertical = 11.dp)
            .porcelain(18.dp, depth = 3.25.dp)
            .padding(7.dp)
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        MainTab.entries.forEach { tab ->
            val selected = tab == selectedTab
            val tint = if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant
            val decoration = if (selected) {
                Modifier.porcelain(
                    radius = 11.dp,
                    inset = true,
                    insetTint = colors.primaryContainer,
                    edge = colors.primary.copy(alpha = 0.40f),
                )
            } else {
                Modifier
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .then(decoration)
                    .clip(shape)
                    .selectable(selected = selected, enabled = enabled, role = Role.Tab) { onSelect(tab) }
                    .padding(vertical = 5.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically),
            ) {
                val iconId = when (tab) {
                    MainTab.Preparation -> R.drawable.nav_preparation
                    MainTab.Materials -> R.drawable.nav_materials
                    MainTab.Plan -> R.drawable.nav_plan
                    MainTab.History -> R.drawable.nav_history
                    MainTab.Profile -> R.drawable.nav_profile
                }
                Icon(painterResource(iconId), contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
                Text(
                    tab.label,
                    style = MaterialTheme.typography.labelSmall,
                    color = tint,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                )
            }
        }
    }
}
