package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.AppDatabase
import com.example.data.AppSettings
import com.example.data.IrRepository
import com.example.ir.FlipperIrParser
import com.example.ir.IrTransmitter
import com.example.server.MqttRemoteControl
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class MqttRemoteControlTest {

    private lateinit var db: AppDatabase
    private lateinit var repo: IrRepository
    private val baseTopic = "irbridge/s5mini"

    @Before
    fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val settings = AppSettings(ctx)
        repo = IrRepository(db, IrTransmitter(ctx), settings)
        runBlocking {
            repo.importIrContent(
                remoteName = FlipperIrParser.SAMPLE_REMOTE6_NAME,
                fileName = FlipperIrParser.SAMPLE_REMOTE6_FILE,
                content = FlipperIrParser.SAMPLE_REMOTE6_CONTENT,
            )
        }
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun remotePlanPresetCloneBatchEditActivateAndDelete() = runBlocking {
        // 1. Preset X-Mas laden (12 exakte Routinen)
        val load = MqttRemoteControl.handleManagementCommand(
            rel = "plans/load_preset",
            payload = """{"preset":"X-Mas","replace":true,"pause_others":true,"request_id":"r1"}""",
            baseTopic = baseTopic,
            repository = repo,
        )
        assertTrue(load.handled && load.ok)
        assertEquals("r1", load.requestId)
        assertTrue(load.needsDiscoverySync && load.needsReschedule)
        assertEquals(12, repo.getAllRoutines().size)

        // 2. Plan klonen (standardmäßig pausiert)
        val clone = MqttRemoteControl.handleManagementCommand(
            rel = "plan/x_mas/clone",
            payload = """{"target":"X-Mas Urlaub","enabled":false}""",
            baseTopic = baseTopic,
            repository = repo,
        )
        assertTrue(clone.ok)
        assertEquals(24, repo.getAllRoutines().size)
        assertEquals(12, repo.getAllRoutines().count { it.profileName == "X-Mas Urlaub" && !it.enabled })

        // 3. Batch-Edit: exakte Verschiebung ohne Rundung! (-15 min, +5 min jitter, -5% chance)
        val snackBefore = repo.getAllRoutines().first { it.profileName == "X-Mas Urlaub" && it.name == "Nacht-Snack-Check" }
        assertEquals(4, snackBefore.hour)
        assertEquals(35, snackBefore.minute)
        assertEquals(40, snackBefore.jitterMinutes)
        assertEquals(30, snackBefore.executionChancePercent)

        val edit = MqttRemoteControl.handleManagementCommand(
            rel = "plan/x_mas_urlaub/edit",
            payload = """{"new_name":"Winter","time_shift_minutes":-15,"jitter_delta_minutes":3,"chance_delta_percent":-5}""",
            baseTopic = baseTopic,
            repository = repo,
        )
        assertTrue(edit.ok)
        assertTrue(edit.needsDiscoverySync)
        val snackAfter = repo.getAllRoutines().first { it.profileName == "Winter" && it.name == "Nacht-Snack-Check" }
        assertEquals(4, snackAfter.hour)
        assertEquals(20, snackAfter.minute)
        assertEquals(43, snackAfter.jitterMinutes)
        assertEquals(25, snackAfter.executionChancePercent)

        // 4. Nur Winter aktivieren
        val act = MqttRemoteControl.handleManagementCommand(
            rel = "plans/activate_only",
            payload = "Winter",
            baseTopic = baseTopic,
            repository = repo,
        )
        assertTrue(act.ok)
        assertEquals("Winter", MqttRemoteControl.activePlanLabel(repo.getAllRoutines()))
        assertTrue(repo.getAllRoutines().filter { it.profileName == "X-Mas" }.none { it.enabled })

        // 5. Simulation eines Zufalls-Tags per MQTT
        val sim = MqttRemoteControl.handleManagementCommand(
            rel = "plan/winter/simulate",
            payload = """{"day":"Fr","seed":42}""",
            baseTopic = baseTopic,
            repository = repo,
        )
        assertTrue(sim.ok)
        assertEquals("state/simulation", sim.publishes.first().relativeTopic)
        assertEquals(4, sim.data?.optInt("total_slots"))

        // 6. Export eines Plans als importierbares JSON
        val exp = MqttRemoteControl.handleManagementCommand(
            rel = "plan/winter/export",
            payload = "",
            baseTopic = baseTopic,
            repository = repo,
        )
        assertTrue(exp.ok)
        val exportedPayload = exp.publishes.first { it.relativeTopic == "state/plans/winter" }.payload
        assertEquals("Winter", JSONObject(exportedPayload).getString("profile"))
        assertEquals(12, JSONObject(exportedPayload).getJSONArray("routines").length())

        // 7. Plan löschen
        val del = MqttRemoteControl.handleManagementCommand(
            rel = "plan/winter/delete",
            payload = "",
            baseTopic = baseTopic,
            repository = repo,
        )
        assertTrue(del.ok)
        assertEquals(12, repo.getAllRoutines().size)
    }

    @Test
    fun remoteRoutinePatchSingleFieldsAndStepEditingPreserveExactValues() = runBlocking {
        // Routine per MQTT anlegen
        val create = MqttRemoteControl.handleManagementCommand(
            rel = "routines/create",
            payload = """
            {
              "name": "Abend Test",
              "profile": "Alltag",
              "hour": 17,
              "minute": 23,
              "days": ["Mo", "Fr"],
              "jitter_minutes": 55,
              "execution_chance": 75,
              "steps": [
                { "button": "An", "delay_seconds": 2, "repeat": 2 },
                { "button": "Blau", "delay_minutes": 65, "delay_jitter_percent": 55, "repeat": 1 },
                { "button": "Aus", "delay_ms": 0, "repeat": 2 }
              ]
            }
            """.trimIndent(),
            baseTopic = baseTopic,
            repository = repo,
        )
        assertTrue(create.ok)
        val rtId = create.data!!.getJSONArray("routine_ids").getLong(0)

        // PATCH nur Zeit & Plan (andere Felder müssen exakt erhalten bleiben!)
        val patch = MqttRemoteControl.handleManagementCommand(
            rel = "rt/$rtId/set",
            payload = """{"time":"18:07","profile":"Spezial"}""",
            baseTopic = baseTopic,
            repository = repo,
        )
        assertTrue(patch.ok)
        var rt = repo.getRoutineById(rtId)!!
        assertEquals(18, rt.hour)
        assertEquals(7, rt.minute)
        assertEquals("Spezial", rt.profileName)
        assertEquals(55, rt.jitterMinutes)
        assertEquals(75, rt.executionChancePercent)

        // Einzelfeld-Topics
        assertTrue(MqttRemoteControl.handleManagementCommand("rt/$rtId/jitter", "58", baseTopic, repo).ok)
        assertTrue(MqttRemoteControl.handleManagementCommand("rt/$rtId/chance", "65", baseTopic, repo).ok)
        assertTrue(MqttRemoteControl.handleManagementCommand("rt/$rtId/days", "Di,Do", baseTopic, repo).ok)
        rt = repo.getRoutineById(rtId)!!
        assertEquals(58, rt.jitterMinutes)
        assertEquals(65, rt.executionChancePercent)
        assertEquals(2 or 8, rt.daysOfWeekMask)

        // Einzelnen Schritt exakt PATCHen (Index 1 -> 14 Min, ±50 %, 3×)
        assertTrue(
            MqttRemoteControl.handleManagementCommand(
                "rt/$rtId/steps/1/set",
                """{"delay_minutes":14,"delay_jitter_percent":50,"repeat":3}""",
                baseTopic,
                repo,
            ).ok
        )
        var steps = repo.getStepsForRoutine(rtId)
        assertEquals(14 * 60_000, steps[1].delayAfterMs)
        assertEquals(50, steps[1].delayJitterPercent)
        assertEquals(3, steps[1].repeatCount)

        // Schritt einfügen & löschen
        assertTrue(
            MqttRemoteControl.handleManagementCommand(
                "rt/$rtId/steps/add",
                """{"button":"Dunkel","delay_minutes":12,"delay_jitter_percent":45,"index":2}""",
                baseTopic,
                repo,
            ).ok
        )
        assertEquals(4, repo.getStepsForRoutine(rtId).size)
        assertTrue(MqttRemoteControl.handleManagementCommand("rt/$rtId/steps/2/delete", "", baseTopic, repo).ok)
        assertEquals(3, repo.getStepsForRoutine(rtId).size)
    }

    @Test
    fun remoteSafetyConfirmAndSettingsPatchAndSchema() = runBlocking {
        val rem = repo.getAllRemotes().first()
        val sig = repo.getAllSignals().first()

        // Delete ohne confirm wird abgelehnt
        val denied = MqttRemoteControl.handleManagementCommand(
            rel = "remote/${FlipperIrParser.toSlug(rem.name)}/delete",
            payload = "{}",
            baseTopic = baseTopic,
            repository = repo,
        )
        assertFalse(denied.ok)
        assertNotNull(repo.getAllRemotes().firstOrNull { it.id == rem.id })

        // Button update
        val updBtn = MqttRemoteControl.handleManagementCommand(
            rel = "button/update",
            payload = """{"signal_id":${sig.id},"name":"Power Wohnzimmer","repeat":3}""",
            baseTopic = baseTopic,
            repository = repo,
        )
        assertTrue(updBtn.ok)
        assertEquals("Power Wohnzimmer", repo.getSignalById(sig.id)?.displayName)
        assertEquals(3, repo.getSignalById(sig.id)?.repeatCount)

        // Settings PATCH
        val setRes = MqttRemoteControl.handleManagementCommand(
            rel = "settings/set",
            payload = """{"legacy_mode":true,"default_repeat":4,"low_power_mode":true,"device_name":"S5 mini Flur"}""",
            baseTopic = baseTopic,
            repository = repo,
        )
        assertTrue(setRes.ok)
        assertTrue(setRes.needsDiscoverySync)
        assertTrue(repo.settings.current.legacySamsungMode)
        assertEquals(4, repo.settings.current.defaultRepeat)
        assertTrue(repo.settings.current.lowPowerMode)
        assertEquals("S5 mini Flur", repo.settings.current.haDeviceName)

        // Schema abrufen
        val schema = MqttRemoteControl.handleManagementCommand("schema", "", baseTopic, repo)
        assertTrue(schema.ok)
        assertEquals("state/schema", schema.publishes.first().relativeTopic)
    }
}
