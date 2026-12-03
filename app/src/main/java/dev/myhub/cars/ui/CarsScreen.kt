package dev.myhub.cars.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.myhub.MyHubApp
import dev.myhub.cars.CAR_PRESETS
import dev.myhub.cars.Car
import dev.myhub.cars.CarItem
import dev.myhub.cars.CarsState
import dev.myhub.core.Notifier
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

class CarsViewModel : ViewModel() {
    private val repo = MyHubApp.graph.cars
    val state: StateFlow<CarsState> = repo.state.stateIn(viewModelScope, SharingStarted.Eagerly, CarsState())

    init {
        viewModelScope.launch { runCatching { repo.checkReminders() } }
    }

    fun saveCar(car: Car) = viewModelScope.launch { repo.saveCar(car) }
    fun deleteCar(id: String) = viewModelScope.launch { repo.deleteCar(id) }
    fun saveItem(carId: String, item: CarItem) = viewModelScope.launch { repo.saveItem(carId, item) }
    fun deleteItem(carId: String, itemId: String) = viewModelScope.launch { repo.deleteItem(carId, itemId) }
    fun markDone(carId: String, itemId: String) = viewModelScope.launch { repo.markDone(carId, itemId) }
}

private val DATE_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM yyyy")

private fun urgencyColor(days: Long): Color = when {
    days < 0 -> Color(0xFFD64545)
    days <= 7 -> Color(0xFFE88A2E)
    days <= 30 -> Color(0xFFE6B933)
    else -> Color(0xFF2E9E5B)
}

private fun relative(days: Long): String = when {
    days < -1 -> "expired ${-days} days ago"
    days == -1L -> "expired yesterday"
    days == 0L -> "due today"
    days == 1L -> "tomorrow"
    days < 60 -> "in $days days"
    else -> "in ${days / 30} months"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CarsScreen(onBack: () -> Unit, vm: CarsViewModel = viewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    var editingCar by remember { mutableStateOf<Car?>(null) }
    var editingItem by remember { mutableStateOf<Pair<String, CarItem?>?>(null) } // carId to item (null = new)
    val context = LocalContext.current
    val askNotify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    fun ensureNotifications() {
        if (Build.VERSION.SDK_INT >= 33 && !Notifier.canNotify(context)) askNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    editingCar?.let { car ->
        CarDialog(
            car = car,
            isNew = state.cars.none { it.id == car.id },
            onSave = { vm.saveCar(it); editingCar = null },
            onDelete = { vm.deleteCar(car.id); editingCar = null },
            onDismiss = { editingCar = null },
        )
    }
    editingItem?.let { (carId, item) ->
        ItemDialog(
            item = item,
            onSave = { vm.saveItem(carId, it); editingItem = null; ensureNotifications() },
            onDelete = item?.let { { vm.deleteItem(carId, it.id); editingItem = null } },
            onDismiss = { editingItem = null },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Cars") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = { IconButton(onClick = { editingCar = Car(name = "") }) { Icon(Icons.Filled.Add, "Add car") } },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.padding(padding).fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (state.cars.isEmpty()) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            "Keep track of yearly car dates (insurance, inspection, vignette, tax…) and get reminders " +
                                "30 days, 7 days and 1 day before.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Button(onClick = { editingCar = Car(name = "") }) { Text("Add a car") }
                    }
                }
            }

            // Next few things coming up across all cars
            val upcoming = state.cars.flatMap { c -> c.items.map { c to it } }.sortedBy { it.second.due }.take(3)
            if (upcoming.isNotEmpty() && state.cars.size > 1) item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Coming up", style = MaterialTheme.typography.titleSmall)
                        upcoming.forEach { (car, it) ->
                            val d = it.daysLeft()
                            Text("${it.title} · ${car.name}: ${relative(d)}", color = if (d <= 7) urgencyColor(d) else Color.Unspecified)
                        }
                    }
                }
            }

            items(state.cars, key = { it.id }) { car ->
                CarCard(
                    car = car,
                    onEditCar = { editingCar = car },
                    onAddItem = { editingItem = car.id to null },
                    onEditItem = { editingItem = car.id to it },
                    onDone = { vm.markDone(car.id, it.id) },
                )
            }
        }
    }
}

@Composable
private fun CarCard(
    car: Car,
    onEditCar: () -> Unit,
    onAddItem: () -> Unit,
    onEditItem: (CarItem) -> Unit,
    onDone: (CarItem) -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(vertical = 8.dp)) {
            Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(car.name, style = MaterialTheme.typography.titleLarge)
                    car.plate?.takeIf { it.isNotBlank() }?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                IconButton(onClick = onEditCar) { Icon(Icons.Outlined.Edit, "Edit ${car.name}") }
            }
            if (car.items.isEmpty()) {
                Text(
                    "Nothing added yet.",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
            car.items.sortedBy { it.due }.forEach { item -> ItemRow(item, onEditItem, onDone) }
            TextButton(onClick = onAddItem, modifier = Modifier.padding(start = 8.dp)) { Text("+ Add date") }
        }
    }
}

