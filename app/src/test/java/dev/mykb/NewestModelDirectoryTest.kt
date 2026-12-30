package dev.mykb

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NewestModelDirectoryTest {
    @get:Rule val folder=TemporaryFolder()
    @Test fun inspectsOnlyNewestCandidatesUntilFirstUsableVersion(){
        for(name in listOf("keyboard-model-v2","keyboard-model-v10","keyboard-model-v1",
            "keyboard-model-v11","keyboard-model-v11.part","keyboard-model-v01","keyboard-model-v2147483648","unrelated"))
            folder.newFolder(name)
        val inspected=mutableListOf<String>()
        val chosen=newestModelDirectory(folder.root){dir->
            inspected.add(dir.name)
            dir.name.takeIf{it=="keyboard-model-v10"}
        }
        assertEquals("keyboard-model-v10",chosen)
        assertEquals(listOf("keyboard-model-v11","keyboard-model-v10"),inspected)
        inspected.clear()
        assertNull(newestModelDirectory<String>(folder.root){dir->inspected.add(dir.name);null})
        assertEquals(listOf("keyboard-model-v11","keyboard-model-v10","keyboard-model-v2","keyboard-model-v1"),inspected)
    }
    @Test fun emptyOrMissingRootHasNoCandidate(){
        assertNull(newestModelDirectory<String>(folder.root){error("empty root")})
        assertNull(newestModelDirectory<String>(java.io.File(folder.root,"missing")){error("missing root")})
    }
}
