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
    private val owners=ModelCacheOwners<Ref>()
    private val releaseName=Regex("keyboard-model-v([1-9][0-9]*)")
    private val retiredName=Regex("(keyboard-model-v([1-9][0-9]*))\\.retired-([a-f0-9]{64})")
    private val diskMonitor=Any()
    private inline fun <T> withDiskLock(root:File,action:()->T):T=synchronized(diskMonitor) {
        java.io.RandomAccessFile(File(root,"download.lock"),"rw").use{file->
            file.channel.lock().use{action()}
        }
    }
    private val catalogEpoch=java.util.concurrent.atomic.AtomicLong()
    private val retirement=java.util.concurrent.ThreadPoolExecutor(0,1,30,java.util.concurrent.TimeUnit.SECONDS,
        java.util.concurrent.LinkedBlockingQueue<Runnable>())
    private val retirementDirty=java.util.concurrent.atomic.AtomicBoolean()
    private val retirementScheduled=java.util.concurrent.atomic.AtomicBoolean()
    // Retirement worker only. One availability attempt for a receipt per
    // confirmed active generation and successful official catalog epoch.
    private var retirementStamp:Pair<Ref,Long>?=null
    private val attempted=mutableSetOf<String>()
    internal fun openOwner()=owners.open()
    internal fun ownerSettled(ctx:Context,owner:ModelCacheOwners.Owner<Ref>,ref:Ref,ready:Boolean) {
        owners.complete(owner,ref,ready);scheduleRetirement(ctx)
    }
    internal fun closeOwner(ctx:Context,owner:ModelCacheOwners.Owner<Ref>) {
        owners.close(owner);scheduleRetirement(ctx)
    }
    private fun scheduleRetirement(ctx:Context) {
        val application=ctx.applicationContext
        retirementDirty.set(true)
        if(!retirementScheduled.compareAndSet(false,true))return
        retirement.execute {
            try{
                while(retirementDirty.getAndSet(false)){
                    runCatching {retirementPass(application)}.onFailure{error->
                        android.util.Log.w("MyKb","Model cache retirement deferred: "+error.javaClass.simpleName)
                    }
                }
            }finally{
                retirementScheduled.set(false)
                if(retirementDirty.get())scheduleRetirement(application)
            }
        }
    }
    private fun retirementPass(application:Context) {
        val snapshot=owners.snapshot()
        val active=snapshot.confirmed?:return
        val root=File(application.noBackupFilesDir,"keyboard-models")
        fun stillActive()=owners.snapshot().confirmed==active &&
            Batches.active(application.getSharedPreferences("keyboard",0))==active.modelId
        val stamp=active to catalogEpoch.get()
        if(retirementStamp!=stamp){retirementStamp=stamp;attempted.clear()}
        // Short metadata/receipt-only planning under the existing disk lock.
        val plans=withDiskLock(root) {
            if(!stillActive())emptyList() else planRecognized(root,active,snapshot.protected)
        }
        // The only network request runs outside the downloader executor,
        // disk lock, and owner fence. It cannot stall a new native seed.
        val approved=mutableSetOf<PublicReceipt>()
        for(plan in plans){
            if(!stillActive() || catalogEpoch.get()!=stamp.second)return
            val receipt=plan.receipt
            if(attempted.add(receipt.catalogSha) && publicStillAvailable(receipt))approved.add(receipt)
        }
        if(approved.isEmpty())return
        withDiskLock(root) {
            if(!stillActive() || catalogEpoch.get()!=stamp.second)return@withDiskLock
            pruneRecognized(root,active,owners.snapshot().protected,::stillActive,
                available={it in approved},
                fence={release,action->owners.ifUnprotected(active,{it.dir.name==release}) {
                    stillActive() && action()
                }})
        }
    }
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
    fun request(ctx:Context,available:(Ref)->Unit,settled:()->Unit,owner:ModelCacheOwners.Owner<Ref>?=null) {
        val application=ctx.applicationContext
        downloads.execute {
            var delivered:Ref?=null
            fun deliver(ref:Ref):Boolean {
                if(delivered==ref)return true
                if(owner!=null && !owners.pin(owner,ref,{exactDir(ref.dir)}))return false
                delivered=ref
                try{available(ref)}catch(error:Throwable){
                    if(owner!=null)owners.complete(owner,ref,false)
                    throw error
                }
                return true
            }
            var officialChecked=false
            try {
                if(owner!=null && !owners.isLive(owner))return@execute
                val now=android.os.SystemClock.elapsedRealtime()
                verified?.let {
                    if(now-checkedAt<86400000){
                        if(deliver(it))return@execute
                        // Another owner may retire a now-stale disk ref
                        // before this pin; never keep returning it for a day.
                        if(owner!=null && !owners.isLive(owner))return@execute
                        if(verified==it){verified=null;checkedAt=0L}
                    }
                }
                val root=File(application.noBackupFilesDir,"keyboard-models")
                var fallback=verified
                val result=runCatching {
                    check(root.isDirectory || root.mkdirs())
                    withDiskLock(root) {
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
                            catalogEpoch.incrementAndGet();officialChecked=true
                            if(old!=null && old.second.version>=catalog.version){
                                if(old.second.version==catalog.version)runCatching {recordPublicReceipt(root,old.first,catalog)}
                                checked.writeText("");return@runCatching Ref(old.first,old.second.modelId)
                            }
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
                            runCatching {recordPublicReceipt(root,destination,catalog)}
                            checked.writeText("")
                            Ref(destination,catalog.modelId)
                    }
                }.getOrElse {fallback}
                if(result!=null){verified=result;deliver(result)}
            } finally {
                // Native owner ACK may have arrived before the official
                // catalog check. This genuine opportunity can retry a
                // previously unavailable old receipt, outside the disk lock.
                if(officialChecked)scheduleRetirement(application)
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
    private fun exactFile(f:File)=!java.nio.file.Files.isSymbolicLink(f.toPath()) && f.isFile && f.canonicalFile==f.absoluteFile
    private fun exactDir(f:File)=!java.nio.file.Files.isSymbolicLink(f.toPath()) && f.isDirectory && f.canonicalFile==f.absoluteFile
    private fun catalogAt(dir:File,release:String):Catalog?=runCatching {
        check(exactDir(dir))
        val f=File(dir,"catalog.json");check(exactFile(f) && f.length() in 1L..maxCatalog.toLong())
        parse(f.readText()).also {check(it.release==release && compatible(it))}
    }.getOrNull()

    internal data class PublicAsset(val name:String,val bytes:Long,val sha256:String,val gitBlob:String)
    internal data class PublicReceipt(val release:String,val modelId:String,val catalogSha:String,val assets:List<PublicAsset>)
    private fun receiptDir(root:File)=File(root,".public-receipts")
    private fun receiptFile(root:File,release:String)=File(receiptDir(root),"$release.json")
    private data class AssetDigest(val sha256:String,val gitBlob:String)
    private fun assetDigest(file:File):AssetDigest {
        val sha=MessageDigest.getInstance("SHA-256")
        val git=MessageDigest.getInstance("SHA-1")
        git.update(("blob "+file.length()).toByteArray(Charsets.US_ASCII))
        git.update(0.toByte())
        file.inputStream().buffered().use {input->
            val bytes=ByteArray(32768)
            while(true){
                val n=input.read(bytes);if(n<0)break
                sha.update(bytes,0,n);git.update(bytes,0,n)
            }
        }
        return AssetDigest(sha.digest().lowerHex(),git.digest().lowerHex())
    }
    /** Called only with bytes verified against the official HTTPS current
     * catalog. Local imported generations without this receipt stay untouched. */
    internal fun recordPublicReceipt(root:File,dir:File,official:Catalog) {
        check(exactDir(root) && exactDir(dir) && dir.parentFile==root && dir.name==official.release)
        val metadata=File(dir,"catalog.json")
        check(exactFile(metadata) && digest(metadata)==MessageDigest.getInstance("SHA-256").digest(official.json.toByteArray(Charsets.UTF_8)).lowerHex())
        if(publicReceipt(root,official,metadata)!=null)return
        val receiptRoot=receiptDir(root)
        check(exactDir(receiptRoot) || (!receiptRoot.exists() && !java.nio.file.Files.isSymbolicLink(receiptRoot.toPath()) && receiptRoot.mkdir()))
        val assets=org.json.JSONArray()
        for(part in official.parts){
            val file=File(dir,part.name);check(exactFile(file) && file.length()==part.length)
            val hash=assetDigest(file);check(hash.sha256==part.sha)
            assets.put(JSONObject().put("name",part.name).put("bytes",part.length).put("sha256",part.sha).put("gitBlob",hash.gitBlob))
        }
        val json=JSONObject().put("release",official.release).put("modelId",official.modelId)
            .put("catalogSha",digest(metadata)).put("assets",assets).toString()
        val destination=receiptFile(root,official.release)
        check(!destination.exists() && !java.nio.file.Files.isSymbolicLink(destination.toPath()) || exactFile(destination))
        if(destination.isFile && destination.readText()==json)return
        val temporary=File(receiptRoot,official.release+".json.part-"+System.nanoTime())
        check(!temporary.exists())
        try {
            java.io.FileOutputStream(temporary).use{it.write(json.toByteArray(Charsets.UTF_8));it.fd.sync()}
            check(temporary.renameTo(destination))
        } finally {temporary.delete()}
    }
    private fun publicReceipt(root:File,old:Catalog,metadata:File):PublicReceipt?=runCatching {
        check(exactDir(receiptDir(root)))
        val f=receiptFile(root,old.release);check(exactFile(f) && f.length() in 1L..8192L)
        val json=JSONObject(f.readText())
        check(json.getString("release")==old.release && json.getString("modelId")==old.modelId)
        val catalogSha=json.getString("catalogSha")
        check(exactFile(metadata) && digest(metadata)==catalogSha)
        val rows=json.getJSONArray("assets")
        check(rows.length()==old.parts.size)
        val assets=(0 until rows.length()).map{i->
            val row=rows.getJSONObject(i)
            val name=row.getString("name");val part=old.parts.single{it.name==name}
            val blob=row.getString("gitBlob");check(blob.matches(Regex("[a-f0-9]{40}")))
            check(row.getLong("bytes")==part.length && row.getString("sha256")==part.sha)
            PublicAsset(name,part.length,part.sha,blob)
        }
        check(assets.map{it.name}.toSet()==names)
        PublicReceipt(old.release,old.modelId,catalogSha,assets)
    }.getOrNull()

    /** Verify availability without downloading model payloads. Official Git
     * blob metadata is matched to the local verified download receipt. */
    private fun publicStillAvailable(receipt:PublicReceipt):Boolean=runCatching {
        val url="https://api.github.com/repos/ItsMeSamey/mykb/contents/models/"+receipt.release+"?ref=main"
        val conn=(URL(url).openConnection() as java.net.HttpURLConnection).apply {
            instanceFollowRedirects=false;connectTimeout=5000;readTimeout=5000
            setRequestProperty("Accept","application/vnd.github+json")
            setRequestProperty("User-Agent","MyKB")
        }
        try {
            check(conn.responseCode==200 && conn.url.toString()==url)
            val bytes=java.io.ByteArrayOutputStream()
            conn.inputStream.use{input->
                val b=ByteArray(4096)
                while(true){val n=input.read(b);if(n<0)break;check(bytes.size()+n<=32768);bytes.write(b,0,n)}
            }
            val rows=org.json.JSONArray(bytes.toString("UTF-8"))
            check(rows.length()==receipt.assets.size)
            val seen=mutableSetOf<String>()
            for(i in 0 until rows.length()){
                val row=rows.getJSONObject(i);val name=row.getString("name")
                val asset=receipt.assets.single{it.name==name}
                check(seen.add(name) && row.getString("type")=="file" && row.getString("path")=="models/"+receipt.release+"/"+name)
                check(row.getLong("size")==asset.bytes && row.getString("sha")==asset.gitBlob)
                check(row.getString("download_url")==modelRoot+receipt.release+"/"+name)
            }
            seen==names
        } finally {conn.disconnect()}
    }.getOrDefault(false)

    private data class Eligible(val dir:File,val catalog:Catalog,val receipt:PublicReceipt,val retired:Boolean)
    private fun planRecognized(root:File,active:Ref,protected:Set<Ref>):List<Eligible> {
        if(!exactDir(root) || active.dir.parentFile!=root)return emptyList()
        val version=releaseName.matchEntire(active.dir.name)?.groupValues?.get(1)?.toIntOrNull()?:return emptyList()
        val protectedNames=protected.map{it.dir.name}.toSet()+active.dir.name
        return root.listFiles()?.mapNotNull {dir->
            if(!exactDir(dir))return@mapNotNull null
            val retired=retiredName.matchEntire(dir.name)
            val release=retired?.groupValues?.get(1)?:dir.name
            val oldVersion=releaseName.matchEntire(release)?.groupValues?.get(1)?.toIntOrNull()?:return@mapNotNull null
            if(oldVersion>=version || release in protectedNames)return@mapNotNull null
            val members=dir.listFiles()?:return@mapNotNull null
            val old=catalogAt(dir,release)?:return@mapNotNull null
            val metadata=File(dir,"catalog.json")
            val receipt=publicReceipt(root,old,metadata)?:return@mapNotNull null
            if(retired!=null && retired.groupValues[3]!=receipt.catalogSha)return@mapNotNull null
            if(members.any{it.name !in names && it.name!="catalog.json" || !exactFile(it)})return@mapNotNull null
            if(retired==null && members.map{it.name}.toSet()!=names+"catalog.json")return@mapNotNull null
            for(member in members){
                if(member.name=="catalog.json")continue
                val asset=receipt.assets.single{it.name==member.name}
                if(member.length()!=asset.bytes)return@mapNotNull null
            }
            Eligible(dir,old,receipt,retired!=null)
        }.orEmpty()
    }
    /** Caller owns downloader lock, and availability has already been
     * verified outside it. Only known exact members, never recursive delete. */
    internal fun pruneRecognized(root:File,active:Ref,protected:Set<Ref>,stillActive:()->Boolean,
                                 available:(PublicReceipt)->Boolean,
                                 fence:(String,()->Boolean)->Boolean={_,action->action()}) {
        if(!stillActive())return
        val candidates=planRecognized(root,active,protected).filter{available(it.receipt)}
        if(candidates.isEmpty())return
        val current=catalogAt(active.dir,active.dir.name)?:return
        if(current.modelId!=active.modelId || current.parts.any{!exactFile(File(active.dir,it.name))} || !valid(active.dir,current))return
        for(old in candidates){
            if(!stillActive())return
            val members=old.dir.listFiles()?:continue
            val metadata=File(old.dir,"catalog.json")
            if(publicReceipt(root,old.catalog,metadata)!=old.receipt ||
                members.any{it.name !in names && it.name!="catalog.json" || !exactFile(it)})continue
            if(!old.retired && members.map{it.name}.toSet()!=names+"catalog.json")continue
            val validMembers=members.all {member->
                if(member.name=="catalog.json")true else {
                    val asset=old.receipt.assets.single{it.name==member.name}
                    if(member.length()!=asset.bytes)false else {
                        val hash=assetDigest(member)
                        hash.sha256==asset.sha256 && hash.gitBlob==asset.gitBlob
                    }
                }
            }
            if(!validMembers)continue
            // Same download lock excludes materialize/rename. The owner
            // fence covers only atomic rename and at most seven unlinks,
            // after all exact hashes and remote proof have been checked.
            fence(old.catalog.release) retire@{
                if(!stillActive())return@retire false
                val dir=if(old.retired)old.dir else {
                    val target=File(root,old.catalog.release+".retired-"+old.receipt.catalogSha)
                    if(target.exists() || java.nio.file.Files.isSymbolicLink(target.toPath()) || !old.dir.renameTo(target))return@retire false
                    target
                }
                if(!exactDir(dir) || dir.listFiles()?.map{it.name}?.toSet()!=members.map{it.name}.toSet())return@retire false
                for(part in old.catalog.parts){
                    val member=File(dir,part.name)
                    if(member.exists() && (!exactFile(member) || !member.delete()))return@retire false
                }
                val m=File(dir,"catalog.json")
                if(!stillActive() || !exactFile(m) || !m.delete() || !dir.delete())return@retire false
                val receipt=receiptFile(root,old.catalog.release)
                if(exactFile(receipt))receipt.delete()
                true
            }
        }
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
