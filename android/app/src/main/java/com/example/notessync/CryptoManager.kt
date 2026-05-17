package com.example.notessync

import android.util.Base64
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import java.security.SecureRandom

object CryptoManager {
    // For a private vault of <20 people, a shared Master Key is highly effective.
    // In production, users would type this in once during setup.
    // Escaped the quotes and dollar sign so it compiles cleanly
    private const val VAULT_MASTER_PASSWORD = "2Rq6%1?j3,\"3Omi\"Z6W:t]_\\')J+|PtTzh%45a9N\$r9BBo3zpc"
    
    private val secretKey: SecretKeySpec

    init {
        // Derive a 256-bit AES key from the master password using SHA-256
        val digest = MessageDigest.getInstance("SHA-256")
        val keyBytes = digest.digest(VAULT_MASTER_PASSWORD.toByteArray(Charsets.UTF_8))
        secretKey = SecretKeySpec(keyBytes, "AES")
    }

    fun encrypt(plaintext: String): String {
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            // Generate a random 12-byte IV (Initialization Vector) for GCM
            val iv = ByteArray(12)
            SecureRandom().nextBytes(iv)
            val parameterSpec = GCMParameterSpec(128, iv)
            
            cipher.init(Cipher.ENCRYPT_MODE, secretKey, parameterSpec)
            val encryptedBytes = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
            
            // Combine IV and Encrypted message, then Base64 encode it so it can be sent as text
            val combined = iv + encryptedBytes
            return Base64.encodeToString(combined, Base64.NO_WRAP)
        } catch (e: Exception) {
            e.printStackTrace()
            return "ENCRYPTION_ERROR"
        }
    }

    fun decrypt(encryptedBase64: String): String {
        try {
            val combined = Base64.decode(encryptedBase64, Base64.NO_WRAP)
            
            // Extract the 12-byte IV and the remaining encrypted bytes
            val iv = combined.copyOfRange(0, 12)
            val encryptedBytes = combined.copyOfRange(12, combined.size)
            
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            val parameterSpec = GCMParameterSpec(128, iv)
            
            cipher.init(Cipher.DECRYPT_MODE, secretKey, parameterSpec)
            val decryptedBytes = cipher.doFinal(encryptedBytes)
            
            return String(decryptedBytes, Charsets.UTF_8)
        } catch (e: Exception) {
            e.printStackTrace()
            return "DECRYPTION_ERROR (Invalid Key or Corrupt Data)"
        }
    }

    // --- MEDIA ENCRYPTION ---
    
    fun encryptBytes(plaintextBytes: ByteArray): ByteArray? {
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            val iv = ByteArray(12)
            SecureRandom().nextBytes(iv)
            val parameterSpec = GCMParameterSpec(128, iv)
            
            cipher.init(Cipher.ENCRYPT_MODE, secretKey, parameterSpec)
            val encryptedBytes = cipher.doFinal(plaintextBytes)
            
            return iv + encryptedBytes
        } catch (e: Exception) {
            e.printStackTrace()
            return null
        }
    }

    fun decryptBytes(encryptedBytesWithIV: ByteArray): ByteArray? {
        try {
            val iv = encryptedBytesWithIV.copyOfRange(0, 12)
            val encryptedBytes = encryptedBytesWithIV.copyOfRange(12, encryptedBytesWithIV.size)
            
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            val parameterSpec = GCMParameterSpec(128, iv)
            
            cipher.init(Cipher.DECRYPT_MODE, secretKey, parameterSpec)
            return cipher.doFinal(encryptedBytes)
        } catch (e: Exception) {
            e.printStackTrace()
            return null
        }
    }
}
