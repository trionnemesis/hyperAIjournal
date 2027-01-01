package tw.daybook.pocket

import java.io.*
import java.security.SecureRandom
import java.time.LocalDate
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.*

internal object CardCodec{
    fun encode(state:Cards,format:Int=2):ByteArray{
        val buffer=ByteArrayOutputStream()
        DataOutputStream(buffer).use{out->with(out){
            writeInt(format);writeInt(state.rows.size)
            for(c in state.rows){
                writeUTF(c.id.toString());writeInt(c.version);writeUTF(c.kind.name);writeUTF(c.body)
                writeBoolean(c.source!=null);c.source?.let{writeUTF(it.toString())}
                writeLong(c.updated)
                if(format==2){writeUTF(c.privacy.name);writeLong(c.until?.toEpochDay()?:Long.MIN_VALUE)}
            }
            writeInt(state.hidden.size)
            state.hidden.forEach{writeUTF(it.toString())}
        }}
        return buffer.toByteArray()
    }
    fun decode(data:ByteArray)=DataInputStream(data.inputStream()).use{stream->with(stream){
        val format=readInt()
        require(format in 1..2)
        val rows=List(readInt().also{require(it in 0..500)}){
            Confirmed(UUID.fromString(readUTF()),readInt(),Kind.valueOf(readUTF()),readUTF(),
                if(readBoolean())UUID.fromString(readUTF()) else null,readLong(),
                if(format==2)Privacy.valueOf(readUTF()) else Privacy.MANUAL,
                if(format==2)readLong().takeUnless{it==Long.MIN_VALUE}?.let{LocalDate.ofEpochDay(it)} else null)
        }
        val hidden=List(readInt().also{require(it in 0..20000)}){UUID.fromString(readUTF())}
        require(read()==-1)
        Cards(rows,hidden.toSet())
    }}
}

internal object Portable{
    const val MAX=1500000
    private val magic="DAYBK001".toByteArray()
    private fun cipher(header:ByteArray,pass:CharArray,mode:Int):Cipher{
        require(pass.size in 12..128 && pass.any{!it.isWhitespace()})
        val spec=PBEKeySpec(pass,header.copyOfRange(8,24),600000,256)
        val key=try{SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded}
            finally{spec.clearPassword()}
        return try{Cipher.getInstance("AES/GCM/NoPadding").apply{
            init(mode,SecretKeySpec(key,"AES"),GCMParameterSpec(128,header,24,12))
            updateAAD(header)
        }}finally{key.fill(0)}
    }
    fun seal(state:Cards,pass:CharArray):ByteArray{
        val header=magic+ByteArray(28).also{SecureRandom().nextBytes(it)}
        val bytes=CardCodec.encode(state)
        return try{header+cipher(header,pass,Cipher.ENCRYPT_MODE).doFinal(bytes)}finally{bytes.fill(0)}
    }
    fun open(blob:ByteArray,pass:CharArray):Cards{
        require(blob.size in 52..MAX && blob.copyOfRange(0,8).contentEquals(magic))
        val clear=cipher(blob.copyOfRange(0,36),pass,Cipher.DECRYPT_MODE).doFinal(blob,36,blob.size-36)
        return try{CardCodec.decode(clear)}finally{clear.fill(0)}
    }
}
