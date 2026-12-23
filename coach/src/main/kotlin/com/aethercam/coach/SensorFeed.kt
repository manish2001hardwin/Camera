package com.aethercam.coach

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper

/** Feeds gravity and gyroscope samples to [motion] on the main thread. */
class SensorFeed(context: Context, private val motion: MotionAnalyzer) : SensorEventListener {
    private val sensors = context.getSystemService(SensorManager::class.java)
    private val handler = Handler(Looper.getMainLooper())

    fun start() {
        // Phones without a gravity or gyroscope sensor simply skip that check.
        val gravity = sensors.getDefaultSensor(Sensor.TYPE_GRAVITY)
            ?: sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        listOfNotNull(gravity, sensors.getDefaultSensor(Sensor.TYPE_GYROSCOPE)).forEach {
            sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME, handler)
        }
    }

    fun stop() = sensors.unregisterListener(this)

    override fun onSensorChanged(event: SensorEvent) {
        val (x, y, z) = Triple(event.values[0], event.values[1], event.values[2])
        if (event.sensor.type == Sensor.TYPE_GYROSCOPE) {
            motion.onGyroscope(event.timestamp / 1_000_000, x, y, z)
        } else {
            motion.onGravity(x, y, z)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit
}
