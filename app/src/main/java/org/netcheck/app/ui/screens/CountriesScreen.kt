package org.netcheck.app.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import org.netcheck.app.core.CountryUse
import org.netcheck.app.core.Graph
import org.netcheck.app.ui.Empty
import org.netcheck.app.ui.Icons
import org.netcheck.app.ui.Line
import org.netcheck.app.ui.Section
import org.netcheck.app.ui.SwitchLine
import org.netcheck.app.ui.Tile
import org.netcheck.app.ui.theme.Net

@Composable
fun CountriesScreen() {
    val countries by Graph.store.countries.collectAsStateWithLifecycle(null)
    val (notFree, others) = remember(countries) {
        countries.orEmpty().sortedByDescending { it.bytes }.partition { it.notFree }
    }
    val loaded = countries ?: return
    LazyColumn(Modifier.fillMaxSize()) {
        if (loaded.isEmpty()) item { Empty("No countries yet", "Countries appear here when apps connect to them.") }
        else item {
            Text(
                "Turn a country off to stop every app from reaching it.",
                Modifier.padding(start = 16.dp, top = 12.dp, end = 16.dp), Net.c.mute, style = Net.small,
            )
        }
        group("Rated not free", notFree)
        group("Other countries", others)
    }
}

private fun LazyListScope.group(title: String, countries: List<CountryUse>) {
    if (countries.isEmpty()) return
    item { Section(title) }
    items(countries, key = { it.code }) { CountryLine(it) }
}

@Composable
private fun CountryLine(country: CountryUse) {
    val scope = LocalLifecycleOwner.current.lifecycleScope
    val sub = if (country.connections == 0) "No connections"
    else "${counted(country.apps, "app", "apps")}, ${bytes(LocalContext.current, country.bytes)}"
    // No switch here, because blocking unknown servers would also stop the list downloads that identify them.
    if (country.code == UNKNOWN_COUNTRY) Line("Unknown", sub = sub, left = {
        Box(Modifier.size(40.dp), Alignment.Center) { Icon(Icons.Globe, null, tint = Net.c.mute) }
    })
    else SwitchLine(country.name, country.allowed, sub, left = { Tile(country.code) }) {
        scope.launch { Graph.store.setCountryAllowed(country.code, it) }
    }
}
