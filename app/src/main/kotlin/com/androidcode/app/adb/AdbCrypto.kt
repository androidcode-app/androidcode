package com.androidcode.app.adb

import android.content.Context
import android.util.Base64
import org.lsposed.hiddenapibypass.HiddenApiBypass
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Principal
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPrivateCrtKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.RSAPublicKeySpec
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509TrustManager
import java.net.Socket

class AdbKey(context: Context, private val name: String = "androidcode") {
    private val file = File(context.filesDir, "adb_key")
    val privateKey: RSAPrivateCrtKey
    val publicKey: RSAPublicKey
    val certificate: X509Certificate
    val adbPublicKey: ByteArray

    init {
        val loaded = load()
        if (loaded != null) {
            privateKey = loaded.first
            publicKey = loaded.second
        } else {
            val generator = KeyPairGenerator.getInstance("RSA")
            generator.initialize(2048)
            val pair = generator.generateKeyPair()
            privateKey = pair.private as RSAPrivateCrtKey
            publicKey = KeyFactory.getInstance("RSA").generatePublic(
                RSAPublicKeySpec(privateKey.modulus, privateKey.publicExponent)
            ) as RSAPublicKey
            file.writeBytes(privateKey.encoded)
        }
        certificate = buildCertificate(publicKey, privateKey)
        adbPublicKey = encodePublicKey(publicKey, name)
    }

