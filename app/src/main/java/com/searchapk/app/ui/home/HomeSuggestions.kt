package com.searchapk.app.ui.home

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Flight
import androidx.compose.material.icons.outlined.HistoryEdu
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.RocketLaunch
import androidx.compose.material.icons.outlined.Savings
import androidx.compose.material.icons.outlined.Science
import androidx.compose.ui.graphics.vector.ImageVector

/** A question offered on the empty home screen; tapping it asks it straight away. */
data class Suggestion(val text: String, val icon: ImageVector)

/** Curated starters spanning science, tech, money, travel, history, code, space and books. */
val HomeSuggestions: List<Suggestion> = listOf(
    Suggestion("Why is the ocean salty when rivers aren't?", Icons.Outlined.Science),
    Suggestion("How do large language models actually work?", Icons.Outlined.Memory),
    Suggestion("Index funds vs. ETFs: what's the real difference?", Icons.Outlined.Savings),
    Suggestion("Plan a three-day food trip to Lisbon", Icons.Outlined.Flight),
    Suggestion("What really caused the fall of the Roman Empire?", Icons.Outlined.HistoryEdu),
    Suggestion("Kotlin coroutines vs. threads, explained simply", Icons.Outlined.Code),
    Suggestion("What has the James Webb telescope discovered so far?", Icons.Outlined.RocketLaunch),
    Suggestion("The best science fiction novels of the last decade", Icons.Outlined.AutoStories),
)
