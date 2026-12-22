package com.example.qrnavigationapp

import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.example.qrnavigationapp.data.SyncState

@Composable
fun QrNavApp(
    container: AppContainer,
    pendingQr: MutableState<PendingQr?>
) {
    val navController = rememberNavController()
    val session = container.session
    val startDestination = if (session.isLoggedIn) "main" else "login"
    val userName: () -> String = { session.userName.ifBlank { "Студент" } }

    fun logout() {
        session.logout()
        container.catalog.refreshViewed()
        navController.navigate("login") {
            popUpTo("main") { inclusive = true }
        }
    }

    fun openLabList() {
        navController.navigate("main") {
            popUpTo("main") { inclusive = false }
            launchSingleTop = true
        }
    }

    fun routeForRawQr(raw: String): String? = when (val target = parseQrContent(raw)) {
        is QrTarget.LabId -> "pdf/${target.id}"
        is QrTarget.PdfUrl -> "pdf/${container.catalog.registerUrl(target.url).id}"
        null -> null
    }

    val pending = pendingQr.value
    LaunchedEffect(pending) {
        val raw = pending?.raw ?: return@LaunchedEffect
        if (!session.isLoggedIn) return@LaunchedEffect
        pendingQr.value = null
        routeForRawQr(raw)?.let { route ->
            navController.navigate(route) { launchSingleTop = true }
        }
    }

    NavHost(navController = navController, startDestination = startDestination) {

        composable("login") {
            LoginScreen(
                container = container,
                onLoggedIn = {
                    container.catalog.refreshViewed()
                    val raw = pendingQr.value?.raw
                    pendingQr.value = null
                    navController.navigate("main") {
                        popUpTo("login") { inclusive = true }
                    }
                    raw?.let { r ->
                        routeForRawQr(r)?.let { route -> navController.navigate(route) }
                    }
                }
            )
        }

        composable("main") {
            val labs by container.catalog.labs.collectAsState()
            val viewed by container.catalog.viewed.collectAsState()
            val sync by container.catalog.sync.collectAsState()
            val context = LocalContext.current

            LaunchedEffect(Unit) { container.catalog.sync() }
            LaunchedEffect(sync) {
                val s = sync
                if (s is SyncState.Error) {
                    Toast.makeText(
                        context,
                        "Не удалось обновить методички (${s.message})",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }

            AppScaffold(
                userName = userName(),
                showProgress = sync is SyncState.Running,
                onLogout = { logout() },
                onSearch = { navController.navigate("search") },
                onRecent = { openLabList() },
                onAiAssistant = { navController.navigate("picker") },
                onScan = { navController.navigate("scanner") }
            ) { padding ->
                val viewedLabs = remember(labs, viewed) {
                    labs.filter { viewed.containsKey(it.id) }
                        .sortedByDescending { viewed[it.id] ?: 0L }
                }
                MainContent(
                    labs = viewedLabs,
                    viewed = viewed,
                    contentPadding = padding,
                    onOpen = { navController.navigate("pdf/${it.id}") },
                    onAi = { navController.navigate("chat/${it.id}") },
                    onRename = { lab, newTitle -> container.catalog.rename(lab.id, newTitle) }
                )
            }
        }

        composable("search") {
            val labs by container.catalog.labs.collectAsState()
            val viewed by container.catalog.viewed.collectAsState()

            AppScaffold(
                userName = userName(),
                onLogout = { logout() },
                onSearch = { navController.popBackStack() },
                onRecent = { openLabList() },
                onAiAssistant = { navController.navigate("picker") },
                onScan = { navController.navigate("scanner") }
            ) { padding ->
                SearchContent(
                    labs = labs,
                    viewed = viewed,
                    contentPadding = padding,
                    onOpen = { navController.navigate("pdf/${it.id}") },
                    onAi = { navController.navigate("chat/${it.id}") },
                    onRename = { lab, newTitle -> container.catalog.rename(lab.id, newTitle) }
                )
            }
        }

        composable("picker") {
            val labs by container.catalog.labs.collectAsState()
            val viewed by container.catalog.viewed.collectAsState()

            AppScaffold(
                userName = userName(),
                onLogout = { logout() },
                onSearch = { navController.navigate("search") },
                onRecent = { openLabList() },
                onAiAssistant = { },
                onScan = { navController.navigate("scanner") }
            ) { padding ->
                AiPickerContent(
                    labs = labs,
                    viewed = viewed,
                    contentPadding = padding,
                    onOpen = { navController.navigate("pdf/${it.id}") },
                    onAi = { navController.navigate("chat/${it.id}") },
                    onRename = { lab, newTitle -> container.catalog.rename(lab.id, newTitle) }
                )
            }
        }

        composable("scanner") {
            ScannerContent(
                onQrDetected = { raw ->
                    when (val target = parseQrContent(raw)) {
                        is QrTarget.LabId -> {
                            navController.navigate("pdf/${target.id}") {
                                popUpTo("scanner") { inclusive = true }
                            }
                        }
                        is QrTarget.PdfUrl -> {
                            val lab = container.catalog.registerUrl(target.url)
                            navController.navigate("pdf/${lab.id}") {
                                popUpTo("scanner") { inclusive = true }
                            }
                        }
                        null -> {
                            Toast.makeText(
                                navController.context,
                                "Это не ссылка на методичку (нужен QR с https-ссылкой на PDF)",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                }
            )
        }

        composable(
            route = "pdf/{id}",
            arguments = listOf(navArgument("id") { type = NavType.StringType })
        ) { entry ->
            val id = entry.arguments?.getString("id")
            val labs by container.catalog.labs.collectAsState()
            val lab = labs.firstOrNull { it.id == id }

            AppScaffold(
                userName = userName(),
                showScanFab = false,
                onLogout = { logout() },
                onSearch = { navController.navigate("search") },
                onRecent = { openLabList() },
                onAiAssistant = { navController.navigate("picker") },
                onScan = { navController.navigate("scanner") }
            ) { padding ->
                PdfContent(
                    lab = lab,
                    container = container,
                    contentPadding = padding,
                    onOpenChat = { navController.navigate("chat/$id") }
                )
            }
        }

        composable(
            route = "chat/{id}",
            arguments = listOf(navArgument("id") { type = NavType.StringType })
        ) { entry ->
            val id = entry.arguments?.getString("id")
            val labs by container.catalog.labs.collectAsState()
            val lab = labs.firstOrNull { it.id == id }

            AppScaffold(
                userName = userName(),
                showScanFab = false,
                onLogout = { logout() },
                onSearch = { navController.navigate("search") },
                onRecent = { openLabList() },
                onAiAssistant = { },
                onScan = { navController.navigate("scanner") }
            ) { padding ->
                ChatContent(
                    lab = lab,
                    container = container,
                    contentPadding = padding
                )
            }
        }
    }
}

sealed interface QrTarget {
    data class LabId(val id: String) : QrTarget

    data class PdfUrl(val url: String) : QrTarget
}

fun parseQrContent(raw: String): QrTarget? {
    val trimmed = raw.trim()
    return when {
        trimmed.startsWith("qrtpu://lab/") ->
            QrTarget.LabId(
                trimmed.removePrefix("qrtpu://lab/")
                    .substringBefore('/')
                    .substringBefore('?')
                    .takeIf { it.isNotBlank() } ?: return null
            )

        trimmed.startsWith("intent://") ->
            QrTarget.LabId(
                trimmed.substringAfter("intent://")
                    .substringBefore('#')
                    .substringAfter("lab/")
                    .substringBefore('/')
                    .substringBefore('?')
                    .takeIf { it.isNotBlank() } ?: return null
            )

        trimmed.matches(Regex("[0-9a-fA-F]{8}")) -> QrTarget.LabId(trimmed.lowercase())

        trimmed.startsWith("http://") || trimmed.startsWith("https://") -> {
            val url = trimmed.substringBefore('#')
            val withoutQuery = url.substringBefore('?')
            if (withoutQuery.endsWith(".pdf", ignoreCase = true)) QrTarget.PdfUrl(url) else null
        }

        else -> Regex("/lab/([0-9a-zA-Z_-]{1,64})(?:/|$|\\?)")
            .find(trimmed)
            ?.groupValues?.get(1)
            ?.let { QrTarget.LabId(it) }
    }
}
