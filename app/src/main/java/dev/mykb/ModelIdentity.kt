package dev.mykb

internal object ModelIdentity {
    const val legacy="batch1-06b71c5e26474955"
    private const val legacyFingerprint="978ddfa524abf367d06c2ca982b30dbb6920e7c2a9c6e3fa3d8141803ab03fec"
    private val digest=Regex("[a-f0-9]{64}")
    fun validId(id:String)=id==legacy || id.startsWith("batch1-") && digest.matches(id.removePrefix("batch1-"))
    fun compatible(id:String,fingerprint:String)=
        digest.matches(fingerprint) && if(id==legacy)fingerprint==legacyFingerprint else id=="batch1-$fingerprint"
    fun key(id:String,legacyKey:String):String {
        require(validId(id))
        return if(id==legacy)legacyKey else "model/$id/$legacyKey"
    }
}
