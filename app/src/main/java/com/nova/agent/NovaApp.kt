package com.nova.agent

import android.app.Application
import android.content.Context
import com.nova.agent.core.AppGraph

class NovaApp : Application() {
    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        graph = AppGraph(this)
        graph.notifications.ensureChannels()
        graph.listenModel.replaceOldModel()
    }
}

val Context.graph: AppGraph get() = (applicationContext as NovaApp).graph
