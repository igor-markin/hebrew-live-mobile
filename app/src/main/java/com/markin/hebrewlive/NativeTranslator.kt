package com.markin.hebrewlive

/** JNI bridge to llama.cpp (app/src/main/cpp/translator_jni.cpp). */
object NativeTranslator {
    init {
        System.loadLibrary("hebrewlive")
    }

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
     * prompt tokens, prompt ms, generated tokens, generation ms, first token ms, stop, reused tokens, aligned
     * Hebrew token, attention mass past the frontier, Hebrew tokens the call may cover, Hebrew tokens, checks
     */
    external fun lastStats(handle: Long): DoubleArray
    /**
     * `bounds`: null, or the UTF-8 byte offsets in the prompt of the open sentence's Hebrew and its words (start,
     * end, then start and end of each word); `upto`: how many of those words the call may cover, -1 for no stop.
     */
    external fun generate(handle: Long, prompt: String, maxTokens: Int, addBos: Boolean, bounds: IntArray?, upto: Int,
                          listener: TextListener): String
    external fun free(handle: Long)
    /** GGUF -> Q4_0 for every tensor (requantize allowed). 0 on success. */
    external fun quantizeQ4_0(input: String, output: String, threads: Int): Int
}