    private fun load(): Pair<RSAPrivateCrtKey, RSAPublicKey>? {
        if (!file.exists()) return null
        return runCatching {
            val key = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(file.readBytes())) as RSAPrivateCrtKey
            val pub = KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(key.modulus, key.publicExponent)) as RSAPublicKey
            key to pub
        }.getOrNull()
    }

    fun signToken(token: ByteArray): ByteArray {
        val info = byteArrayOf(
            0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14
        )
        val size = privateKey.modulus.bitLength() / 8
        val padding = size - 3 - info.size - token.size
        if (padding < 8) error("ADB token is too large")
        val block = ByteArray(size)
        block[0] = 0
        block[1] = 1
        for (i in 0 until padding) block[2 + i] = 0xff.toByte()
        block[2 + padding] = 0
        info.copyInto(block, 3 + padding)
        token.copyInto(block, 3 + padding + info.size)
        val signature = BigInteger(1, block).modPow(privateKey.privateExponent, privateKey.modulus)
        return toFixed(signature, size)
    }

    val sslContext: SSLContext by lazy {
        runCatching {
            HiddenApiBypass.setHiddenApiExemptions("Lcom/android/org/conscrypt/Conscrypt;")
        }
        val keyManager = object : X509ExtendedKeyManager() {
            private val alias = "key"

            override fun chooseClientAlias(keyTypes: Array<out String>, issuers: Array<out Principal>?, socket: Socket?): String? {
                return if (keyTypes.any { it == "RSA" }) alias else null
            }

            override fun getCertificateChain(alias: String?): Array<X509Certificate>? {
                return if (alias == "key") arrayOf(certificate) else null
            }

            override fun getPrivateKey(alias: String?): PrivateKey? {
                return if (alias == "key") privateKey else null
            }

            override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null
            override fun getServerAliases(keyType: String, issuers: Array<out Principal>?): Array<String>? = null
            override fun chooseServerAlias(keyType: String, issuers: Array<out Principal>?, socket: Socket?): String? = null
        }
        val trustManager = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val context = SSLContext.getInstance("TLS")
        context.init(arrayOf(keyManager), arrayOf(trustManager), SecureRandom())
        context
    }

    fun exportKeyingMaterial(socket: SSLSocket): ByteArray {
        runCatching { HiddenApiBypass.setHiddenApiExemptions("Lcom/android/org/conscrypt/Conscrypt;") }
        val cls = Class.forName("com.android.org.conscrypt.Conscrypt")
        val method = cls.getDeclaredMethod(
            "exportKeyingMaterial", SSLSocket::class.java, String::class.java, ByteArray::class.java, Int::class.javaPrimitiveType
        )
        method.isAccessible = true
        return method.invoke(null, socket, "adb-label\u0000", null, 64) as ByteArray
    }

    companion object {
        private fun toFixed(value: BigInteger, size: Int): ByteArray {
            val raw = value.toByteArray()
            val out = ByteArray(size)
            val start = if (raw.size > size) raw.size - size else 0
            val len = minOf(raw.size - start, size)
            raw.copyInto(out, size - len, start, start + len)
            return out
        }

        private fun encodePublicKey(key: RSAPublicKey, name: String): ByteArray {
            val modulus = key.modulus
            val r32 = BigInteger.ONE.shiftLeft(32)
            val n0inv = modulus.remainder(r32).modInverse(r32).negate().toInt()
            val r = BigInteger.ONE.shiftLeft(2048)
            val rr = r.modPow(BigInteger.valueOf(2), modulus)
            val buffer = ByteBuffer.allocate(524).order(ByteOrder.LITTLE_ENDIAN)
            buffer.putInt(64)
            buffer.putInt(n0inv)
            putLittle(buffer, modulus)
            putLittle(buffer, rr)
            buffer.putInt(key.publicExponent.toInt())
            val encoded = Base64.encodeToString(buffer.array(), Base64.NO_WRAP)
            return (encoded + " $name\u0000").toByteArray(Charsets.UTF_8)
        }

        private fun putLittle(buffer: ByteBuffer, value: BigInteger) {
            val bytes = ByteArray(256)
            var v = value
            for (i in 0 until 256) {
                bytes[i] = v.toByte()
                v = v.shiftRight(8)
            }
            buffer.put(bytes)
        }

        private fun derLen(size: Int): ByteArray = when {
            size < 128 -> byteArrayOf(size.toByte())
            size < 256 -> byteArrayOf(0x81.toByte(), size.toByte())
            else -> byteArrayOf(0x82.toByte(), (size shr 8).toByte(), size.toByte())
        }

        private fun tlv(tag: Int, content: ByteArray): ByteArray {
            val out = ByteArrayOutputStream()
            out.write(tag)
            out.write(derLen(content.size))
            out.write(content)
            return out.toByteArray()
        }

        private fun seq(vararg parts: ByteArray): ByteArray {
            val out = ByteArrayOutputStream()
            for (p in parts) out.write(p)
            return tlv(0x30, out.toByteArray())
        }

        private fun set(vararg parts: ByteArray): ByteArray {
            val out = ByteArrayOutputStream()
            for (p in parts) out.write(p)
            return tlv(0x31, out.toByteArray())
        }

        private fun integer(value: BigInteger): ByteArray = tlv(0x02, value.toByteArray())
        private fun oid(vararg bytes: Int): ByteArray = tlv(0x06, ByteArray(bytes.size) { bytes[it].toByte() })
        private fun utf8(value: String): ByteArray = tlv(0x0c, value.toByteArray(Charsets.UTF_8))
        private fun utc(value: String): ByteArray = tlv(0x17, value.toByteArray(Charsets.US_ASCII))
        private fun bitString(value: ByteArray): ByteArray = tlv(0x03, byteArrayOf(0) + value)
        private fun nullValue(): ByteArray = byteArrayOf(0x05, 0x00)

        private fun buildCertificate(publicKey: RSAPublicKey, privateKey: RSAPrivateCrtKey): X509Certificate {
            val sha256Rsa = oid(0x2a, 0x86, 0x48, 0x86, 0xf7, 0x0d, 0x01, 0x01, 0x0b)
            val rsaEncryption = oid(0x2a, 0x86, 0x48, 0x86, 0xf7, 0x0d, 0x01, 0x01, 0x01)
            val sigAlg = seq(sha256Rsa, nullValue())
            val name = seq(set(seq(oid(0x55, 0x04, 0x03), utf8("AndroidCode"))))
            val validity = seq(utc("700101000000Z"), utc("491231235959Z"))
            val publicDer = seq(integer(publicKey.modulus), integer(publicKey.publicExponent))
            val spki = seq(seq(rsaEncryption, nullValue()), bitString(publicDer))
            val tbs = seq(
                tlv(0xa0, integer(BigInteger.valueOf(2))),
                integer(BigInteger.ONE),
                sigAlg,
                name,
                validity,
                name,
                spki,
            )
            val signer = Signature.getInstance("SHA256withRSA")
            signer.initSign(privateKey)
            signer.update(tbs)
            val signature = signer.sign()
            val der = seq(tbs, sigAlg, bitString(signature))
            return CertificateFactory.getInstance("X.509")
                .generateCertificate(ByteArrayInputStream(der)) as X509Certificate
        }
    }
}

class Spake2Client(password: ByteArray) {
    private val privateScalar: BigInteger
    private val passwordHash: ByteArray
    private val passwordScalar: BigInteger
    val msg: ByteArray

