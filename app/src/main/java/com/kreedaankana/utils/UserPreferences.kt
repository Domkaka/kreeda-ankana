package com.kreedaankana.utils

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "kreeda_prefs")

@Singleton
class UserPreferences @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val store = context.dataStore

    companion object {
        val KEY_TEAM_ID       = stringPreferencesKey("team_id")
        val KEY_TEAM_NAME     = stringPreferencesKey("team_name")
        val KEY_CAPTAIN_NAME  = stringPreferencesKey("captain_name")
        val KEY_CAPTAIN_PHONE = stringPreferencesKey("captain_phone")
        val KEY_VILLAGE       = stringPreferencesKey("village")
        val KEY_SPORT         = stringPreferencesKey("sport")
        val KEY_IS_REGISTERED = booleanPreferencesKey("is_registered")
    }

    val isRegistered: Flow<Boolean> = store.data.map { it[KEY_IS_REGISTERED] ?: false }
    val teamId:       Flow<String>  = store.data.map { it[KEY_TEAM_ID]       ?: "" }
    val teamName:     Flow<String>  = store.data.map { it[KEY_TEAM_NAME]     ?: "" }
    val captainName:  Flow<String>  = store.data.map { it[KEY_CAPTAIN_NAME]  ?: "" }
    val village:      Flow<String>  = store.data.map { it[KEY_VILLAGE]       ?: "" }
    val sport:        Flow<String>  = store.data.map { it[KEY_SPORT]         ?: "" }

    suspend fun saveTeam(
        teamId: String, teamName: String,
        captainName: String, captainPhone: String,
        village: String, sport: String
    ) {
        store.edit {
            it[KEY_TEAM_ID]       = teamId
            it[KEY_TEAM_NAME]     = teamName
            it[KEY_CAPTAIN_NAME]  = captainName
            it[KEY_CAPTAIN_PHONE] = captainPhone
            it[KEY_VILLAGE]       = village
            it[KEY_SPORT]         = sport
            it[KEY_IS_REGISTERED] = true
        }
    }

    suspend fun clear() {
        store.edit { it.clear() }
    }
}
