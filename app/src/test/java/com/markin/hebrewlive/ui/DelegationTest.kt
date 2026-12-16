package com.markin.hebrewlive.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/** MainActivity hands the screens `object : AppActions by core`: every action must reach the core. */
class DelegationTest {
    @Test fun defaultBodiedActionsAreDelegated() {
        val got = mutableListOf<String>()
        val core = object : AppActions {
            override fun keepCall(id: String) { got += "keep $id" }
            override fun saveWav(id: String, kind: String) { got += "wav $id $kind" }
            override fun setPref(name: String, value: String) { got += "pref $name" }
        }
        val activity = object : AppActions by core { override fun toDialer() {} }
        activity.keepCall("a")
        activity.saveWav("b", "mix")
        activity.setPref("x", "y")
        assertEquals(listOf("keep a", "wav b mix", "pref x"), got)
    }
}
