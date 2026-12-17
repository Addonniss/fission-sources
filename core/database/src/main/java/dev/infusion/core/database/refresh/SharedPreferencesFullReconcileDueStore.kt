package dev.infusion.core.database.refresh

import android.content.Context
import android.content.SharedPreferences
import dev.infusion.core.domain.refresh.FullReconcileDueStore

class SharedPreferencesFullReconcileDueStore(
    private val context: Context,
    private val prefsName: String = PREFS_NAME,
) : FullReconcileDueStore {

    private val prefs: SharedPreferences by lazy {
        context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
    }

    override fun lastFullReconcileAtMs(scope: String): Long? {
        if (prefs.getString(KEY_SCOPE, null) != scope) return null
        val atMs = prefs.getLong(KEY_AT_MS, NEVER)
        return if (atMs == NEVER) null else atMs
    }

    override fun recordFullReconcile(scope: String, atMs: Long) {
        prefs.edit().apply {
            putString(KEY_SCOPE, scope)
            putLong(KEY_AT_MS, atMs)
        }.apply()
    }

    private companion object {
        const val PREFS_NAME = "infusion_library_refresh_state"
        const val KEY_SCOPE = "full_reconcile_scope"
        const val KEY_AT_MS = "full_reconcile_at_ms"

        const val NEVER = Long.MIN_VALUE
    }
}
