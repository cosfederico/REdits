package com.redits

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.redits.ui.REditsTheme
import com.redits.ui.Tone

private val tabs = listOf(
    "Projects" to Icons.Rounded.Movie,
    "Library" to Icons.Rounded.LibraryMusic,
    "Settings" to Icons.Rounded.Settings,
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            REditsTheme {
                var tab by rememberSaveable { mutableIntStateOf(0) }
                Scaffold(bottomBar = {
                    NavigationBar(containerColor = Tone.Bg) {
                        tabs.forEachIndexed { i, (name, icon) ->
                            NavigationBarItem(tab == i, { tab = i }, { Icon(icon, null) }, label = { Text(name) })
                        }
                    }
                }) { pad ->
                    Box(Modifier.fillMaxSize().padding(pad), Alignment.Center) { Text(tabs[tab].first) }
                }
            }
        }
    }
}
