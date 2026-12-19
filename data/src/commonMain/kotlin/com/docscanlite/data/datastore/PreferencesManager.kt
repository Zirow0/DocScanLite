package com.docscanlite.data.datastore

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import okio.Path.Companion.toPath

fun createPreferencesDataStore(filePath: String): DataStore<Preferences> =
    PreferenceDataStoreFactory.createWithPath(
        produceFile = { filePath.toPath() }
    )

/**
 * Multiplatform manager for app preferences using DataStore Core
 */
class PreferencesManager(
    private val dataStore: DataStore<Preferences>
) {

    private object PreferenceKeys {
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val AUTO_EDGE_DETECTION = booleanPreferencesKey("auto_edge_detection")
        val AUTO_OCR = booleanPreferencesKey("auto_ocr")
        val SAVE_ORIGINAL_IMAGE = booleanPreferencesKey("save_original_image")
        val IMAGE_QUALITY = intPreferencesKey("image_quality")
        val EXPORT_FORMAT = stringPreferencesKey("export_format")
        val FIRST_LAUNCH = booleanPreferencesKey("first_launch")
        val ONBOARDING_COMPLETED = booleanPreferencesKey("onboarding_completed")
    }

    val themeMode: Flow<String> = dataStore.data.map { preferences ->
        preferences[PreferenceKeys.THEME_MODE] ?: "system"
    }

    suspend fun setThemeMode(mode: String) {
        dataStore.edit { preferences ->
            preferences[PreferenceKeys.THEME_MODE] = mode
        }
    }

    val autoEdgeDetection: Flow<Boolean> = dataStore.data.map { preferences ->
        preferences[PreferenceKeys.AUTO_EDGE_DETECTION] ?: true
    }

    suspend fun setAutoEdgeDetection(enabled: Boolean) {
        dataStore.edit { preferences ->
            preferences[PreferenceKeys.AUTO_EDGE_DETECTION] = enabled
        }
    }

    val autoOcr: Flow<Boolean> = dataStore.data.map { preferences ->
        preferences[PreferenceKeys.AUTO_OCR] ?: false
    }

    suspend fun setAutoOcr(enabled: Boolean) {
        dataStore.edit { preferences ->
            preferences[PreferenceKeys.AUTO_OCR] = enabled
        }
    }

    val saveOriginalImage: Flow<Boolean> = dataStore.data.map { preferences ->
        preferences[PreferenceKeys.SAVE_ORIGINAL_IMAGE] ?: true
    }

    suspend fun setSaveOriginalImage(enabled: Boolean) {
        dataStore.edit { preferences ->
            preferences[PreferenceKeys.SAVE_ORIGINAL_IMAGE] = enabled
        }
    }

    val imageQuality: Flow<Int> = dataStore.data.map { preferences ->
        preferences[PreferenceKeys.IMAGE_QUALITY] ?: 90
    }

    suspend fun setImageQuality(quality: Int) {
        dataStore.edit { preferences ->
            preferences[PreferenceKeys.IMAGE_QUALITY] = quality.coerceIn(0, 100)
        }
    }

    val exportFormat: Flow<String> = dataStore.data.map { preferences ->
        preferences[PreferenceKeys.EXPORT_FORMAT] ?: "pdf"
    }

    suspend fun setExportFormat(format: String) {
        dataStore.edit { preferences ->
            preferences[PreferenceKeys.EXPORT_FORMAT] = format
        }
    }

    val isFirstLaunch: Flow<Boolean> = dataStore.data.map { preferences ->
        preferences[PreferenceKeys.FIRST_LAUNCH] ?: true
    }

    suspend fun setFirstLaunchComplete() {
        dataStore.edit { preferences ->
            preferences[PreferenceKeys.FIRST_LAUNCH] = false
        }
    }

    val onboardingCompleted: Flow<Boolean> = dataStore.data.map { preferences ->
        preferences[PreferenceKeys.ONBOARDING_COMPLETED] ?: false
    }

    suspend fun setOnboardingCompleted(completed: Boolean) {
        dataStore.edit { preferences ->
            preferences[PreferenceKeys.ONBOARDING_COMPLETED] = completed
        }
    }

    suspend fun clearAll() {
        dataStore.edit { preferences ->
            preferences.clear()
        }
    }
}
