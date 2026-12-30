package com.redits

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.lifecycleScope
import com.redits.data.Finder
import com.redits.data.Store
import com.redits.music.SongPlayer
import com.redits.ui.DownloadedDialog
import com.redits.ui.HomeScreen
import com.redits.ui.MiniPlayer
import com.redits.ui.MusicBrowser
import com.redits.ui.REditsTheme
import com.redits.ui.SettingsScreen
import com.redits.ui.Tone
import com.redits.ui.UpdateDialog
import com.redits.ui.editor.EditorScreen
import com.redits.work.Jobs
import com.redits.work.Updates
import kotlinx.coroutines.launch

private val tabs = listOf(
    "Projects" to Icons.Rounded.Movie,
    "Library" to Icons.Rounded.LibraryMusic,
    "Settings" to Icons.Rounded.Settings,
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(SystemBarStyle.dark(0), SystemBarStyle.dark(0))
        setContent {
            REditsTheme {
                var tab by rememberSaveable { mutableIntStateOf(0) }
                var project by rememberSaveable { mutableStateOf<String?>(null) }
                val errors = remember { SnackbarHostState() }
                LaunchedEffect(Unit) { Jobs.errors.collect { errors.showSnackbar(it) } }

                // Asked when the first long task starts, the moment a notification makes sense
                val jobs by Jobs.running.collectAsState()
                val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
                LaunchedEffect(jobs.isNotEmpty()) { if (jobs.isNotEmpty() && Build.VERSION.SDK_INT >= 33) ask.launch(Manifest.permission.POST_NOTIFICATIONS) }

                LaunchedEffect(project) { if (project != null) SongPlayer.stop() }
                LifecycleEventEffect(Lifecycle.Event.ON_STOP) { SongPlayer.pause() }
                LifecycleEventEffect(Lifecycle.Event.ON_START) { lifecycleScope.launch { Updates.checkWhenDue() } }
                // Files may have been deleted or brought back meanwhile, also in a split screen
                LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { lifecycleScope.launch { Finder.check(applicationContext) } }

                Box(Modifier.fillMaxSize()) {
                    val open = remember(project) { project?.let(Store::project) }
                    if (open != null) EditorScreen(open) { project = null }
                    else Scaffold(containerColor = Tone.Bg, bottomBar = {
                        Column {
                            MiniPlayer()
                            NavigationBar(containerColor = Tone.Bg) {
                                tabs.forEachIndexed { i, (name, icon) ->
                                    NavigationBarItem(tab == i, { tab = i }, { Icon(icon, null) }, label = { Text(name) })
                                }
                            }
                        }
                    }) { pad ->
                        val m = Modifier.padding(pad)
                        when (tab) {
                            0 -> HomeScreen(m) { project = it }
                            1 -> MusicBrowser(m.padding(top = 12.dp))
                            else -> SettingsScreen(m)
                        }
                        DownloadedDialog { project = it }
                        UpdateDialog()
                    }
                    SnackbarHost(errors, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 84.dp)) { d ->
                        androidx.compose.material3.Snackbar(d, containerColor = Tone.Raised, contentColor = Color.White)
                    }
                }
            }
        }
    }
}
