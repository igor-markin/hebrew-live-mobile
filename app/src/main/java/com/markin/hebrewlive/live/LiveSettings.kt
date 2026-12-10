package com.markin.hebrewlive.live

/**
 * The control panel: the switches of the live screen. Every one is read when it is used, so a change takes
 * effect during a call, without stopping the recording; each change goes to the journal ("settings").
 * 0.20.0 (Igor 06.12, «удали все лишние настройки, связанные с ИИ»): the switches of the language models (models per
 * task, context, second translation, shortlist, guessing, AlignAtt, unloading, the word list) are gone with them.
 */
object LiveSettings {
    /**
     * Seconds the first untranslated word may wait before a call covers it. Desktop 4.5; on the phone 3 (replay of
     * call 3, 27.11: lag median 7.8 s at 4.5, 5.7 s at 3).
     */
    @Volatile var deadline = 3.0
    /** Days of the week: a day the Hebrew does not name is replaced or cut. */
    @Volatile var weekdays = true
    /** Numbers: a number the Hebrew has not reached yet is cut. */
    @Volatile var numbers = true
    /** Phone menus («… הקישו 2»): the recognizer's words for «press» are corrected for the translator. */
    var menu: Boolean
        get() = MenuWords.enabled
        set(value) { MenuWords.enabled = value }
    /**
     * Genders through English (0.20.0, Igor 06.12, [Gender]): `gender` the switch; `me` my gender ("m", "f"); `other`
     * the other side's as the owner set it during a call ("" = not set, found from the Hebrew: [otherHeard]). A call
     * speaks to one person: «вы» becomes «ты» unless the Hebrew speaks to many («в иврите нет обращения на вы»).
     */
    @Volatile var gender = true
    @Volatile var me = "m"
    @Volatile var other = ""
    @Volatile var otherHeard = ""
    /**
     * The other side's language in a call (0.25.0, Igor 06.12: «сделай en->ru ru->en. выбор на экране звонка»): "he"
     * or "en". Read at every phrase, so a switch takes effect during the call; kept between calls.
     */
    @Volatile var otherLang = "he"
    val english: Boolean get() = otherLang == "en"
    /** The other side's gender now: as set, else as heard, else null. */
    fun otherGender(): String? = other.ifEmpty { otherHeard }.ifEmpty { null }

    /**
     * Hebrew to English model (Igor 08.12): "tiny" Mozilla's, "big" OPUS-MT big once its set is downloaded
     * ([com.markin.hebrewlive.LangPacks.HE_BIG]); without it the next call still takes tiny. Takes effect at the next call.
     */
    @Volatile var heModel = "tiny"

    /**
     * Cores of the translator's matrix multiplies (Igor 08.12): 1, 2 or 4. Tirgum on the Pixel, big model: 4 cores
     * 1.7× faster than 1, 6 slower than 4. 4 by default (Igor 08.12, after a call on 4 cores: final translation of a
     * phrase 0.13–0.46 s, «скорость — топ»). Read before each translation.
     */
    @Volatile var mtThreads = 4

    /**
     * The draft of the open sentence (0.29.0, the call of 08.12 15:28: «качество — надо фиксить»): true, every call
     * translates the sentence from its start up to the words heard and its translation takes the place of the draft
     * shown so far; false, as up to 0.28: each call translates only the words no earlier call did, and the screen adds
     * it («Пресса 2», «Пытка на сервис-представителя»: a piece of three words without the sentence around it). With the
     * big model on 4 cores a call of a whole sentence takes 0.13–0.46 s, so the sentence fits in each call.
     */
    @Volatile var draftWhole = true

    /**
     * Drafts on screen (Igor 08.12 16:19: «убери черновые переводы. показывай только чистовики»): false, a card shows its
     * Hebrew as it is heard and its Russian once, when the final translation is ready; no translation call is made
     * while the phrase goes on, and a phrase without a sentence end is cut at a comma or a pause after [SPLIT_AT] s of
     * speech, and at [SPLIT_MAX] s without one (Igor 08.12: «делить по паузам ~5 с»). true, as up to 0.29: the
     * draft grows on screen and the final pass replaces it. A switch in «Для отладки» (Igor 08.12: «оставь
     * выключатель»). On by default since 0.31.4 (Igor 10.12: drafts by the small model at once; 0.31.0 turned them on
     * only until the app restarted, as the default stayed off).
     */
    @Volatile var drafts = true
    const val SPLIT_AT = 5.0
    const val SPLIT_MAX = 8.0

    /** Seconds of silence after speech that end a phrase (the recognizer's endpoint); taken at the next start. */
    @Volatile var pause = 0.8

    /**
     * The final pass: a closed card is translated once more as a whole sentence, and that replaces its draft once.
     * Always on since 0.20.0: Bergamot translates the open sentence in pieces, the whole one reads better.
     */
    const val finalPass = true
    /** Earlier sentences given to the translator: none, Bergamot takes no context (kept for the screen's code). */
    const val context = 0

    fun snapshot(): Map<String, Any?> = mapOf("deadline" to deadline, "weekdays" to weekdays, "numbers" to numbers,
        "menu" to menu, "pause" to pause, "gender" to gender, "me" to me, "other" to other, "other_heard" to otherHeard, "lang" to otherLang,
        "he_model" to heModel, "mt_threads" to mtThreads, "draft_whole" to draftWhole, "drafts" to drafts)

    /** Sets one switch by its journal name; false for an unknown name or value (also a switch of 0.19 and before). */
    fun set(name: String, value: String): Boolean {
        when (name) {
            "deadline" -> deadline = value.toDoubleOrNull()?.takeIf { it > 0 } ?: return false
            "weekdays" -> weekdays = value.toBooleanStrictOrNull() ?: return false
            "numbers" -> numbers = value.toBooleanStrictOrNull() ?: return false
            "menu" -> menu = value.toBooleanStrictOrNull() ?: return false
            "pause" -> pause = value.toDoubleOrNull()?.takeIf { it in 0.3..3.0 } ?: return false
            "gender" -> gender = value.toBooleanStrictOrNull() ?: return false
            "me" -> me = value.takeIf { it == "m" || it == "f" } ?: return false
            "other" -> other = value.takeIf { it == "" || it == "m" || it == "f" } ?: return false
            "lang" -> otherLang = value.takeIf { it == "he" || it == "en" } ?: return false
            "he_model" -> heModel = value.takeIf { it == "tiny" || it == "big" } ?: return false
            "mt_threads" -> mtThreads = value.toIntOrNull()?.takeIf { it in listOf(1, 2, 4) } ?: return false
            "draft_whole" -> draftWhole = value.toBooleanStrictOrNull() ?: return false
            "drafts" -> drafts = value.toBooleanStrictOrNull() ?: return false
            else -> return false
        }
        return true
    }
}
