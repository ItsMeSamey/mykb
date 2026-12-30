package dev.mykb

private const val lowercaseHex="0123456789abcdef"

/** Exact two lowercase hexadecimal digits per byte, no per-byte Formatter. */
internal fun ByteArray.lowerHex():String{
    val chars=CharArray(size*2)
    for(i in indices){
        val unsigned=this[i].toInt() and 255
        chars[2*i]=lowercaseHex[unsigned ushr 4]
        chars[2*i+1]=lowercaseHex[unsigned and 15]
    }
    return String(chars)
}
