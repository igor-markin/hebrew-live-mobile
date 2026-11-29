package com.markin.hebrewlive

import com.markin.hebrewlive.ui.AppActions
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 0.13.1: a stale incremental build left MainActivity's `object : AppActions by App.core` without the new
 * speechAction and setLanguage, so «Скачать» and the language chooser did nothing. Every action must be forwarded.
 */
class ActivityActionsTest {
    @Test fun theActivityForwardsEveryAction() {
        val forwarded = Class.forName("com.markin.hebrewlive.MainActivity\$actions\$1").declaredMethods.map { it.name }.toSet()
        val missing = AppActions::class.java.declaredMethods.map { it.name }.filter { !it.contains('$') && it !in forwarded }.sorted()
        assertEquals(emptyList<String>(), missing)
    }
}
