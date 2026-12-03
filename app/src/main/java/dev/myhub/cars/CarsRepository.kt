package dev.myhub.cars

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.myhub.core.Notifier
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.UUID

/** Something that has to be done again every N months (insurance, inspection, vignette…). */
@Serializable
data class CarItem(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    /** Next due / expiry date, yyyy-MM-dd */
    val due: String,
    val intervalMonths: Int = 12,
    val note: String? = null,
    /** Dates it was marked done, newest first */
    val history: List<String> = emptyList(),
) {
    val dueDate: LocalDate get() = LocalDate.parse(due)
    fun daysLeft(today: LocalDate = LocalDate.now()): Long = ChronoUnit.DAYS.between(today, dueDate)
}

@Serializable
data class Car(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val plate: String? = null,
    val items: List<CarItem> = emptyList(),
)

@Serializable
data class CarsState(
    val cars: List<Car> = emptyList(),
    /** "itemId|due" -> smallest reminder stage already sent (30, 7, 1, 0) */
    val sentReminders: Map<String, Int> = emptyMap(),
)

/** Common yearly things for a car in Bulgaria. */
val CAR_PRESETS = listOf(
    "Civil liability (ГО)",
    "Annual inspection (ГТП)",
    "Vignette",
    "Casco",
    "Vehicle tax",
    "Oil service",
    "Tyre change",
    "Fire extinguisher / first aid kit",
)

private val Context.carsStore by preferencesDataStore(name = "cars")
private val CarsJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

class CarsRepository(private val context: Context) {
    private val key = stringPreferencesKey("state")

    private fun decode(raw: String?): CarsState =
        raw?.let { runCatching { CarsJson.decodeFromString(CarsState.serializer(), it) }.getOrNull() } ?: CarsState()

    val state: Flow<CarsState> = context.carsStore.data.map { decode(it[key]) }

    suspend fun current(): CarsState = state.first()

    private suspend fun update(transform: (CarsState) -> CarsState) {
        context.carsStore.edit { it[key] = CarsJson.encodeToString(CarsState.serializer(), transform(decode(it[key]))) }
    }

    suspend fun exportRaw(): String = CarsJson.encodeToString(CarsState.serializer(), current())
    suspend fun importRaw(raw: String) {
        val restored = CarsJson.decodeFromString(CarsState.serializer(), raw)
        context.carsStore.edit { it[key] = CarsJson.encodeToString(CarsState.serializer(), restored) }
    }

    private fun CarsState.mapCar(carId: String, f: (Car) -> Car) = copy(cars = cars.map { if (it.id == carId) f(it) else it })

    suspend fun saveCar(car: Car) = update { s ->
        if (s.cars.any { it.id == car.id }) s.mapCar(car.id) { car.copy(items = it.items) } else s.copy(cars = s.cars + car)
    }

    suspend fun deleteCar(carId: String) = update { s -> s.copy(cars = s.cars.filterNot { it.id == carId }) }

    suspend fun saveItem(carId: String, item: CarItem) {
        update { s ->
            s.mapCar(carId) { c ->
                if (c.items.any { it.id == item.id }) c.copy(items = c.items.map { if (it.id == item.id) item.copy(history = it.history) else it })
                else c.copy(items = c.items + item)
            }
        }
        checkReminders()
    }

    suspend fun deleteItem(carId: String, itemId: String) = update { s ->
        s.mapCar(carId) { c -> c.copy(items = c.items.filterNot { it.id == itemId }) }
    }

    /**
     * Marks an item as done today and moves its due date forward by its interval.
     * Renewing early continues from the old due date (like insurance does);
     * if it had already lapsed, the new period starts today.
     */
    suspend fun markDone(carId: String, itemId: String) = update { s ->
        val today = LocalDate.now()
        s.mapCar(carId) { c ->
            c.copy(items = c.items.map { item ->
                if (item.id != itemId) item else {
                    val base = if (item.dueDate.isBefore(today)) today else item.dueDate
                    item.copy(
                        due = base.plusMonths(item.intervalMonths.toLong().coerceAtLeast(1)).toString(),
                        history = listOf(today.toString()) + item.history.take(19),
                    )
                }
            })
        }
    }

    /** Phone reminders 30, 7 and 1 day(s) before, and on the day / when overdue. Each fires once. */
    suspend fun checkReminders() {
        val s = current()
        val today = LocalDate.now()
        val fmt = DateTimeFormatter.ofPattern("d MMM")
        val sent = mutableMapOf<String, Int>()
        val live = mutableSetOf<String>()
        for (car in s.cars) for (item in car.items) {
            val markerKey = "${item.id}|${item.due}"
            live += markerKey
            val days = item.daysLeft(today)
            val stage = when {
                days <= 0 -> 0
                days <= 1 -> 1
                days <= 7 -> 7
                days <= 30 -> 30
                else -> continue
            }
            if (stage >= (s.sentReminders[markerKey] ?: Int.MAX_VALUE)) continue
            val what = "${item.title} · ${car.name}"
            val text = when {
                days < 0 -> "Expired ${-days} day${if (days == -1L) "" else "s"} ago (${item.dueDate.format(fmt)})."
                days == 0L -> "Due today (${item.dueDate.format(fmt)})."
                days == 1L -> "Due tomorrow (${item.dueDate.format(fmt)})."
                else -> "Due in $days days, on ${item.dueDate.format(fmt)}."
            }
            Notifier.reminder(context, markerKey.hashCode(), what, text)
            sent[markerKey] = stage
        }
        if (sent.isNotEmpty() || s.sentReminders.keys.any { it !in live }) {
            update { st -> st.copy(sentReminders = st.sentReminders.filterKeys { it in live } + sent) }
        }
    }
}
