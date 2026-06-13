package com.example.booktracker.utils

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class NetworkHelper @Inject constructor(@ApplicationContext private val context: Context) {
    
    val isOnlineFlow: Flow<Boolean> = context.observeConnectivityAsFlow()
        .map { it == ConnectionState.Available }
        
    fun isOnline(): Boolean = context.currentConnectivityState == ConnectionState.Available
}
