// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import android.content.Context
import android.os.Build
import android.os.UserManager
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.UnrecoverableKeyException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * AES-256-GCM with a key in the Android Keystore that can only be used while the device is unlocked (API 28+; on older
 * versions the key has no such restriction, the file is still credential-encrypted storage). The key never leaves
 * the Keystore; the IV is generated fresh by the Keystore for every encryption.
 */
class KeystoreCipher(private val context: Context, private val alias: String = "vb_collect_v1") : BlobCipher {
    private fun keystore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun existingKey(): SecretKey? = try { keystore().getKey(alias, null) as? SecretKey } catch (_: UnrecoverableKeyException) { null }

    private fun newKey(): SecretKey {
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .apply { if (Build.VERSION.SDK_INT >= 28) setUnlockedDeviceRequired(true) }
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply { init(spec) }.generateKey()
    }

    override fun encrypt(plain: ByteArray, aad: ByteArray): ByteArray {
        val key = existingKey() ?: newKey()
        val c = Cipher.getInstance(TRANSFORM)
        c.init(Cipher.ENCRYPT_MODE, key) // the Keystore picks a random IV
        c.updateAAD(aad)
        val ct = c.doFinal(plain)
        return c.iv + ct
    }

    override fun decrypt(blob: ByteArray, aad: ByteArray): DecryptResult {
        if (blob.size <= IV_BYTES + 16) return DecryptResult.Failed
        return try {
            val key = try { keystore().getKey(alias, null) as? SecretKey } catch (e: UnrecoverableKeyException) {
                return if (isUserUnlocked()) DecryptResult.KeyLost else DecryptResult.Locked
            } ?: return if (keystoreHasAlias()) DecryptResult.Failed else DecryptResult.KeyLost
            val c = Cipher.getInstance(TRANSFORM)
            c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, blob, 0, IV_BYTES))
            c.updateAAD(aad)
            DecryptResult.Ok(c.doFinal(blob, IV_BYTES, blob.size - IV_BYTES))
        } catch (e: KeyPermanentlyInvalidatedException) {
            DecryptResult.KeyLost
        } catch (e: GeneralSecurityException) {
            // a locked device makes the Keystore refuse the key (several exception types depending on the version)
            if (!isUserUnlocked()) DecryptResult.Locked else DecryptResult.Failed
        } catch (e: Exception) {
            if (!isUserUnlocked()) DecryptResult.Locked else DecryptResult.Failed
        }
    }

    private fun keystoreHasAlias() = try { keystore().containsAlias(alias) } catch (_: Exception) { true }

    private fun isUserUnlocked() = isUserUnlocked(context)

    companion object {
        private const val TRANSFORM = "AES/GCM/NoPadding"
        private const val IV_BYTES = 12

        fun isUserUnlocked(context: Context): Boolean =
            Build.VERSION.SDK_INT < 24 || (context.getSystemService(Context.USER_SERVICE) as UserManager).isUserUnlocked
    }
}
