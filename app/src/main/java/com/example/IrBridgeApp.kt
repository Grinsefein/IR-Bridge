package com.example

import android.app.Application
import com.example.data.AppDatabase
import com.example.data.AppSettings
import com.example.data.IrRepository
import com.example.ir.IrTransmitter

class IrBridgeApp : Application() {
    lateinit var database: AppDatabase
        private set
    lateinit var settings: AppSettings
        private set
    lateinit var transmitter: IrTransmitter
        private set
    lateinit var repository: IrRepository
        private set

    override fun onCreate() {
        super.onCreate()
        database = AppDatabase.getInstance(this)
        settings = AppSettings(this)
        transmitter = IrTransmitter(this)
        repository = IrRepository(
            db = database,
            transmitter = transmitter,
            settings = settings,
        )
    }
}
