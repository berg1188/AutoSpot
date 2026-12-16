package com.example

import android.app.Application
import com.example.data.local.AutoSpotDatabase
import com.example.data.local.GuardrailPreferencesStore
import com.example.data.repository.AutoSpotRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class AutoSpotApplication : Application() {
    val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val database: AutoSpotDatabase by lazy { AutoSpotDatabase.getInstance(this) }
    val preferencesStore: GuardrailPreferencesStore by lazy { GuardrailPreferencesStore(this) }
    val repository: AutoSpotRepository by lazy {
        AutoSpotRepository(
            dao = database.autoSpotDao(),
            preferences = preferencesStore
        )
    }
}
