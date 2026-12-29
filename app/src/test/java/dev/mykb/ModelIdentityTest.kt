package dev.mykb
import org.junit.Assert.*
import org.junit.Test
class ModelIdentityTest {
    @Test fun oldAndNewEncoderNamespacesDoNotAlias(){
        val a=ModelIdentity.legacy
        val b="batch1-"+"e".repeat(64)
        assertTrue(ModelIdentity.compatible(b,"e".repeat(64)))
        assertFalse(ModelIdentity.compatible(b,"f".repeat(64)))
        assertFalse(ModelIdentity.compatible(a,"e".repeat(64)))
        assertEquals("queue21",ModelIdentity.key(a,"queue21"))
        assertNotEquals(ModelIdentity.key(a,"queue21"),ModelIdentity.key(b,"queue21"))
        assertNotEquals(ModelIdentity.key(a,"global21"),ModelIdentity.key(b,"global21"))
    }
}
