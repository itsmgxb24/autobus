package pl.ruby.lubiechowlabs.autobus.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import pl.ruby.lubiechowlabs.autobus.data.FleetPhotos
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import pl.ruby.lubiechowlabs.autobus.R
import pl.ruby.lubiechowlabs.autobus.data.FleetResult
import pl.ruby.lubiechowlabs.autobus.data.WalbrzychFleet
import java.time.Year

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VehicleProfileScreen(number: Int, trip: String, onBack: () -> Unit) {
    val directory = LocalContext.current.filesDir
    var request by remember(number) { mutableIntStateOf(0) }
    var result by remember(number) { mutableStateOf<FleetResult?>(null) }
    var loading by remember(number) { mutableStateOf(true) }
    LaunchedEffect(number, request) {
        loading = true
        result = WalbrzychFleet.find(directory, number, request > 0)
        loading = false
    }
    val bus = result?.vehicle
    Scaffold(topBar = {
        CenterAlignedTopAppBar(
            title = { Text("Pojazd nr " + (bus?.number ?: number)) },
            navigationIcon = {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Wróć") }
            },
        )
    }) { padding ->
        Column(
            Modifier.padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            key(number, request) {
                VehiclePhoto(number, bus?.number, loading)
            }
            Text(trip, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (result?.offline == true) Text("Nie udało się odświeżyć bazy. Wyświetlam zapisane dane.")
            if (bus != null) {
                Text(bus.model, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text("Numer boczny " + bus.number, style = MaterialTheme.typography.bodyMedium)
                val year = bus.year?.let {
                    val age = Year.now().value - it
                    val unit = when {
                        age == 1 -> "rok"
                        age % 10 in 2..4 && age % 100 !in 12..14 -> "lata"
                        else -> "lat"
                    }
                    if (age > 0) "$it · $age $unit" else it.toString()
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Fact(Icons.Default.DateRange, "Rok produkcji", year)
                    Fact(Icons.Default.LocalGasStation, "Napęd", when (bus.drive) {
                        "wodór" -> "Wodorowy"
                        "diesel" -> "Diesel"
                        else -> bus.drive
                    })
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Fact(Icons.Default.Badge, "Nr rejestracyjny", bus.plate)
                    Fact(Icons.Default.Business, "Operator", bus.operatorName)
                }
                Text("Wyposażenie", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Equipment(Icons.Default.AcUnit, "Klimatyzacja", bus.ac)
                Equipment(Icons.Default.Usb, "Porty USB", bus.usb)
                Equipment(Icons.Default.Wifi, "Wi-Fi", bus.wifi)
            } else if (!loading) {
                Text(if (result == null) "Nie udało się pobrać danych pojazdu."
                    else "Brak aktywnego wpisu dla pojazdu nr $number w bazie taboru.")
            }
            if (!loading && (bus == null || result?.offline == true)) {
                OutlinedButton(onClick = { request++ }) { Text("Spróbuj ponownie") }
            }
        }
    }
}

@Composable
private fun RowScope.Fact(icon: ImageVector, label: String, value: String?) {
    Surface(Modifier.weight(1f), shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.primaryContainer) {
        Row(Modifier.padding(12.dp).heightIn(min = 46.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(icon, null)
            Column {
                Text(label, style = MaterialTheme.typography.labelSmall)
                Text(value ?: "Brak danych", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun Equipment(icon: ImageVector, label: String, available: Boolean?) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
        Text(label, Modifier.weight(1f).padding(horizontal = 10.dp))
        Text(when (available) {
            true -> "Tak"
            false -> "Nie"
            null -> "Brak danych"
        }, color = if (available == true) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
    }
    HorizontalDivider()
}

internal val vehiclePhotoScale = ContentScale.Crop

@Composable
private fun VehiclePhoto(number: Int, displayNumber: String?, fleetLoading: Boolean) {
    val cache = LocalContext.current.cacheDir
    var photo by remember { mutableStateOf<BitmapPainter?>(null) }
    var checking by remember { mutableStateOf(true) }
    LaunchedEffect(fleetLoading, displayNumber) {
        if (fleetLoading) return@LaunchedEffect
        val bitmap = FleetPhotos.load(cache, number, displayNumber)
        photo = bitmap?.let { BitmapPainter(it.asImageBitmap()) }
        checking = false
    }
    Surface(
        modifier = Modifier.fillMaxWidth().aspectRatio(1.86f),
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Box(contentAlignment = Alignment.Center) {
            if (checking) {
                CircularProgressIndicator()
            } else {
                Image(
                    painter = photo ?: painterResource(R.drawable.placeholder_b),
                    contentDescription = if (photo == null) "Zdjęcie poglądowe autobusu"
                        else "Pojazd nr " + (displayNumber ?: number),
                    modifier = Modifier.matchParentSize(),
                    contentScale = vehiclePhotoScale,
                )
                if (photo == null) {
                    Surface(
                        modifier = Modifier.align(Alignment.BottomEnd).padding(12.dp),
                        shape = MaterialTheme.shapes.extraLarge,
                        color = MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.9f),
                        contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                    ) {
                        Text("Zdjęcie poglądowe", Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
}
