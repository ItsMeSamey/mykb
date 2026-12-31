package dev.mykb

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors

/** One private disk generation, shared by stock and personal predictors. */
internal object KeyboardModels {
    private const val catalogUrl="https://raw.githubusercontent.com/ItsMeSamey/mykb/main/models/catalog.json"
    private const val modelRoot="https://raw.githubusercontent.com/ItsMeSamey/mykb/main/models/"
    private const val maxCatalog=16384
    private val bundledCatalog="""{
  "format": 1,
  "version": 1,
  "release": "keyboard-model-v1",
  "files": [
    {
      "name": "context.bin",
      "bytes": 4988751,
      "sha256": "06066d17f2dd0c4c8bce8627f0bd8e4c7d528f7e5304cdd938735a55c3e75ab5"
    },
    {
      "name": "letters.bin",
      "bytes": 4300800,
      "sha256": "b1d25d454caca546bfc4ce3aa311f880579215f4f5c612dfdfad9fc6a40f8517"
    },
    {
      "name": "trace.bin",
      "bytes": 1510144,
      "sha256": "1ec04b994b2630f6ae2558a186724ce4097921986a13b75391d5301a5d058e01"
    },
    {
      "name": "fusion.bin",
      "bytes": 64,
      "sha256": "0e0c8f1066eadcace400dd25e14a3867fb6c313095e113d333efab6849d929ef"
    },
    {
      "name": "words.bin",
      "bytes": 6229240,
      "sha256": "45897f61cc9c030907c3b82457d3f52f9b6896b2eda8a76a1c087265f84dafc0"
    },
    {
      "name": "NOTICE.txt",
      "bytes": 88102,
      "sha256": "c355f893ea218a03f504a0564081f34f9c81f04eaa9c148fb012a2efac19ce33"
    }
  ],
  "modelId": "batch1-06b71c5e26474955",
  "weightsDigest": "978ddfa524abf367d06c2ca982b30dbb6920e7c2a9c6e3fa3d8141803ab03fec"
}
""".trimIndent()
    private val names=setOf("context.bin","letters.bin","trace.bin","fusion.bin","words.bin","NOTICE.txt")
    internal fun modelAssetUrl(version:Int,generation:String,name:String):String {
        check(version>0 && generation=="keyboard-model-v$version" && name in names)
        return modelRoot+generation+"/"+name
    }
    internal data class Part(val name:String,val length:Long,val sha:String)
    internal data class Ref(val dir:File,val modelId:String)
    internal data class Catalog(val version:Int,val release:String,val modelId:String,val weightsDigest:String,val parts:List<Part>,val json:String)
    private val downloads=Executors.newSingleThreadExecutor()
    @Volatile private var verified:Ref?=null
    private var checkedAt=0L
    internal fun parse(text:String):Catalog {
        check(text.length<=maxCatalog)
        val o=JSONObject(text);check(o.getInt("format")==1)
        val version=o.getInt("version");check(version>0)
        val release=o.getString("release");check(release=="keyboard-model-v$version")
        val fs=o.getJSONArray("files");check(fs.length()==names.size)
        val parts=(0 until fs.length()).map { i ->
            val f=fs.getJSONObject(i);val name=f.getString("name");val size=f.getLong("bytes");val hash=f.getString("sha256")
            check(name in names && size in 1L..32L*1024*1024 && hash.matches(Regex("[a-f0-9]{64}")))
            Part(name,size,hash)
        }
        check(parts.map{it.name}.toSet()==names && parts.sumOf{it.length}<=64L*1024*1024)
        val id=o.getString("modelId");check(ModelIdentity.validId(id))
        val fingerprint=MessageDigest.getInstance("SHA-256").digest(parts.filter {it.name!="NOTICE.txt"}.sortedBy{it.name}
            .joinToString(""){"${it.name}:${it.sha}\n"}.toByteArray(Charsets.UTF_8)).lowerHex()
        check(fingerprint==o.getString("weightsDigest"))
        return Catalog(version,release,id,fingerprint,parts,text)
    }
    // Feature queues/projections are encoder-sensitive. Retain them until a
    // generation-specific training namespace is available; never reinterpret them.
    private fun compatible(c:Catalog)=ModelIdentity.compatible(c.modelId,c.weightsDigest)
    private fun valid(dir:File,c:Catalog)=c.parts.all { p ->
        val f=File(dir,p.name);f.isFile && f.length()==p.length && digest(f)==p.sha
    }
    internal fun previous(root:File):Pair<File,Catalog>? =
        newestModelDirectory(root){dir -> runCatching {
            val f=File(dir,"catalog.json");check(f.length() in 1L..maxCatalog.toLong())
            val c=parse(f.readText());check(c.release==dir.name && compatible(c) && valid(dir,c));dir to c
        }.getOrNull()}
    private fun connection(url:String)= (URL(url).openConnection() as java.net.HttpURLConnection).apply {
        connectTimeout=10000;readTimeout=15000;instanceFollowRedirects=false
    }
    private fun current():Catalog {
        val c=connection(catalogUrl)
        try {
            check(c.responseCode==200 && c.url.toString()==catalogUrl)
            val out=java.io.ByteArrayOutputStream()
            c.inputStream.use { input ->
                val b=ByteArray(4096)
                while(true){val n=input.read(b);if(n<0)break;check(out.size()+n<=maxCatalog);out.write(b,0,n)}
            }
            return parse(out.toString("UTF-8"))
        } finally {c.disconnect()}
    }
    fun request(ctx:Context,available:(Ref)->Unit,settled:()->Unit) {
        val application=ctx.applicationContext
        downloads.execute {
            var delivered:Ref?=null
            fun deliver(ref:Ref){
                if(delivered!=ref){delivered=ref;available(ref)}
            }
            try {
                val now=android.os.SystemClock.elapsedRealtime()
                verified?.let { if(now-checkedAt<86400000){deliver(it);return@execute} }
                val root=File(application.noBackupFilesDir,"keyboard-models")
                var fallback=verified
                val result=runCatching {
                    check(root.isDirectory || root.mkdirs())
                    java.io.RandomAccessFile(File(root,"download.lock"),"rw").use { lock ->
                        lock.channel.lock().use {
                            var prior=previous(root)
                            if(prior==null){
                                // Transitional installation only: preserve the exact existing
                                // public bundled model once before it leaves the APK.
                                // No partial directory is created in a model-less APK.
                                val initial=parse(bundledCatalog)
                                val assets=application.assets.list("").orEmpty().toSet()
                                if(compatible(initial) && initial.parts.all{it.name in assets}){
                                    runCatching {
                                        materialize(root,initial){part,partial->
                                            application.assets.open(part.name).use {writePart(it,partial,part)}
                                        }
                                    }.getOrNull()?.let {prior=it to initial}
                                }
                            }
                            val old=prior
                            fallback=old?.let {Ref(it.first,it.second.modelId)}
                            // Use an existing generation immediately while checking for updates.
                            if(old!=null){val ref=Ref(old.first,old.second.modelId);verified=ref;deliver(ref)}
                            checkedAt=now
                            val checked=File(root,"checked")
                            val age=System.currentTimeMillis()-checked.lastModified()
                            if(old!=null && age in 0..86400000L)return@runCatching Ref(old.first,old.second.modelId)
                            val catalog=current()
                            if(!compatible(catalog))return@runCatching fallback
                            if(old!=null && old.second.version>=catalog.version){checked.writeText("");return@runCatching Ref(old.first,old.second.modelId)}
                            val destination=materialize(root,catalog){part,partial->
                                val url=modelAssetUrl(catalog.version,catalog.release,part.name)
                                val conn=connection(url)
                                try {
                                    check(conn.responseCode==200 && conn.url.toString()==url)
                                    val declared=conn.contentLengthLong
                                    check(declared<0 || declared==part.length)
                                    conn.inputStream.use {writePart(it,partial,part)}
                                } finally {conn.disconnect()}
                            }
                            checked.writeText("")
                            Ref(destination,catalog.modelId)
                        }
                    }
                }.getOrElse {fallback}
                if(result!=null){verified=result;deliver(result)}
            } finally {
                settled()
            }
        }
    }
    internal fun writePart(input:java.io.InputStream,partial:File,part:Part){
        val hash=MessageDigest.getInstance("SHA-256")
        partial.outputStream().buffered().use { output ->
            val buf=ByteArray(32768);var count=0L
            while(true){
                val n=input.read(buf);if(n<0)break
                count+=n;check(count<=part.length)
                hash.update(buf,0,n);output.write(buf,0,n)
            }
            check(count==part.length && hash.digest().lowerHex()==part.sha)
        }
    }
    internal fun materialize(root:File,catalog:Catalog,read:(Part,File)->Unit):File {
        val destination=File(root,catalog.release)
        val metadata=File(destination,"catalog.json")
        val previous=runCatching {if(metadata.length() in 1L..maxCatalog.toLong())parse(metadata.readText()) else null}.getOrNull()
        if(previous!=null && previous.version==catalog.version && previous.release==catalog.release &&
            previous.modelId==catalog.modelId && previous.weightsDigest==catalog.weightsDigest &&
            previous.parts.toSet()==catalog.parts.toSet() && valid(destination,catalog))return destination
        val stage=File(root,catalog.release+".part")
        check(stage.isDirectory || stage.mkdirs())
        for(part in catalog.parts){
            val target=File(stage,part.name)
            if(target.isFile && target.length()==part.length && digest(target)==part.sha)continue
            val partial=File(stage,part.name+".part")
            try {read(part,partial);check(partial.renameTo(target))} finally {partial.delete()}
        }
        check(valid(stage,catalog))
        Model().use {it.seed(catalog.modelId){name->File(stage,name).inputStream()};check(it.ready)}
        File(stage,"catalog.json").writeText(catalog.json)
        val retired=if(destination.exists())File(root,catalog.release+".invalid-"+System.nanoTime()) else null
        if(retired!=null)check(destination.renameTo(retired))
        if(!stage.renameTo(destination)){
            if(retired!=null)retired.renameTo(destination)
            error("Cannot publish keyboard model generation")
        }
        // Only exact public model files from our own quarantined generation.
        if(retired!=null){
            catalog.parts.forEach {File(retired,it.name).delete()}
            File(retired,"catalog.json").delete()
            retired.delete()
        }
        return destination
    }
    private fun digest(file:File):String {
        val hash=MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buf=ByteArray(32768)
            while(true){val n=input.read(buf);if(n<0)break;hash.update(buf,0,n)}
        }
        return hash.digest().lowerHex()
    }
}
