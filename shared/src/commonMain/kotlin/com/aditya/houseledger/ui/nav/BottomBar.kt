package com.aditya.houseledger.ui.nav

import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Icon
import com.aditya.houseledger.ui.components.Glyphs
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

/** The four tabs, in bar order. The centre **+** sits between [Insights] and [Budgets] and is not a tab. */
enum class Tab(val route: Route, val label: String, val icon: ImageVector, val tag: String) {
    Home(Route.Home, "Home", Glyphs.Home, "tab-home"),
    Insights(Route.Insights, "Insights", Glyphs.Insights, "tab-insights"),
    Budgets(Route.Budgets, "Budgets", Glyphs.Budgets, "tab-budgets"),
    More(Route.More, "More", Glyphs.More, "tab-more"),
}

/** Home · Insights · **+** · Budgets · More. */
@Composable
fun BottomBar(selected: Tab, onSelect: (Tab) -> Unit, onAdd: () -> Unit, modifier: Modifier = Modifier) {
    NavigationBar(modifier, containerColor = MaterialTheme.colorScheme.surfaceContainer) {
        TabItem(Tab.Home, selected, onSelect)
        TabItem(Tab.Insights, selected, onSelect)
        NavigationBarItem(
            selected = false,
            onClick = onAdd,
            icon = {
                Box(
                    Modifier.size(40.dp).background(MaterialTheme.colorScheme.primary, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Glyphs.Add, contentDescription = "Add entry", tint = MaterialTheme.colorScheme.onPrimary)
                }
            },
            modifier = Modifier.testTag("tab-add"),
        )
        TabItem(Tab.Budgets, selected, onSelect)
        TabItem(Tab.More, selected, onSelect)
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.TabItem(tab: Tab, selected: Tab, onSelect: (Tab) -> Unit) {
    NavigationBarItem(
        selected = tab == selected,
        onClick = { onSelect(tab) },
        icon = { Icon(tab.icon, contentDescription = null) },
        label = { Text(tab.label) },
        colors = NavigationBarItemDefaults.colors(
            selectedIconColor = MaterialTheme.colorScheme.primary,
            selectedTextColor = MaterialTheme.colorScheme.primary,
            unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
            unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
        ),
        modifier = Modifier.testTag(tab.tag),
    )
}
