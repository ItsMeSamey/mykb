package dev.mykb

import android.system.Os
import android.system.OsConstants
import android.os.ParcelFileDescriptor
import java.security.MessageDigest
import java.io.File
import java.security.PublicKey
import java.net.URL

/** Separate swipe worker. V1 catalog, activation and learning stay independent. */
internal object FrozenCCache {
    // Pin the signed supplement independently of the V1 catalog.
    internal const val approvedCatalogSha256="ac5a4821c2f5884b9326e137962b122e468bfca622bc06dc268e7485530db9e0"
    internal val enabled get()=approvedCatalogSha256.length==64
    private const val release="keyboard-model-c-v2"
    private const val packSha="0cbf2175cb3188cda724b610317d0ad7fbda8243451d4df54d5f518821ecf064"
    private const val assetRoot="https://raw.githubusercontent.com/ItsMeSamey/mykb/main/models/$release/"
    data class Candidate(val dir:File,val model:FrozenCModel):AutoCloseable {
        override fun close()=model.close()
    }
    private fun directory(path:File){
        check(path.mkdir()||path.isDirectory)
        // Parent owned private app directory; reject symlink explicitly.
        val st=Os.lstat(path.absolutePath)
        check(android.system.OsConstants.S_ISDIR(st.st_mode)&&st.st_uid==Os.getuid())
        if((st.st_mode and 511)!=448)Os.chmod(path.absolutePath,448) // 0700, no unchanged write
    }
    private fun writeExact(path:File,bytes:ByteArray){
        check(!path.exists())
        stagePartial(path){partial->
            partial.outputStream().use{out->out.write(bytes);out.fd.sync()}
            Os.chmod(partial.absolutePath,256)
        }
    }
    // Caller holds the exclusive download lock. Only replace an abandoned
    // private temporary file, never a complete asset or a published inode.
    private fun stagePartial(target:File,write:(File)->Unit){
        val partial=File(target.parentFile,target.name+".part")
        val st=try{Os.lstat(partial.path)}catch(e:android.system.ErrnoException){
            if(e.errno!=OsConstants.ENOENT)throw e
            null
        }
        if(st!=null){
            check(OsConstants.S_ISREG(st.st_mode)&&st.st_uid==Os.getuid()&&st.st_nlink.toLong()==1L)
            check(partial.delete())
        }
        check(!target.exists() && partial.createNewFile())
        try{
            write(partial)
            check(!target.exists() && partial.renameTo(target))
        }finally{partial.delete()}
    }
    private fun matches(path:File,length:Long,expected:String):Boolean=runCatching {
        val fd=Os.open(path.absolutePath,OsConstants.O_RDONLY or OsConstants.O_CLOEXEC or OsConstants.O_NOFOLLOW,0)
        try {
            val before=Os.fstat(fd);check(OsConstants.S_ISREG(before.st_mode)&&before.st_uid==Os.getuid()&&
                (before.st_mode and 511)==256&&before.st_nlink.toLong()==1L&&before.st_size==length)
            val hash=MessageDigest.getInstance("SHA-256");var count=0L
            ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.dup(fd)).use{input->
                val bytes=ByteArray(32768)
                while(true){val n=input.read(bytes);if(n<0)break;count+=n;check(count<=length);hash.update(bytes,0,n)}
            }
            val after=Os.fstat(fd)
            count==length&&hash.digest().joinToString(""){"%02x".format(it.toInt() and 255)}==expected&&
                before.st_dev==after.st_dev&&before.st_ino==after.st_ino&&before.st_size==after.st_size&&
                before.st_mtim.tv_sec==after.st_mtim.tv_sec&&before.st_mtim.tv_nsec==after.st_mtim.tv_nsec&&
                before.st_ctim.tv_sec==after.st_ctim.tv_sec&&before.st_ctim.tv_nsec==after.st_ctim.tv_nsec
        }finally{Os.close(fd)}
    }.getOrDefault(false)
    private fun metadataHash(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it.toInt() and 255)}
    private fun asset(part:KeyboardModels.Part,partial:File){
        val conn=URL(assetRoot+part.name).openConnection() as java.net.HttpURLConnection
        try {
            conn.instanceFollowRedirects=false
            conn.connectTimeout=10000;conn.readTimeout=15000
            check(conn.responseCode==200&&conn.url.protocol=="https")
            val declared=conn.contentLengthLong;check(declared<0||declared==part.length)
            conn.inputStream.use{KeyboardModels.writePart(it,partial,part)}
        }finally{conn.disconnect()}
    }
    /** Signed bytes obtained by caller from the official C catalog
     * endpoint; trusted key pinned by release owner, not read from catalog.
     * Fetch callback is exact two named assets; default fixed official URL. */
    internal fun prepareCandidate(root:File,manifest:ByteArray,signature:ByteArray,trustedKey:PublicKey,
                                  ownerGeneration:Long,
                                  fetch:(KeyboardModels.Part,File)->Unit=::asset):Candidate {
        // Copy bounded metadata before signature verification so caller
        // cannot replace the catalog while staging or reopening it.
        require(manifest.size<=1024&&signature.size==256)
        val raw=manifest.copyOf();val sig=signature.copyOf()
        val notice=FrozenCModel.inspectCatalog(raw,sig,trustedKey)
        val parts=listOf(KeyboardModels.Part("selected-c.pack",21644452L,packSha),
            KeyboardModels.Part("NOTICE.txt",notice.size,notice.sha))
        directory(root)
        java.io.RandomAccessFile(File(root,"download.lock"),"rw").use{lock->
            lock.channel.lock().use{
                val target=File(root,release)
                fun open(dir:File)=FrozenCModel.openCandidate(File(dir,"selected-c.pack"),File(dir,"NOTICE.txt"),raw,sig,trustedKey,ownerGeneration)
                if(target.exists()){
                    // A release identity is immutable. A conflicting cache
                    // directory is not overwritten or silently activated.
                    val dir=Os.lstat(target.absolutePath)
                    check(android.system.OsConstants.S_ISDIR(dir.st_mode)&&dir.st_uid==Os.getuid())
                    val m=File(target,"catalog.txt");val s=File(target,"catalog.sig")
                    check(matches(m,raw.size.toLong(),metadataHash(raw))&&matches(s,256L,metadataHash(sig)))
                    return Candidate(target,open(target))
                }
                val stage=File(root,"$release.part");directory(stage)
                // Only private staged files; never mutate a published inode.
                for(part in parts){
                    val final=File(stage,part.name)
                    if(matches(final,part.length,part.sha))continue
                    stagePartial(final){partial->
                        fetch(part,partial);Os.chmod(partial.absolutePath,256)
                        check(matches(partial,part.length,part.sha))
                    }
                }
                val model=open(stage)
                try {
                    val m=File(stage,"catalog.txt");val s=File(stage,"catalog.sig")
                    if(!matches(m,raw.size.toLong(),metadataHash(raw)))writeExact(m,raw)
                    if(!matches(s,256L,metadataHash(sig)))writeExact(s,sig)
                    check(!target.exists()&&stage.renameTo(target))
                    return Candidate(target,model)
                }catch(e:Throwable){model.close();throw e}
            }
        }
    }

    // Same public identity as the official keyboard release. Neither the
    // HTTPS response nor a cached catalog can choose a verification key.
    private const val publicKey="MIIBIjANBgkqhkiG9w0BAQEFAAOCAQ8AMIIBCgKCAQEAugd0gP85LHTVe3To22XcnaYbjcEHw1OamVZQiw5UEJsbfIHwFnUg7WNOQ8Be73PwYpN2wKSXH2hMjEZCm/cadgnnlCbH4B931C6U0y1ZPRqCP+y2tULoE6x1H01girnzEbxPXR9x7xRRpa5Hgk7hzaiVoGBDjzJd/MIW8u6M5Kc0YE1DkIAebmj2PgK71U4zsFWv/d7BB6CDkY8LyFlhwPkyNwBUqVpCFpHFVPPYcD2vYubRvTtfVoNWV5gEw+hVoIYkQY/5kApkmCe1KB2bE6lEZRDE8Gcq7uReqWJTx2nKpvCrKz/chYv88CzLVqp1cnpbLfMg0IUreF/H3zwqpwIDAQAB"
    internal fun official(context:android.content.Context):Candidate {
        check(enabled)
        val root=File(context.noBackupFilesDir,"keyboard-supplement")
        val local=File(root,release)
        val cached=local.exists()
        fun read(name:String,max:Int):ByteArray {
            fun bounded(input:java.io.InputStream):ByteArray {
                val bytes=ByteArray(max+1)
                var used=0
                while(used<bytes.size){
                    val n=input.read(bytes,used,bytes.size-used)
                    if(n<0)break
                    used+=n
                }
                check(used in 1..max)
                return bytes.copyOf(used)
            }
            if(cached){
                val file=File(local,name)
                check(OsConstants.S_ISREG(Os.lstat(file.path).st_mode))
                return file.inputStream().use(::bounded)
            }
            val service=context.getSystemService(android.net.ConnectivityManager::class.java)
            check(service!=null && !service.isActiveNetworkMetered)
            val c=URL(assetRoot+name).openConnection() as java.net.HttpURLConnection
            try{
                c.instanceFollowRedirects=false
                c.connectTimeout=10000;c.readTimeout=15000
                check(c.responseCode==200)
                return c.inputStream.use(::bounded)
            }finally{c.disconnect()}
        }
        val public=java.security.KeyFactory.getInstance("RSA").generatePublic(
            java.security.spec.X509EncodedKeySpec(java.util.Base64.getDecoder().decode(publicKey)))
        val catalog=read("catalog.txt",1024)
        check(metadataHash(catalog)==approvedCatalogSha256)
        return prepareCandidate(root,catalog,read("catalog.sig",256),public,1L)
    }
}
