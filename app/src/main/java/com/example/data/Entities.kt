package com.example.data

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "ir_remotes")
data class IrRemoteEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val sourceFileName: String,
    val createdAt: Long = System.currentTimeMillis(),
    val sortOrder: Int = 0,
)

@Entity(
    tableName = "ir_signals",
    foreignKeys = [
        ForeignKey(
            entity = IrRemoteEntity::class,
            parentColumns = ["id"],
            childColumns = ["remoteId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("remoteId")],
)
data class IrSignalEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val remoteId: Long,
    val displayName: String,
    val originalName: String,
    val type: String, // "parsed" oder "raw"
    val protocol: String? = null,
    val address: String? = null,
    val command: String? = null,
    val frequency: Int? = null,
    val dutyCycle: Float? = null,
    val rawData: String? = null,
    val repeatCount: Int = 1,
    val accentTag: String = "default",
    val roleOverride: String? = null,
    val sortOrder: Int = 0,
)

@Entity(tableName = "routines")
data class RoutineEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val enabled: Boolean = true,
    val hour: Int = 21,
    val minute: Int = 30,
    /** Bitmaske: Mo=1, Di=2, Mi=4, Do=8, Fr=16, Sa=32, So=64 (127 = täglich). */
    val daysOfWeekMask: Int = 127,
    /** 0 = feste Uhrzeit, >0 = Intervall in Minuten. */
    val intervalMinutes: Int = 0,
    /** Zufällige Zeitstreuung ± Minuten für Anwesenheitssimulation. */
    val jitterMinutes: Int = 0,
    /** Ausführungswahrscheinlichkeit in % (10–100). */
    val executionChancePercent: Int = 100,
    /** Profil-/Plan-Name (z. B. "Standard", "X-Mas", "Urlaub") zur Bündelung mehrerer Zeitfenster. */
    val profileName: String = "Standard",
    val lastTriggeredAt: Long = 0L,
    val createdAt: Long = System.currentTimeMillis(),
)

@Entity(
    tableName = "routine_steps",
    foreignKeys = [
        ForeignKey(
            entity = RoutineEntity::class,
            parentColumns = ["id"],
            childColumns = ["routineId"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = IrSignalEntity::class,
            parentColumns = ["id"],
            childColumns = ["signalId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("routineId"), Index("signalId")],
)
data class RoutineStepEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val routineId: Long,
    val signalId: Long,
    val delayAfterMs: Int = 500,
    /** Zufällige Streuung der Pause nach diesem Schritt in % (0–60). */
    val delayJitterPercent: Int = 0,
    val repeatCount: Int = 1,
    val stepOrder: Int = 0,
)

@Entity(tableName = "tx_logs")
data class TxLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val signalName: String,
    val remoteName: String,
    val source: String, // "APP", "API", "ROUTINE"
    val success: Boolean,
    val simulated: Boolean = false,
    val message: String,
    val timestamp: Long = System.currentTimeMillis(),
)

data class RoutineStepDisplay(
    val step: RoutineStepEntity,
    val signalName: String,
    val remoteName: String,
)

data class RoutineWithSteps(
    val routine: RoutineEntity,
    val steps: List<RoutineStepDisplay>,
)
