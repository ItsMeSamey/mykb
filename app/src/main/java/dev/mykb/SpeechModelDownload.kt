package dev.mykb

import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/** Explicit speech installation only. The original app owner serializes
 * install/remove/selection via Speech.busy. Completed members are immutable
 * catalog parts: verify their exact pinned digest before reuse, never infer
 * readiness from existence, length, or an unfinished download. */
internal object SpeechModelDownload {
    private const val LIMIT=700_000_000L // Existing per-member maximum.
    private val basename=Regex("[A-Za-z0-9][A-Za-z0-9._-]*")
    private val hashPattern=Regex("[a-f0-9]{64}")
    internal data class Part(val remote:String,val name:String,val sha:String)

    private fun regular(file:File)=Files.isRegularFile(file.toPath(),LinkOption.NOFOLLOW_LINKS)
    private fun validateParts(id:String,parts:List<Part>){
        require(basename.matches(id)&&parts.isNotEmpty())
        require(parts.all { basename.matches(it.remote)&&basename.matches(it.name)&&it.name!="ready"&&hashPattern.matches(it.sha) })
        require(parts.map{it.name}.toSet().size==parts.size)
    }
    private fun verified(file:File,part:Part):Boolean=runCatching {
        if(!regular(file)||file.length() !in 1L..LIMIT)return@runCatching false
        val hash=MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use {input->
            val bytes=ByteArray(65536);var count=0L
            while(true){
                val n=input.read(bytes);if(n<0)break
                check(n>0);count+=n;check(count<=LIMIT)
                hash.update(bytes,0,n)
            }
            count==file.length()&&count>0&&hash.digest().lowerHex()==part.sha
        }
    }.getOrDefault(false)

    internal fun ready(folder:File,id:String,parts:List<Part>):Boolean=runCatching {
        validateParts(id,parts)
        val marker=File(folder,"ready")
        Files.isDirectory(folder.toPath(),LinkOption.NOFOLLOW_LINKS)&&regular(marker)&&
            marker.length()==id.toByteArray(Charsets.UTF_8).size.toLong()&&marker.readText()==id&&
            parts.all {part->File(folder,part.name).let {regular(it)&&it.length() in 1L..LIMIT}}
    }.getOrDefault(false)

    /** Delete only the exact catalog-owned files and generated stage names.
     * Validate the complete directory before touching any existing member. */
    internal fun remove(folder:File,id:String,parts:List<Part>){
        validateParts(id,parts)
        val path=folder.toPath()
        if(!Files.exists(path,LinkOption.NOFOLLOW_LINKS))return
        check(Files.isDirectory(path,LinkOption.NOFOLLOW_LINKS)){"Invalid speech model directory: "+id}
        val allowed=parts.map {it.name}.toSet()+"ready"
        val temporary=Regex("(?:download-|ready-)[0-9]+\\.part")
        val members=checkNotNull(folder.listFiles()){"Cannot list speech model: "+id}
        for(file in members)check(regular(file)&&(file.name in allowed||temporary.matches(file.name))){
            "Unexpected speech model member: "+id+"/"+file.name
        }
        val marker=File(folder,"ready")
        if(marker.exists())Files.delete(marker.toPath())
        for(file in members)if(file.name!="ready")Files.delete(file.toPath())
        Files.delete(path)
    }

    private fun replace(source:File,dest:File){
        // Both paths are in the exact same private directory. Never
        // truncate a previously valid member until replacement is verified.
        Files.move(source.toPath(),dest.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
    }
    private fun writeVerified(input:InputStream,temp:File,part:Part){
        val hash=MessageDigest.getInstance("SHA-256");var count=0L
        temp.outputStream().buffered().use {out->
            val bytes=ByteArray(65536)
            while(true){
                val n=input.read(bytes);if(n<0)break
                check(n>0);count+=n;check(count<=LIMIT)
                hash.update(bytes,0,n);out.write(bytes,0,n)
            }
            check(count>0&&hash.digest().lowerHex()==part.sha)
        }
    }
    /** Caller owns the actual install; fetch calls consume exactly one
     * body for each missing/corrupt member and closes its connection.
     * No partial resume, network retry loop or additional background job. */
    internal fun install(folder:File,id:String,parts:List<Part>,fetch:(Part,(InputStream)->Unit)->Unit){
        validateParts(id,parts)
        check(Files.isDirectory(folder.toPath(),LinkOption.NOFOLLOW_LINKS)||folder.mkdirs())
        check(Files.isDirectory(folder.toPath(),LinkOption.NOFOLLOW_LINKS))
        val ready=File(folder,"ready")
        val missing=parts.filterNot{verified(File(folder,it.name),it)}
        if(missing.isNotEmpty()&&Files.exists(ready.toPath(),LinkOption.NOFOLLOW_LINKS)){
            // Production calls this only for incomplete installs; in an
            // explicit repair, never claim Ready while a member is invalid.
            Files.delete(ready.toPath())
        }
        for(part in missing){
            val temp=File.createTempFile("download-",".part",folder)
            try {
                var consumed=false
                fetch(part){input->
                    check(!consumed);writeVerified(input,temp,part);consumed=true
                }
                check(consumed)
                replace(temp,File(folder,part.name))
            } finally {temp.delete()}
        }
        // All members were either digest-verified above or verified while
        // streaming and then atomically installed. Do not re-read them all.
        if(regular(ready)&&ready.length()==id.toByteArray(Charsets.UTF_8).size.toLong()&&ready.readText()==id)return
        val temp=File.createTempFile("ready-",".part",folder)
        try {temp.writeText(id);replace(temp,ready)} finally {temp.delete()}
    }

    internal fun fetch(base:String,part:Part,consume:(InputStream)->Unit){
        val connection=URL(base+part.remote).openConnection() as HttpURLConnection
        connection.connectTimeout=15000
        connection.readTimeout=30000
        try {
            check(connection.responseCode==200&&connection.url.protocol=="https")
            val declared=connection.contentLengthLong
            check(declared<0||declared in 1L..LIMIT)
            connection.inputStream.use(consume)
        } finally {connection.disconnect()}
    }
}
