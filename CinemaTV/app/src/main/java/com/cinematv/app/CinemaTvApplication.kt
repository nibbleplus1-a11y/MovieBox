package com.cinematv.app

import android.app.Application
import com.cinematv.app.data.local.UserPreferencesStore
import com.cinematv.app.data.remote.CinemaApiService
import com.cinematv.app.data.repository.CinemaRepository

class CinemaTvApplication : Application() {
    lateinit var repository: CinemaRepository
        private set

    override fun onCreate() {
        super.onCreate()
        val api = CinemaApiService.create()
        val prefs = UserPreferencesStore(this)
        repository = CinemaRepository(api, prefs)
    }
}
