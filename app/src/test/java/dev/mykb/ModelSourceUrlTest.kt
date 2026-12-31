package dev.mykb

import org.junit.Assert.*
import org.junit.Test

class ModelSourceUrlTest {
    @Test fun mainModelPathsAreExactAndNoTraversal(){
        assertEquals("https://raw.githubusercontent.com/ItsMeSamey/mykb/main/models/keyboard-model-v1/words.bin",
            KeyboardModels.modelAssetUrl(1,"keyboard-model-v1","words.bin"))
        assertEquals("https://raw.githubusercontent.com/ItsMeSamey/mykb/main/models/keyboard-model-v2/NOTICE.txt",
            KeyboardModels.modelAssetUrl(2,"keyboard-model-v2","NOTICE.txt"))
        for (input in listOf(Triple(2,"keyboard-model-v1","words.bin"),
                              Triple(1,"../keyboard-model-v1","words.bin"),
                              Triple(1,"keyboard-model-v1","../words.bin"),
                              Triple(1,"keyboard-model-v1","words.bin?redirect"),
                              Triple(0,"keyboard-model-v0","words.bin")))
            assertTrue(runCatching { KeyboardModels.modelAssetUrl(input.first,input.second,input.third) }.isFailure)
    }
}
