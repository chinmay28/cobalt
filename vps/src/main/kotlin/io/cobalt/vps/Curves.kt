package io.cobalt.vps

import java.security.AlgorithmParametersSpi
import java.security.Key
import java.security.KeyFactory
import java.security.KeyFactorySpi
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.Provider
import java.security.PublicKey
import java.security.Security
import java.security.interfaces.ECPublicKey
import java.security.spec.AlgorithmParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.InvalidParameterSpecException
import java.security.spec.KeySpec

/**
 * What the SSH library asks a device for by names not every device answers
 * to: "ECDSA" for the key factory that is "EC", and the parameters of a named
 * curve, which Android has had only since version 8. It goes after every
 * provider the device has, so it is asked only for what they lack, and does
 * no cryptography of its own.
 */
@Suppress("DEPRECATION") // The one that takes a String came with Android 9.
internal class Curves : Provider(NAME, 1.0, "Names for what this device has") {
    init {
        put("KeyFactory.ECDSA", Factory::class.java.name)
        put("AlgorithmParameters.EC", Parameters::class.java.name)
    }

    class Factory : KeyFactorySpi() {
        private val ec = KeyFactory.getInstance("EC")
        override fun engineGeneratePublic(spec: KeySpec): PublicKey = ec.generatePublic(spec)
        override fun engineGeneratePrivate(spec: KeySpec): PrivateKey = ec.generatePrivate(spec)
        override fun <T : KeySpec> engineGetKeySpec(key: Key, type: Class<T>): T = ec.getKeySpec(key, type)
        override fun engineTranslateKey(key: Key): Key = ec.translateKey(key)
    }

    /** A named curve's numbers, read off a key made on it. */
    class Parameters : AlgorithmParametersSpi() {
        private var spec: ECParameterSpec? = null
        override fun engineInit(params: AlgorithmParameterSpec) {
            val key = try {
                KeyPairGenerator.getInstance("EC").apply { initialize(params) }.generateKeyPair().public
            } catch (e: Exception) {
                throw InvalidParameterSpecException(e.message)
            }
            spec = (key as ECPublicKey).params
        }

        override fun <T : AlgorithmParameterSpec> engineGetParameterSpec(type: Class<T>): T =
            spec?.takeIf(type::isInstance)?.let(type::cast) ?: throw InvalidParameterSpecException("no ${type.simpleName}")

        override fun engineInit(encoded: ByteArray) = throw java.io.IOException("not kept encoded")
        override fun engineInit(encoded: ByteArray, format: String?) = throw java.io.IOException("not kept encoded")
        override fun engineGetEncoded(): ByteArray = throw java.io.IOException("not kept encoded")
        override fun engineGetEncoded(format: String?): ByteArray = throw java.io.IOException("not kept encoded")
        override fun engineToString(): String = "EC"
    }

    companion object {
        const val NAME = "CobaltCurves"

        fun offer() {
            if (Security.getProvider(NAME) == null) Security.addProvider(Curves())
        }
    }
}
