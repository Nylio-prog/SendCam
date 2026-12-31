package com.nylio.sendcam

import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.nylio.sendcam.camera.Rewind
import com.nylio.sendcam.data.Library
import com.nylio.sendcam.ui.ClipScreen
import com.nylio.sendcam.ui.HomeScreen
import com.nylio.sendcam.ui.ImportScreen
import com.nylio.sendcam.ui.RecordScreen
import com.nylio.sendcam.ui.SendCamTheme
import com.nylio.sendcam.ui.SessionScreen
import com.nylio.sendcam.ui.SettingsScreen
import com.nylio.sendcam.ui.inChosenLanguage
import java.time.LocalDate

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Rewind.tidy(this)
        enableEdgeToEdge(SystemBarStyle.dark(0), SystemBarStyle.dark(0))
        setContent { SendCamTheme { Surface { App() } } }
    }

    override fun attachBaseContext(base: Context) = super.attachBaseContext(inChosenLanguage(base))

    override fun onStart() {
        super.onStart()
        Library.get(this).run { deleteOldAttempts(); copyLater() }
    }
}

@Composable
private fun App() {
    val context = LocalContext.current
    val library = Library.get(context)
    val sessions by library.sessions.collectAsStateWithLifecycle()
    val nav = rememberNavController()
    var importing by rememberSaveable { mutableStateOf(emptyList<Uri>()) }
    val startImport = { uris: List<Uri> -> importing = uris; nav.navigate("import") }
    val id = listOf(navArgument("id") { type = NavType.LongType })

    NavHost(nav, "home") {
        composable("home") {
            HomeScreen(
                sessions, onOpen = { nav.navigate("session/$it") },
                onNew = {
                    // An empty session of today is used again instead of piling up
                    val new = sessions?.find { it.isEmpty && it.date == LocalDate.now() }?.id ?: library.newSession()
                    nav.navigate("session/$new"); nav.navigate("record/$new") },
                onContinue = { nav.navigate("session/$it"); nav.navigate("record/$it") },
                onImport = startImport, onSettings = { nav.navigate("settings") },
            )
        }
        composable("settings") { SettingsScreen(library) { nav.popBackStack() } }
        composable("session/{id}", id) { entry ->
            val list = sessions ?: return@composable
            val session = list.find { it.id == entry.arguments!!.getLong("id") }
            if (session == null) LaunchedEffect(Unit) { nav.popBackStack("home", false) }
            else SessionScreen(
                session, library, onBack = { nav.popBackStack("home", false) }, onRecord = { nav.navigate("record/${session.id}") },
                onClip = { nav.navigate("clip/$it") }, onImport = startImport,
            )
        }
        composable("record/{id}", id) { entry -> RecordScreen(entry.arguments!!.getLong("id"), onTrim = { nav.navigate("clip/$it") }) { nav.popBackStack() } }
        composable("clip/{id}", id) { entry ->
            val list = sessions ?: return@composable
            val clip = list.flatMap { it.clips }.find { it.id == entry.arguments!!.getLong("id") }
            // It may be an old attempt that was just deleted
            if (clip == null) LaunchedEffect(Unit) { nav.popBackStack("clip/{id}", true) }
            else ClipScreen(clip, list, library) { nav.popBackStack() }
        }
        composable("import") {
            val list = sessions ?: return@composable
            ImportScreen(importing, list, library) { target ->
                nav.popBackStack("home", false)
                if (target != null) nav.navigate("session/$target")
            }
        }
    }
}
