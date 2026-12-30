package dev.mykb

import java.io.File

private val generationDirectory=Regex("keyboard-model-v([1-9][0-9]*)")

// Catalog release names identify positive Int versions uniquely. Inspect only
// in descending numeric order, stopping at the first fully validated model.
internal fun <T:Any> newestModelDirectory(root:File,inspect:(File)->T?):T?=
    root.listFiles().orEmpty().mapNotNull{dir->
        val version=generationDirectory.matchEntire(dir.name)?.groupValues?.get(1)?.toIntOrNull()
        version?.let{it to dir}
    }.sortedByDescending{it.first}.firstNotNullOfOrNull{inspect(it.second)}
