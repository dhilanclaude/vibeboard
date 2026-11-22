// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import android.app.KeyguardManager
import android.content.Context
import android.os.Build
import android.os.UserManager
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.KeyStoreException
import java.security.UnrecoverableKeyException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * AES-256-GCM with keys in the Android Keystore. The LOCKED key can only be used while the device is unlocked (API 28+) and can
 * only be created on a phone with a secure lock screen (the Keystore refuses it otherwise); the OPEN key has no such
 * requirement and is used when there is no lock screen. Keys never leave the Keystore; the IV is generated fresh by the
 * Keystore for every encryption.
 */
class KeystoreCipher(
    private val context: Context,
    private val lockedAlias: String = "vb_collect_v1",
    private val openAlias: String = "vb_collect_open_v1",
) : BlobCipher {
    private fun alias(kind: KeyKind) = if (kind == KeyKind.LOCKED) lockedAlias else openAlias

    private fun keystore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun existingKey(alias: String): SecretKey? = try { keystore().getKey(alias, null) as? SecretKey } catch (_: UnrecoverableKeyException) { null }

    private fun newKey(kind: KeyKind): SecretKey {
        val spec = KeyGenParameterSpec.Builder(alias(kind), KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .apply { if (kind == KeyKind.LOCKED && Build.VERSION.SDK_INT >= 28) setUnlockedDeviceRequired(true) }
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply { init(spec) }.generateKey()
    }

    override fun isDeviceSecure(): Boolean = try {
        val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        km != null && (if (Build.VERSION.SDK_INT >= 23) km.isDeviceSecure else km.isKeyguardSecure)
    } catch (_: Exception) { false }

    override fun encrypt(plain: ByteArray, aad: ByteArray, kind: KeyKind): ByteArray {
        val a = alias(kind)
        var key = existingKey(a)
        if (key == null) {
            if (keystoreHasAlias(a)) {
                // a key that exists but cannot be used: not for now while the screen is locked, otherwise it is invalid for good.
                // The store only encrypts when everything that is on disk is also in memory, so replacing it loses nothing.
                if (deviceLocked()) throw KeyStoreException("key not usable while the device is locked")
                deleteAlias(a)
            }
            key = newKey(kind)
        }
        return try { doEncrypt(key, plain, aad) } catch (e: KeyPermanentlyInvalidatedException) {
            deleteAlias(a)
            doEncrypt(newKey(kind), plain, aad)
        }
    }

    private fun doEncrypt(key: SecretKey, plain: ByteArray, aad: ByteArray): ByteArray {
        val c = Cipher.getInstance(TRANSFORM)
        c.init(Cipher.ENCRYPT_MODE, key) // the Keystore picks a random IV
        c.updateAAD(aad)
        val ct = c.doFinal(plain)
        return c.iv + ct
    }

    override fun decrypt(blob: ByteArray, aad: ByteArray, kind: KeyKind): DecryptResult {
        if (blob.size <= IV_BYTES + 16) return DecryptResult.Failed
        val a = alias(kind)
        return try {
            val key = try { keystore().getKey(a, null) as? SecretKey } catch (e: UnrecoverableKeyException) {
                return if (!deviceLocked()) keyLost(a) else DecryptResult.Locked
            } ?: return if (keystoreHasAlias(a)) DecryptResult.Failed else DecryptResult.KeyLost
            val c = Cipher.getInstance(TRANSFORM)
            c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, blob, 0, IV_BYTES))
            c.updateAAD(aad)
            DecryptResult.Ok(c.doFinal(blob, IV_BYTES, blob.size - IV_BYTES))
        } catch (e: KeyPermanentlyInvalidatedException) {
            keyLost(a)
        } catch (e: GeneralSecurityException) {
            // a locked device makes the Keystore refuse the key (several exception types depending on the version)
            if (deviceLocked()) DecryptResult.Locked else DecryptResult.Failed
        } catch (e: Exception) {
            if (deviceLocked()) DecryptResult.Locked else DecryptResult.Failed
        }
    }

    override fun deleteKey(kind: KeyKind) = deleteAlias(alias(kind))

    private fun keystoreHasAlias(alias: String) = try { keystore().containsAlias(alias) } catch (_: Exception) { true }

    private fun deleteAlias(alias: String) { try { keystore().deleteEntry(alias) } catch (_: Exception) {} }

    private fun deviceLocked() = isDeviceLocked(context)

    /** The key can never be used again: forget it so that the next write makes a new one (the file it protected is set aside). */
    private fun keyLost(alias: String): DecryptResult {
        deleteAlias(alias)
        return DecryptResult.KeyLost
    }

    companion object {
        private const val TRANSFORM = "AES/GCM/NoPadding"
        private const val IV_BYTES = 12

        fun isUserUnlocked(context: Context): Boolean =
            Build.VERSION.SDK_INT < 24 || (context.getSystemService(Context.USER_SERVICE) as UserManager).isUserUnlocked

        /** the credential-protected storage is not available yet (before the first unlock after boot) or a secure lock screen is showing */
        fun isDeviceLocked(context: Context): Boolean = !isUserUnlocked(context) ||
            try { (context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager)?.isDeviceLocked == true } catch (_: Exception) { false }
    }
}
