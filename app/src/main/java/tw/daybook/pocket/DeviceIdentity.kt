package tw.daybook.pocket

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey

/** A separate, non-exportable signing identity. No shared secrets or bearer tokens on disk. */
internal object DeviceIdentity {
    const val PRIVATE="registered-device"
    val origin get()=BuildConfig.GATEWAY
    val available get()=GatewayProof.accepts(origin)
    private val alias get()="daybook-live-"+GatewayProof.hash(origin)
    private fun store()=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
    private fun prefs(context:Context)=context.getSharedPreferences("live-device",Context.MODE_PRIVATE)
    fun registered(context:Context)=available && prefs(context).getBoolean(alias,false)
    fun mark(context:Context,enabled:Boolean):Boolean {
        // Registration reports success only after the flag is committed to disk.
        val change=prefs(context).edit()
        change.putBoolean(alias,enabled)
        return change.commit()
    }

    @Synchronized fun publicKey():String {
        require(available)
        val existing=store().getCertificate(alias)?.publicKey
        val key=existing ?: KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA,"AndroidKeyStore").run {
            initialize(KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_SIGN)
                .setKeySize(2048).setDigests(KeyProperties.DIGEST_SHA256)
                .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1)
                .setUnlockedDeviceRequired(true).build())
            generateKeyPair().public
        }
        return GatewayProof.encode(key.encoded)
    }
    fun sign(sdp:String):GatewayProof.Proof {
        check(available)
        val key=store().getKey(alias,null) as? PrivateKey ?: throw GatewayFailure(403)
        return GatewayProof.issue(origin,sdp,key)
    }
}
