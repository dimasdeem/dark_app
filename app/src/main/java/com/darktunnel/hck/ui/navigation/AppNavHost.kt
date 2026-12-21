package com.darktunnel.hck.ui.navigation

import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.darktunnel.hck.R
import com.darktunnel.hck.model.TunnelProfile
import com.darktunnel.hck.ui.TunnelViewModel
import com.darktunnel.hck.ui.screens.HomeScreen
import com.darktunnel.hck.ui.screens.LogsScreen
import com.darktunnel.hck.ui.screens.ProfileEditorScreen
import com.darktunnel.hck.ui.screens.ProfilesScreen
import com.darktunnel.hck.ui.screens.SettingsScreen
import com.darktunnel.hck.ui.theme.Background
import com.darktunnel.hck.ui.theme.SurfaceDark
import com.darktunnel.hck.ui.theme.AccentBlue
import com.darktunnel.hck.ui.theme.TextSecondary

private data class BottomDestination(
    val route: String,
    val labelRes: Int,
    val icon: ImageVector
)

private val bottomDestinations = listOf(
    BottomDestination("home", R.string.nav_home, Icons.Filled.Home),
    BottomDestination("profiles", R.string.nav_profiles, Icons.Filled.Bolt),
    BottomDestination("logs", R.string.nav_logs, Icons.Filled.Description),
    BottomDestination("settings", R.string.nav_settings, Icons.Filled.Settings)
)

@Composable
fun AppNavHost(
    viewModel: TunnelViewModel,
    onToggleConnection: (TunnelProfile) -> Unit,
    isConnected: Boolean
) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route

    val showBottomBar = currentRoute in bottomDestinations.map { it.route }

    Scaffold(
        containerColor = Background,
        bottomBar = {
            if (showBottomBar) {
                NavigationBar(containerColor = SurfaceDark) {
                    bottomDestinations.forEach { dest ->
                        NavigationBarItem(
                            selected = currentRoute == dest.route,
                            onClick = {
                                navController.navigate(dest.route) {
                                    popUpTo(navController.graph.findStartDestination().id) {
                                        saveState = true
                                    }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            },
                            icon = { Icon(dest.icon, contentDescription = stringResource(dest.labelRes)) },
                            label = { Text(stringResource(dest.labelRes)) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = AccentBlue,
                                selectedTextColor = AccentBlue,
                                indicatorColor = Color(0xFF1B3A63),
                                unselectedIconColor = TextSecondary,
                                unselectedTextColor = TextSecondary
                            )
                        )
                    }
                }
            }
        }
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = "home",
            modifier = Modifier.padding(innerPadding)
        ) {
            composable("home") {
                HomeScreen(
                    viewModel = viewModel,
                    isConnected = isConnected,
                    onConnectClick = onToggleConnection,
                    onOpenProfiles = { navController.navigate("profiles") },
                    onEditProfile = { profile ->
                        navController.navigate("profile_editor/${profile.id}")
                    }
                )
            }
            composable("profiles") {
                ProfilesScreen(
                    viewModel = viewModel,
                    onAddProfile = {
                        navController.navigate("profile_editor/new")
                    },
                    onEditProfile = { profile ->
                        navController.navigate("profile_editor/${profile.id}")
                    },
                    onConnectClick = onToggleConnection
                )
            }
            composable("profile_editor/{profileId}") { entry ->
                val profileId = entry.arguments?.getString("profileId") ?: "new"
                ProfileEditorScreen(
                    viewModel = viewModel,
                    profileId = profileId,
                    onDone = { navController.popBackStack() }
                )
            }
            composable("logs") {
                LogsScreen(viewModel = viewModel)
            }
            composable("settings") {
                SettingsScreen(viewModel = viewModel)
            }
        }
    }
}
