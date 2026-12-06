package com.dynamic.island

import android.graphics.drawable.Drawable
import android.media.session.MediaController

data class Action(val label: String, val run: () -> Unit)

data class IslandEvent(
    val id: String,
    val icon: String,
    val title: String,
    val sub: String = "",
    val iconDrawable: Drawable? = null,
    val actions: List<Action> = emptyList(),
    val durationMs: Long = 4000,
    val sticky: Boolean = false,
    val priority: Int = 1,
    val haptic: Boolean = true,
    val kind: String = "generic",
    val value: Int = -1,
    val startMs: Long = 0
)

object Bus {
    @Volatile var service: IslandAccessibility? = null
    @Volatile var controller: MediaController? = null
    fun post(e: IslandEvent) { service?.postEvent(e) }
    fun clear(id: String) { service?.clearEvent(id) }
    fun refresh() { service?.refresh() }
}
