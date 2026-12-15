package com.markin.hebrewlive.live

/**
 * The control panel: the switches of the live screen. Every one is read when it is used, so a change takes
 * effect during a call, without stopping the recording; each change goes to the journal ("settings").
 * 0.20.0 (Igor 06.12, «удали все лишние настройки, связанные с ИИ»): the switches of the language models (models per
 * task, context, second translation, shortlist, guessing, AlignAtt, unloading, the word list) are gone with them.
 * 0.32.0 (Igor 10.12): no choice of the Hebrew model either; 0.32.2 (Igor 11.12: «убери big»): the small model writes the drafts and the final text.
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
     * Genders through English (0.20.0, Igor 06.12, [Gender]): `gender` the switch; `me` the gender the translation is
     * read in ("m", "f"; no choice on the screen since 0.32.0, always "m"); `other` the other side's as the owner set
     * it during a call ("" = not set, found from the Hebrew: [otherHeard]). A call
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
     * Cores of the translator's matrix multiplies (Igor 08.12): 1, 2 or 4. Tirgum on the Pixel, with the big model of 0.32.0–0.32.1: 4 cores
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

    /** +20 dB with a limiter on the microphone before the recognizer ([MicGain], 0.35.0); read for every chunk. */
    @Volatile var micGain = true

    /**
     * Terms of the meeting (0.35.0): words or phrases in Hebrew, one per line (or split by commas), that the
     * recognizer's beam search favours. On the meetup of 14.12 the talk's 20 terms took the right terms from 101 to
     * 110 of 135 at the same WER. Taken at the next phrase.
     */
    @Volatile var terms = ""

    /** [terms] as the recognizer's hotwords: phrases split by "/", at most [MAX_TERMS]. */
    fun hotwords(): String = parseTerms(terms).joinToString("/")

    const val MAX_TERMS = 200

    /**
     * The phrases of `text`: split at new lines, commas, semicolons and "/", vowel marks dropped, and every character
     * but Hebrew and Latin letters, digits and the apostrophe made a space. Those are the characters the recognizer's
     * word pieces are made of: a piece it does not know would make it drop the whole list.
     */
    fun parseTerms(text: String): List<String> = text.split('\n', ',', ';', '/')
        .map { it.replace(Regex("[\u0591-\u05BD\u05BF-\u05C7]"), "").replace(Regex("[^\u05D0-\u05EAA-Za-z0-9']"), " ")
            .trim().split(Regex("\\s+")).joinToString(" ") }
        .filter { it.isNotEmpty() && it.length <= 60 }
        .distinct().take(MAX_TERMS)

    /**
     * The final pass: a closed card is translated once more as a whole sentence, and that replaces its draft once.
     * Always on since 0.20.0: Bergamot translates the open sentence in pieces, the whole one reads better.
     */
    const val finalPass = true
    /** Earlier sentences given to the translator: none, Bergamot takes no context (kept for the screen's code). */
    const val context = 0

    fun snapshot(): Map<String, Any?> = mapOf("deadline" to deadline, "weekdays" to weekdays, "numbers" to numbers,
        "menu" to menu, "pause" to pause, "gender" to gender, "me" to me, "other" to other, "other_heard" to otherHeard, "lang" to otherLang,
        "mt_threads" to mtThreads, "draft_whole" to draftWhole, "drafts" to drafts,
        "mic_gain" to micGain, "terms" to terms)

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
            "mt_threads" -> mtThreads = value.toIntOrNull()?.takeIf { it in listOf(1, 2, 4) } ?: return false
            "draft_whole" -> draftWhole = value.toBooleanStrictOrNull() ?: return false
            "drafts" -> drafts = value.toBooleanStrictOrNull() ?: return false
            "mic_gain" -> micGain = value.toBooleanStrictOrNull() ?: return false
            "terms" -> terms = value.take(4000)
            else -> return false
        }
        return true
    }
}
