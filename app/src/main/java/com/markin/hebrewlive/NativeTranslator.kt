package com.markin.hebrewlive

/**
 * JNI bridge to llama.cpp (app/src/main/cpp/translator_jni.cpp): libhebrewlive_kleidiai.so, llama.cpp with Arm KleidiAI.
 * Since 0.19.4 the APK has only this one (Igor 01.12: «только с KleidiAI»); the switch and the plain library are gone.
 */
object NativeTranslator {
    /** The library loaded: "hebrewlive_kleidiai", or "hebrewlive" from scripts/host_jni.sh in the host tests. */
    val library: String

    init {
        var name = "hebrewlive_kleidiai"
        try {
            System.loadLibrary(name)
        } catch (e: UnsatisfiedLinkError) {
            name = "hebrewlive"   // the host build of the tests (SecondHostTest)
            System.loadLibrary(name)
        }
        library = name
    }

    /**
     * Every model open now, by its native handle: the file name. [Translator] adds itself on load and leaves on close, so
     * «Выгрузить все модели» (0.19.3) can check that none is left, also the second translation's and the speed tests'.
     */
    val open = java.util.concurrent.ConcurrentHashMap<Long, String>()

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
