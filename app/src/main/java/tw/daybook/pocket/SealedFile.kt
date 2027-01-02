package tw.daybook.pocket

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Per-folder ciphertext outside backups. The purpose and folder are authenticated, never stored. */
internal class SealedFile(context:Context,purpose:String,folder:String,private val limit:Long){
    private companion object {
        const val ALIAS="daybook.cards.v1"
        // All purposes share one key. Two first writes must never replace each other's key.
        val keyLock=Any()
    }
    private val tag=MessageDigest.getInstance("SHA-256").digest(("$purpose-v1/"+folder).toByteArray())
    private val file=AtomicFile(File(context.noBackupFilesDir,"$purpose-"+tag.joinToString(""){"%02x".format(it)}))
    private fun key(create:Boolean):SecretKey=synchronized(keyLock){
        val store=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
        (store.getKey(ALIAS,null) as? SecretKey)?.let{return it}
        check(create)
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").run{
            init(KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }
    /** Null means never written. A damaged or foreign file throws and is left untouched. */
    fun <T> read(decode:(ByteArray)->T):T?{
        if(!file.baseFile.exists())return null
        require(file.baseFile.length() in 29L..limit)
        val data=file.readFully()
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE,key(false),GCMParameterSpec(128,data,0,12))
        cipher.updateAAD(tag)
        val bytes=cipher.doFinal(data,12,data.size-12)
        return try{decode(bytes)}finally{bytes.fill(0)}
    }
    /** Takes ownership of the clear bytes and erases them. */
    fun write(bytes:ByteArray){
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        val sealed=try{
            cipher.init(Cipher.ENCRYPT_MODE,key(true))
            cipher.updateAAD(tag)
            cipher.doFinal(bytes)
        }finally{bytes.fill(0)}
        check(cipher.iv.size==12)
        val out=file.startWrite()
        try{
            out.write(cipher.iv);out.write(sealed)
            file.finishWrite(out)
        }catch(e:Exception){file.failWrite(out);throw e}
    }
    fun delete()=file.delete()
}