    init {
        val random = ByteArray(64)
        SecureRandom().nextBytes(random)
        privateScalar = Ed25519.leToBig(random).mod(Ed25519.L).shiftLeft(3)
        passwordHash = MessageDigest.getInstance("SHA-512").digest(password)
        var s = Ed25519.leToBig(passwordHash).mod(Ed25519.L)
        if (s.testBit(0)) s = s.add(Ed25519.L)
        if (s.testBit(1)) s = s.add(Ed25519.L.shiftLeft(1))
        if (s.testBit(2)) s = s.add(Ed25519.L.shiftLeft(2))
        passwordScalar = s
        val p = Ed25519.scalarMult(Ed25519.B, privateScalar)
        val mask = Ed25519.scalarMult(Ed25519.M, passwordScalar)
        msg = Ed25519.encode(Ed25519.add(p, mask))
    }

    fun process(theirMsg: ByteArray): ByteArray {
        if (theirMsg.size != 32) throw IllegalArgumentException("Bad SPAKE2 message")
        val their = Ed25519.decode(theirMsg)
        val peersMask = Ed25519.scalarMult(Ed25519.N, passwordScalar)
        val unmasked = Ed25519.add(their, Ed25519.neg(peersMask))
        val shared = Ed25519.encode(Ed25519.scalarMult(unmasked, privateScalar))
        val digest = MessageDigest.getInstance("SHA-512")
        fun feed(data: ByteArray) {
            val len = ByteArray(8)
            var n = data.size.toLong()
            for (i in 0 until 8) {
                len[i] = (n and 0xff).toByte()
                n = n ushr 8
            }
            digest.update(len)
            digest.update(data)
        }
        feed(Ed25519.CLIENT_NAME)
        feed(Ed25519.SERVER_NAME)
        feed(msg)
        feed(theirMsg)
        feed(shared)
        feed(passwordHash)
        return digest.digest()
    }
}

