package io.cobalt.vps

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPublicKeySpec

/** What an old Android lacks, asked of ours by name, against what this machine has. */
class CurvesTest {
    private val ours = Curves()

    @Test
    fun `a named curve's numbers are the right ones`() {
        for (curve in listOf("secp256r1", "secp384r1", "secp521r1")) {
            val (mine, theirs) = listOf(AlgorithmParameters.getInstance("EC", ours), AlgorithmParameters.getInstance("EC")).map {
                it.init(ECGenParameterSpec(curve))
                it.getParameterSpec(ECParameterSpec::class.java)
            }
            assertEquals(listOf(theirs.curve, theirs.generator, theirs.order, theirs.cofactor), listOf(mine.curve, mine.generator, mine.order, mine.cofactor))
        }
    }

    @Test
    fun `ECDSA is another name for EC`() {
        val key = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair().public as ECPublicKey
        assertEquals(key, KeyFactory.getInstance("ECDSA", ours).generatePublic(ECPublicKeySpec(key.w, key.params)))
    }
}
