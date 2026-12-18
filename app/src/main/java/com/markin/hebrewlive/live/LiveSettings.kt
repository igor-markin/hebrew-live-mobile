package com.markin.hebrewlive.live

/**
 * The switches the phone still has since 0.38.0 (T-737: the Mac recognizes and translates; the phone's recognizer and
 * translator, and their switches, are gone). Every one is read when it is used; each change goes to the journal
 * ("settings").
 */
object LiveSettings {
    /** Phone menus («… הקישו 2»): the menu strip of a call reads the digits out of the Mac's phrases. */
    var menu: Boolean
        get() = MenuWords.enabled
        set(value) { MenuWords.enabled = value }

    /** +20 dB with a limiter on the microphone before it goes to the Mac ([MicGain], 0.35.0); read for every chunk. */
    @Volatile var micGain = true

    /** Trial of 17.12: the microphone as three channels ([MultiMicInput]), mixed to one; read when the microphone opens. */
    @Volatile var micArray = false

    /** Trial of 17.12: [MicInput] asks Android for directional pickup toward the back camera (setPreferredMicrophone*). */
    @Volatile var micZoom = false

    fun snapshot(): Map<String, Any?> = mapOf("menu" to menu, "mic_gain" to micGain, "mic_array" to micArray, "mic_zoom" to micZoom)

    /** Sets one switch by its journal name; false for an unknown name or value (also a switch of 0.37 and before). */
    fun set(name: String, value: String): Boolean {
        when (name) {
            "menu" -> menu = value.toBooleanStrictOrNull() ?: return false
            "mic_gain" -> micGain = value.toBooleanStrictOrNull() ?: return false
            "mic_array" -> micArray = value.toBooleanStrictOrNull() ?: return false
            "mic_zoom" -> micZoom = value.toBooleanStrictOrNull() ?: return false
            else -> return false
        }
        return true
    }
}
