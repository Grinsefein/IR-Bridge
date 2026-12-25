package com.example.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface IrRemoteDao {
    @Query("SELECT * FROM ir_remotes ORDER BY sortOrder ASC, createdAt ASC")
    fun observeAll(): Flow<List<IrRemoteEntity>>

    @Query("SELECT * FROM ir_remotes ORDER BY sortOrder ASC, createdAt ASC")
    suspend fun getAll(): List<IrRemoteEntity>

    @Query("SELECT * FROM ir_remotes WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): IrRemoteEntity?

    @Query("SELECT COUNT(*) FROM ir_remotes")
    suspend fun count(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(remote: IrRemoteEntity): Long

    @Update
    suspend fun update(remote: IrRemoteEntity)

    @Query("DELETE FROM ir_remotes WHERE id = :id")
    suspend fun deleteById(id: Long)
}

@Dao
interface IrSignalDao {
    @Query("SELECT * FROM ir_signals ORDER BY remoteId ASC, sortOrder ASC, id ASC")
    fun observeAll(): Flow<List<IrSignalEntity>>

    @Query("SELECT * FROM ir_signals WHERE remoteId = :remoteId ORDER BY sortOrder ASC, id ASC")
    fun observeByRemote(remoteId: Long): Flow<List<IrSignalEntity>>

    @Query("SELECT * FROM ir_signals ORDER BY remoteId ASC, sortOrder ASC, id ASC")
    suspend fun getAll(): List<IrSignalEntity>

    @Query("SELECT * FROM ir_signals WHERE remoteId = :remoteId ORDER BY sortOrder ASC, id ASC")
    suspend fun getByRemote(remoteId: Long): List<IrSignalEntity>

    @Query("SELECT * FROM ir_signals WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): IrSignalEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(signals: List<IrSignalEntity>): List<Long>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(signal: IrSignalEntity): Long

    @Update
    suspend fun update(signal: IrSignalEntity)

    @Query("DELETE FROM ir_signals WHERE id = :id")
    suspend fun deleteById(id: Long)
}

@Dao
interface RoutineDao {
    @Query("SELECT * FROM routines ORDER BY hour ASC, minute ASC, id ASC")
    fun observeAllRoutines(): Flow<List<RoutineEntity>>

    @Query("SELECT * FROM routines ORDER BY hour ASC, minute ASC, id ASC")
    suspend fun getAllRoutines(): List<RoutineEntity>

    @Query("SELECT * FROM routines WHERE id = :id LIMIT 1")
    suspend fun getRoutineById(id: Long): RoutineEntity?

    @Query("SELECT * FROM routine_steps ORDER BY routineId ASC, stepOrder ASC, id ASC")
    fun observeAllSteps(): Flow<List<RoutineStepEntity>>

    @Query("SELECT * FROM routine_steps WHERE routineId = :routineId ORDER BY stepOrder ASC, id ASC")
    suspend fun getStepsForRoutine(routineId: Long): List<RoutineStepEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRoutine(routine: RoutineEntity): Long

    @Update
    suspend fun updateRoutine(routine: RoutineEntity)

    @Query("UPDATE routines SET enabled = :enabled WHERE id = :id")
    suspend fun setEnabled(id: Long, enabled: Boolean)

    @Query("UPDATE routines SET enabled = :enabled WHERE profileName = :profileName")
    suspend fun setProfileEnabled(profileName: String, enabled: Boolean)

    @Query("UPDATE routines SET enabled = (profileName = :profileName)")
    suspend fun setOnlyProfileEnabled(profileName: String)

    @Query("UPDATE routines SET profileName = :newName WHERE profileName = :oldName")
    suspend fun renameProfile(oldName: String, newName: String)

    @Query("DELETE FROM routines WHERE profileName = :profileName")
    suspend fun deleteProfile(profileName: String)

    @Query("UPDATE routines SET lastTriggeredAt = :timestamp WHERE id = :id")
    suspend fun updateLastTriggered(id: Long, timestamp: Long)

    @Query("DELETE FROM routines WHERE id = :id")
    suspend fun deleteRoutineById(id: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSteps(steps: List<RoutineStepEntity>)

    @Query("DELETE FROM routine_steps WHERE routineId = :routineId")
    suspend fun deleteStepsForRoutine(routineId: Long)
}

@Dao
interface TxLogDao {
    @Query("SELECT * FROM tx_logs ORDER BY timestamp DESC LIMIT 100")
    fun observeRecent(): Flow<List<TxLogEntity>>

    @Query("SELECT * FROM tx_logs ORDER BY timestamp DESC LIMIT :limit")
    suspend fun getRecent(limit: Int): List<TxLogEntity>

    @Insert
    suspend fun insert(log: TxLogEntity)

    @Query("DELETE FROM tx_logs WHERE id NOT IN (SELECT id FROM tx_logs ORDER BY timestamp DESC LIMIT 200)")
    suspend fun trimOldLogs()

    @Query("DELETE FROM tx_logs")
    suspend fun clearAll()
}
