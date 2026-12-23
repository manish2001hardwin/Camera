package com.aethercam.device

import android.content.Context
import android.os.PowerManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Publishes the system's thermal status. Call [close] when done. */
class ThermalMonitor(context: Context) : AutoCloseable {
    private val power = context.getSystemService(PowerManager::class.java)
    private val state = MutableStateFlow(power.currentThermalStatus)
    val status: StateFlow<Int> = state.asStateFlow()

    private val listener = PowerManager.OnThermalStatusChangedListener {
        state.value = it
        EventLog.add("thermal status $it")
    }

    init {
        power.addThermalStatusListener(listener)
    }

    override fun close() = power.removeThermalStatusListener(listener)
}
