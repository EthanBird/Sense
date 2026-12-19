package io.github.ethanbird.senseime.service

import android.content.Context
import io.github.ethanbird.senseime.core.UserLexicon

/** All writers in :ime use the same in-memory index and serial SQLite queue. */
internal object SharedPersonalLexicon {
    private var live: PersistentUserLexicon? = null
    private var clients = 0

    @Synchronized
    fun acquire(context: Context): PersistentUserLexicon {
        val store = live ?: PersistentUserLexicon(context.applicationContext).also { live = it }
        clients++
        return store
    }

    @Synchronized
    fun release(store: UserLexicon) {
        if (store !== live) return store.close()
        if (--clients == 0) {
            live = null
            store.close()
        }
    }
}
