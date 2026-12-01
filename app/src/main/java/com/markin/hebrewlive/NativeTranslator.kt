package com.markin.hebrewlive

/**
 * JNI bridge to llama.cpp (app/src/main/cpp/translator_jni.cpp). The APK has the translator twice (0.19.0): without
 * Arm KleidiAI (libhebrewlive.so) and with it (libhebrewlive_kleidiai.so). [kleidiai] chooses before the first use;
 * a library once loaded stays for the process, so the switch in Настройки takes effect after a restart.
 */
object NativeTranslator {
    /**
     * Wanted: KleidiAI. Kept in [LibraryChoice], not here: writing a property of this object runs its `init` first,
     * which loaded the plain library before the saved switch arrived (0.19.0 on the Pixel: wanted on, loaded off).
     */
    val kleidiai: Boolean get() = LibraryChoice.kleidiai
    /** The library actually loaded: "hebrewlive" or "hebrewlive_kleidiai". */
    val library: String

    init {
        var name = if (LibraryChoice.kleidiai) "hebrewlive_kleidiai" else "hebrewlive"
        try {
            System.loadLibrary(name)
        } catch (e: UnsatisfiedLinkError) {
            if (name == "hebrewlive") throw e
            name = "hebrewlive"   // a build without the KleidiAI library: the plain one
            System.loadLibrary(name)
        }
        library = name
    }

    /**
     * Every model open now, by its native handle: the file name. [Translator] adds itself on load and leaves on close, so
     * «Выгрузить все модели» (0.19.3) can check that none is left, also the second translation's and the speed tests'.
     */
    val open = java.util.concurrent.ConcurrentHashMap<Long, String>()

    /** KleidiAI is in the library loaded now. */
    val kleidiaiLoaded: Boolean get() = library == "hebrewlive_kleidiai"

    fun interface TextListener {
        /**
         * Whole translation so far, and whether the attention that chose the last token reached a Hebrew word
         * the call may not cover (AlignAtt); return false to stop.
         */
        fun onText(text: String, frontier: Boolean): Boolean
    }

    external fun systemInfo(): String
    external fun load(path: String, threads: Int, nCtx: Int): Long
    external fun setThreads(handle: Long, threads: Int)
    external fun cancel(handle: Long)
    /** AlignAtt on or off: a new context without flash attention and with the attention callback. True when on. */
    external fun setAttention(handle: Long, on: Boolean): Boolean
    /**
     * The language of the next translations: "ru", "ru+en" (Russian and Latin letters) or "he" compute the output layer only for the tokens that
     * language is written with; anything else (or "") the whole vocabulary. Returns the rows in use, 0 for all.
     */
    external fun setTarget(handle: Long, lang: String): Int
    /** Tokens guessed from the earlier calls per forward pass (decoded with the next token, kept while greedy agrees); 0: off. */
    external fun setGuess(handle: Long, tokens: Int)
    /** A draft of the next call (prompt and another model's translation): its tokens join the guesses' sources. */
    external fun hint(handle: Long, text: String)
    /** Forgets the earlier calls (guesses) and the reused prompt: the next call starts clean. */
    external fun forget(handle: Long)
    /**
     * prompt tokens, prompt ms, generated tokens, generation ms, first token ms, stop, reused tokens, aligned
     * Hebrew token, attention mass past the frontier, Hebrew tokens the call may cover, Hebrew tokens, checks,
     * forward passes of the generation, tokens guessed, guessed tokens taken
     */
    external fun lastStats(handle: Long): DoubleArray
    /**
     * `bounds`: null, or the UTF-8 byte offsets in the prompt of the open sentence's Hebrew and its words (start,
     * end, then start and end of each word); `upto`: how many of those words the call may cover, -1 for no stop.
     */
    external fun generate(handle: Long, prompt: String, maxTokens: Int, addBos: Boolean, bounds: IntArray?, upto: Int,
                          listener: TextListener): String
    external fun free(handle: Long)
}

/** The translator library to load, set by the app (App.onCreate) before [NativeTranslator] is first touched. */
object LibraryChoice {
    @Volatile var kleidiai = false
}
