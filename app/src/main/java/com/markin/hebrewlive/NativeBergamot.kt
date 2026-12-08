package com.markin.hebrewlive

/**
 * JNI bridge to Mozilla's bergamot-translator (cpp/bergamot_jni.cpp, built with the app): the Marian engine of Firefox Translations. A handle is one translation model.
 */
object NativeBergamot {
    init {
        System.loadLibrary("bergamot_jni")
    }

    /** A model from a marian YAML config whose paths are absolute. Throws when it cannot be loaded. */
    external fun load(config: String): Long
    /** `text` through `first`, then through `second` when it is not 0 (he→en→ru: the first's target is the second's source). */
    external fun translate(first: Long, second: Long, text: String): String
    external fun free(model: Long)
    /** Cores of each matrix multiply (ruy); 1 is the engine as Firefox runs it. Takes effect at the next call. */
    external fun setThreads(threads: Int)
}
