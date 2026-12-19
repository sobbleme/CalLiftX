package app.callift

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.json.JSONObject

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "callift_prefs")

/** What native onboarding collects. Weight is always stored in kg, height in cm. */
data class Profile(
    val name: String = "",
    val unit: String = "kg",
    val age: Int = 27,
    val sex: String = "m",
    val heightCm: Double = 175.0,
    val weightKg: Double = 75.0,
    val goal: String = "maintain",
    val freq: Int = 4,
) {
    fun toJson(): String = JSONObject()
        .put("name", name)
        .put("unit", unit)
        .put("age", age)
        .put("sex", sex)
        .put("heightCm", heightCm)
        .put("weightKg", weightKg)
        .put("goal", goal)
        .put("freq", freq)
        .toString()
}

data class AppState(
    val onboarded: Boolean,
    /** True once the profile has been handed to the web app. */
    val profileApplied: Boolean,
    val lastTab: String,
    val profile: Profile,
)

class Prefs(private val context: Context) {
    private object K {
        val onboarded = booleanPreferencesKey("onboarded")
        val applied = booleanPreferencesKey("profile_applied")
        val lastTab = stringPreferencesKey("last_tab")
        val name = stringPreferencesKey("name")
        val unit = stringPreferencesKey("unit")
        val age = intPreferencesKey("age")
        val sex = stringPreferencesKey("sex")
        val height = doublePreferencesKey("height_cm")
        val weight = doublePreferencesKey("weight_kg")
        val goal = stringPreferencesKey("goal")
        val freq = intPreferencesKey("freq")
    }

    val state: Flow<AppState> = context.dataStore.data.map { p ->
        val d = Profile()
        AppState(
            onboarded = p[K.onboarded] ?: false,
            profileApplied = p[K.applied] ?: false,
            lastTab = p[K.lastTab] ?: "day",
            profile = Profile(
                name = p[K.name] ?: d.name,
                unit = p[K.unit] ?: d.unit,
                age = p[K.age] ?: d.age,
                sex = p[K.sex] ?: d.sex,
                heightCm = p[K.height] ?: d.heightCm,
                weightKg = p[K.weight] ?: d.weightKg,
                goal = p[K.goal] ?: d.goal,
                freq = p[K.freq] ?: d.freq,
            ),
        )
    }

    suspend fun finishOnboarding(profile: Profile) {
        context.dataStore.edit { p ->
            p[K.name] = profile.name
            p[K.unit] = profile.unit
            p[K.age] = profile.age
            p[K.sex] = profile.sex
            p[K.height] = profile.heightCm
            p[K.weight] = profile.weightKg
            p[K.goal] = profile.goal
            p[K.freq] = profile.freq
            p[K.applied] = false
            p[K.onboarded] = true
        }
    }

    suspend fun markProfileApplied() {
        context.dataStore.edit { it[K.applied] = true }
    }

    suspend fun setLastTab(tab: String) {
        context.dataStore.edit { it[K.lastTab] = tab }
    }
}
