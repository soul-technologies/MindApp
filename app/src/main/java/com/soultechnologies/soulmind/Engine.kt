package com.soultechnologies.soulmind

object Engine {
    init {
        System.loadLibrary("mind")
    }

    external fun nativeInit()
    external fun nativeLoad(path: String, nCtx: Int, nThreads: Int): String?
    external fun nativeReset(): Boolean
    external fun nativePrompt(text: String): Int
    external fun nativeCount(text: String): Int
    external fun nativeNext(temp: Float, topK: Int, topP: Float, penalty: Float): ByteArray?
    external fun nativeFree()
    external fun nativeInfo(): String
    external fun nativeEspeakInit(dataDir: String): Boolean
    external fun nativeIpa(text: String): String
    external fun nativeSampler(
        temp: Float, topK: Int, topP: Float, minP: Float,
        penaltyLastN: Int, repeat: Float, freq: Float, present: Float,
        dryMult: Float, dryBase: Float, dryAllowed: Int, dryLastN: Int
    )
}
