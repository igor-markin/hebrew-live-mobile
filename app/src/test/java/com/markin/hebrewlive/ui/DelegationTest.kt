package com.markin.hebrewlive.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/** MainActivity hands the screens `object : AppActions by core`: every action must reach the core. */
class DelegationTest {
    @Test fun defaultBodiedActionsAreDelegated() {
        val got = mutableListOf<String>()
        val core = object : AppActions {
            override fun speechAction(delete: Boolean) { got += "speech $delete" }
            override fun setLanguage(id: Int, lang: String) { got += "lang $id $lang" }
            override fun setPref(name: String, value: String) { got += "pref $name" }
        }
        val activity = object : AppActions by core { override fun toDialer() {} }
        activity.speechAction()
        activity.setLanguage(3, "ru")
        activity.setPref("x", "y")
        assertEquals(listOf("speech false", "lang 3 ru", "pref x"), got)
    }
}
