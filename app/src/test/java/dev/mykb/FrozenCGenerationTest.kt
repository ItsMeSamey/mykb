package dev.mykb

import org.junit.Assert.*
import org.junit.Test

class FrozenCGenerationTest {
    @Test fun frozenIdentityCannotEnterLegacyLearningOrActivateByDefault() {
        assertFalse(FrozenCModel.productionEnabled)
        assertTrue(FrozenCCache.approvedCatalogSha256.isEmpty() ||
            FrozenCCache.approvedCatalogSha256.matches(Regex("[0-9a-f]{64}")))
        assertEquals(FrozenCCache.approvedCatalogSha256.isNotEmpty(),FrozenCCache.enabled)
        val id=FrozenCModel.modelId
        assertTrue(id.startsWith("cpack2-"))
        assertFalse(ModelIdentity.validId(id))
        assertFalse(ModelIdentity.compatible(id,id.removePrefix("cpack2-")))
        assertTrue(runCatching {ModelIdentity.key(id,"global21")}.isFailure)
        assertTrue(ModelIdentity.validId(ModelIdentity.legacy))
    }
}
