package com.itsluminous.samaroh.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.navigation.NavGraph
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * ADR-119: a reset moved the graph's start destination (saved state); a rebuilt graph (activity
 * recreation) re-applies it, so the bar's tab switch keeps popping back to the landing tab.
 */
@RunWith(RobolectricTestRunner::class)
class StableNavGraphStartTest {
    @get:Rule
    val compose = createComposeRule()

    private fun build(currentStart: String?): NavGraph {
        var graph: NavGraph? = null
        compose.setContent {
            val navController = rememberNavController()
            graph =
                rememberStableNavGraph(navController, "booking", currentStart?.let { mutableStateOf(it) }) {
                    composable("booking") { Text("booking") }
                    composable("expenses") { Text("expenses") }
                }
        }
        compose.waitForIdle()
        return graph!!
    }

    @Test
    fun `a moved start destination is re-applied when the graph is rebuilt`() {
        assertThat(build(currentStart = "expenses").startDestinationRoute).isEqualTo("expenses")
    }

    @Test
    fun `without a moved start the graph keeps its first start destination`() {
        assertThat(build(currentStart = null).startDestinationRoute).isEqualTo("booking")
    }
}
