package com.metaglasses.hub

import android.app.Application
import com.metaglasses.hub.core.HubCoordinator

class MetaGlassesHubApp : Application() {

    lateinit var coordinator: HubCoordinator
        private set

    override fun onCreate() {
        super.onCreate()
        coordinator = HubCoordinator(this)
        coordinator.initialize()
    }
}
