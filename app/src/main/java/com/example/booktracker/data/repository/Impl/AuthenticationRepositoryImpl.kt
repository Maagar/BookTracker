package com.example.booktracker.data.repository.Impl

import com.example.booktracker.data.local.UserPreferences
import com.example.booktracker.data.repository.AuthenticationRepository
import io.github.jan.supabase.auth.Auth
import io.github.jan.supabase.auth.providers.builtin.Email
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.serialization.json.JsonObject
import javax.inject.Inject

class AuthenticationRepositoryImpl @Inject constructor(
    private val auth: Auth,
    private val userPreferences: UserPreferences
) : AuthenticationRepository {

    override suspend fun signIn(email: String, password: String): Boolean {
        return runCatching {
            auth.signInWith(Email) {
                this.email = email
                this.password = password
            }
            true
        }.getOrDefault(false)
    }

    override suspend fun signUp(email: String, password: String, data: JsonObject): Boolean {
        return runCatching {
            auth.signUpWith(Email) {
                this.email = email
                this.password = password
                this.data = data
            }
        }.isSuccess
    }

    override suspend fun saveToken() {
        val accessToken = auth.currentAccessTokenOrNull()
        if (accessToken != null) {
            userPreferences.saveUserSession(accessToken)
        }
    }

    override suspend fun isUserSignedIn(): Boolean {
        val userSession = userPreferences.userSession.firstOrNull()
        return if (userSession != null && userSession.token.isNotEmpty()) {
            val result = runCatching {
                auth.retrieveUser(userSession.token)
                auth.refreshCurrentSession()
                saveToken()
                true
            }
            // If it's a network error, assume they are still signed in (don't log out)
            result.getOrElse { e ->
                val isNetworkError = e is java.io.IOException || e.cause is java.io.IOException || 
                                    e.toString().contains("Unable to resolve host")
                isNetworkError // Return true if it's just a network error
            }
        } else {
            false
        }
    }

    override suspend fun checkAndRefreshSession() {
        val userSession = userPreferences.userSession.firstOrNull()
        if (userSession != null && userSession.token.isNotEmpty()) {
            runCatching {
                auth.retrieveUser(userSession.token)
                auth.refreshCurrentSession()
                val refreshedAccessToken = auth.currentAccessTokenOrNull()
                if (refreshedAccessToken != null) {
                    userPreferences.saveUserSession(refreshedAccessToken)
                }
            }.onFailure { e ->
                // Only clear session if it's NOT a network error (e.g., token expired/invalid)
                val isNetworkError = e is java.io.IOException || e.cause is java.io.IOException || 
                                    e.toString().contains("Unable to resolve host")
                if (!isNetworkError) {
                    userPreferences.clearUserSession()
                }
            }
        }
    }

    override suspend fun signOut() {
        runCatching {
            auth.signOut()
        }.onFailure { e ->
            e.printStackTrace()
        }.also {
            userPreferences.clearUserSession()
        }
    }
}