package com.ray.flowmeter

import android.app.Application
import android.util.Log
import com.ray.flowmeter.familysync.FamilySyncScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class FlowBytesApplication : Application() {
    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        applicationScope.launch {
            try {
                FamilySyncScheduler.syncSchedulingWithPreferences(
                    context = this@FlowBytesApplication,
                    triggerCatchUp = false,
                )
            } catch (e: Exception) {
                Log.w("FlowBytesApplication", "Failed to initialize Family Sync schedule", e)
            }
        }
    }
}