@Composable
private fun ItemRow(item: CarItem, onEdit: (CarItem) -> Unit, onDone: (CarItem) -> Unit) {
    val days = item.daysLeft()
    val color = urgencyColor(days)
    Row(
        Modifier.fillMaxWidth().clickable { onEdit(item) }.padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(item.title, fontWeight = FontWeight.Medium)
            Text(
                "${item.dueDate.format(DATE_FMT)} · ${relative(days)}" +
                    if (item.intervalMonths != 12) " · every ${item.intervalMonths} mo" else "",
                style = MaterialTheme.typography.bodySmall,
                color = if (days <= 30) color else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            item.note?.takeIf { it.isNotBlank() }?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (days <= 60) {
            FilledTonalButton(onClick = { onDone(item) }, contentPadding = PaddingValues(horizontal = 12.dp)) { Text("Done ✓") }
        }
    }
}

@Composable
private fun CarDialog(car: Car, isNew: Boolean, onSave: (Car) -> Unit, onDelete: () -> Unit, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(car.name) }
    var plate by remember { mutableStateOf(car.plate ?: "") }
    var confirmDelete by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (isNew) "Add car" else "Edit car") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name, onValueChange = { name = it.take(30) }, singleLine = true,
                    label = { Text("Name (e.g. Golf)") },
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = plate, onValueChange = { plate = it.take(12) }, singleLine = true,
                    label = { Text("Plate (optional)") },
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (confirmDelete) Text("Tap Delete again to remove this car and all its dates.", color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(car.copy(name = name.trim(), plate = plate.trim().ifBlank { null })) }, enabled = name.isNotBlank()) {
                Text("Save")
            }
        },
        dismissButton = {
            Row {
                if (!isNew) TextButton(onClick = { if (confirmDelete) onDelete() else confirmDelete = true }) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun ItemDialog(item: CarItem?, onSave: (CarItem) -> Unit, onDelete: (() -> Unit)?, onDismiss: () -> Unit) {
    var title by remember { mutableStateOf(item?.title ?: "") }
    var due by remember { mutableStateOf(item?.dueDate ?: LocalDate.now().plusMonths(1)) }
    var months by remember { mutableStateOf((item?.intervalMonths ?: 12).toString()) }
    var note by remember { mutableStateOf(item?.note ?: "") }
    var picking by remember { mutableStateOf(false) }

    if (picking) {
        val pickerState = rememberDatePickerState(
            initialSelectedDateMillis = due.atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli(),
        )
        DatePickerDialog(
            onDismissRequest = { picking = false },
            confirmButton = {
                TextButton(onClick = {
                    pickerState.selectedDateMillis?.let { due = Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate() }
                    picking = false
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { picking = false }) { Text("Cancel") } },
        ) { DatePicker(state = pickerState) }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (item == null) "Add date" else "Edit") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (item == null) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        CAR_PRESETS.forEach { p ->
                            FilterChip(selected = title == p, onClick = { title = p }, label = { Text(p) })
                        }
                    }
                }
                OutlinedTextField(
                    value = title, onValueChange = { title = it.take(40) }, singleLine = true,
                    label = { Text("What") }, modifier = Modifier.fillMaxWidth(),
                )
                OutlinedButton(onClick = { picking = true }, modifier = Modifier.fillMaxWidth()) {
                    Text("Due / expires: ${due.format(DATE_FMT)}")
                }
                OutlinedTextField(
                    value = months, onValueChange = { v -> months = v.filter { it.isDigit() }.take(3) }, singleLine = true,
                    label = { Text("Repeats every (months)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = note, onValueChange = { note = it.take(80) }, singleLine = true,
                    label = { Text("Note (optional, e.g. insurer, price)") }, modifier = Modifier.fillMaxWidth(),
                )
                item?.history?.takeIf { it.isNotEmpty() }?.let { h ->
                    Text(
                        "Done before: " + h.take(3).joinToString(", ") { runCatching { LocalDate.parse(it).format(DATE_FMT) }.getOrDefault(it) },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val base = item ?: CarItem(title = "", due = due.toString())
                    onSave(base.copy(
                        title = title.trim(),
                        due = due.toString(),
                        intervalMonths = months.toIntOrNull()?.coerceIn(1, 120) ?: 12,
                        note = note.trim().ifBlank { null },
                    ))
                },
                enabled = title.isNotBlank(),
            ) { Text("Save") }
        },
        dismissButton = {
            Row {
                onDelete?.let { TextButton(onClick = it) { Text("Delete", color = MaterialTheme.colorScheme.error) } }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        },
    )
}
