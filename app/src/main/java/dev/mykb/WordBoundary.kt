package dev.mykb

/** Only an explicit next-word action can create an implicit separator.
 * Literal keys are never changed, and URL/email editor fields never
 * introduce implicit whitespace. */
internal fun wordBoundary(previous:String,nextWord:Boolean,allowed:Boolean)=
    if(nextWord && allowed && previous.isNotEmpty() && !previous.last().isWhitespace())" " else ""