object Ed25519 {
    val P: BigInteger = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19))
    val L: BigInteger = BigInteger.ONE.shiftLeft(252).add(BigInteger("27742317777372353535851937790883648493"))
    private val D: BigInteger = BigInteger.valueOf(-121665).multiply(BigInteger.valueOf(121666).modInverse(P)).mod(P)
    private val D2: BigInteger = D.shiftLeft(1).mod(P)
    private val SQRT_M1: BigInteger = BigInteger.valueOf(2).modPow(P.subtract(BigInteger.ONE).shiftRight(2), P)
    private val BX: BigInteger = BigInteger("15112221349535400772501151409588531511454012693041857206046113283949847762202")
    private val BY: BigInteger = BigInteger("46316835694926478169428394003475163141307993866256225615783033603165251855960")
    val CLIENT_NAME: ByteArray = "adb pair client\u0000".toByteArray(Charsets.UTF_8)
    val SERVER_NAME: ByteArray = "adb pair server\u0000".toByteArray(Charsets.UTF_8)
    val B: Point = Point(BX, BY, BigInteger.ONE, BX.multiply(BY).mod(P))
    val M: Point = decode(hex("5ada7e4bf6ddd9adb6626d32131c6b5c51a1e347a3478f53cfcf441b88eed12e"))
    val N: Point = decode(hex("10e3df0ae37d8e7a99b5fe74b44672103dbddcbd06af680d71329a11693bc778"))

    data class Point(val x: BigInteger, val y: BigInteger, val z: BigInteger, val t: BigInteger)

    private fun hex(s: String): ByteArray = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    fun leToBig(bytes: ByteArray): BigInteger = BigInteger(1, bytes.reversedArray())

    private fun mul(a: BigInteger, b: BigInteger): BigInteger = a.multiply(b).mod(P)

    fun add(a: Point, b: Point): Point {
        val p1 = mul(a.y.subtract(a.x).mod(P), b.y.subtract(b.x).mod(P))
        val p2 = mul(a.y.add(a.x), b.y.add(b.x))
        val p3 = mul(mul(a.t, D2), b.t)
        val p4 = mul(a.z.shiftLeft(1), b.z)
        val e = p2.subtract(p1).mod(P)
        val f = p4.subtract(p3).mod(P)
        val g = p4.add(p3).mod(P)
        val h = p2.add(p1).mod(P)
        return Point(mul(e, f), mul(g, h), mul(f, g), mul(e, h))
    }

    private fun double(a: Point): Point {
        val x2 = mul(a.x, a.x)
        val y2 = mul(a.y, a.y)
        val z2 = mul(a.z.shiftLeft(1), a.z)
        val d = x2.negate().mod(P)
        val sum = a.x.add(a.y)
        val e = mul(sum, sum).subtract(x2).subtract(y2).mod(P)
        val g = d.add(y2).mod(P)
        val f = g.subtract(z2).mod(P)
        val h = d.subtract(y2).mod(P)
        return Point(mul(e, f), mul(g, h), mul(f, g), mul(e, h))
    }

    fun neg(a: Point): Point = Point(a.x.negate().mod(P), a.y, a.z, a.t.negate().mod(P))

    fun scalarMult(p: Point, scalar: BigInteger): Point {
        var r = Point(BigInteger.ZERO, BigInteger.ONE, BigInteger.ONE, BigInteger.ZERO)
        for (i in scalar.bitLength() - 1 downTo 0) {
            r = double(r)
            if (scalar.testBit(i)) r = add(r, p)
        }
        return r
    }

    fun encode(p: Point): ByteArray {
        val zInv = p.z.modInverse(P)
        val x = mul(p.x, zInv)
        val y = mul(p.y, zInv)
        val out = ByteArray(32)
        var v = y
        for (i in 0 until 32) {
            out[i] = v.toByte()
            v = v.shiftRight(8)
        }
        if (x.testBit(0)) out[31] = (out[31].toInt() or 0x80).toByte()
        return out
    }

    fun decode(bytes: ByteArray): Point {
        if (bytes.size != 32) throw IllegalArgumentException("Bad point")
        val sign = (bytes[31].toInt() ushr 7) and 1
        val copy = bytes.copyOf()
        copy[31] = (copy[31].toInt() and 0x7f).toByte()
        val y = leToBig(copy)
        if (y >= P) throw IllegalArgumentException("Bad point")
        val y2 = mul(y, y)
        val num = y2.subtract(BigInteger.ONE).mod(P)
        val den = D.multiply(y2).add(BigInteger.ONE).mod(P)
        val x2 = mul(num, den.modInverse(P))
        var x = x2.modPow(P.add(BigInteger.valueOf(3)).shiftRight(3), P)
        if (mul(x, x) != x2) x = mul(x, SQRT_M1)
        if (mul(x, x) != x2) throw IllegalArgumentException("Bad point")
        if (x.signum() == 0 && sign == 1) throw IllegalArgumentException("Bad point")
        if ((if (x.testBit(0)) 1 else 0) != sign) x = P.subtract(x).mod(P)
        return Point(x, y, BigInteger.ONE, mul(x, y))
    }
}

class PairingCipher(keyMaterial: ByteArray) {
    private val key: ByteArray
    private var encSequence = 0L
    private var decSequence = 0L

    init {
        val info = "adb pairing_auth aes-128-gcm key".toByteArray(Charsets.US_ASCII)
        key = hkdf(keyMaterial, info, 16)
    }

    fun encrypt(input: ByteArray): ByteArray {
        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"),
            javax.crypto.spec.GCMParameterSpec(128, nonce(encSequence)))
        val out = cipher.doFinal(input)
        encSequence++
        return out
    }

    fun decrypt(input: ByteArray): ByteArray? {
        return runCatching {
            val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(javax.crypto.Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"),
                javax.crypto.spec.GCMParameterSpec(128, nonce(decSequence)))
            cipher.doFinal(input).also { decSequence++ }
        }.getOrNull()
    }

    private fun nonce(sequence: Long): ByteArray {
        val n = ByteArray(12)
        var v = sequence
        for (i in 0 until 8) {
            n[i] = (v and 0xff).toByte()
            v = v ushr 8
        }
        return n
    }

    private fun hkdf(ikm: ByteArray, info: ByteArray, length: Int): ByteArray {
        val extract = Mac.getInstance("HmacSHA256")
        extract.init(SecretKeySpec(ByteArray(32), "HmacSHA256"))
        val prk = extract.doFinal(ikm)
        val out = ByteArrayOutputStream()
        var previous = ByteArray(0)
        var counter = 1
        while (out.size() < length) {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(prk, "HmacSHA256"))
            mac.update(previous)
            mac.update(info)
            mac.update(counter.toByte())
            previous = mac.doFinal()
            out.write(previous)
            counter++
        }
        return out.toByteArray().copyOf(length)
    }
}
