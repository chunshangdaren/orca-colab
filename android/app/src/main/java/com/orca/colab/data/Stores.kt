package com.orca.colab.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * AES-GCM encrypted preferences backed by an Android Keystore key.
 * Never logs values; corrupt or unavailable entries are treated as absent.
 */
class SecureStore(context: Context) {
    private val prefs = context.getSharedPreferences("orca_secure", Context.MODE_PRIVATE)
    private val lock = Any()

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = ks.getKey(KEY_ALIAS, null)
        if (existing is SecretKey) return existing
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }

    fun put(name: String, value: String?) {
        synchronized(lock) {
            if (value == null) {
                prefs.edit().remove(name).apply()
                return
            }
            try {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, key())
                val iv = cipher.iv
                val encrypted = cipher.doFinal(value.toByteArray(StandardCharsets.UTF_8))
                val packed = ByteArray(iv.size + encrypted.size)
                System.arraycopy(iv, 0, packed, 0, iv.size)
                System.arraycopy(encrypted, 0, packed, iv.size, encrypted.size)
                prefs.edit().putString(name, Base64.encodeToString(packed, Base64.NO_WRAP)).apply()
            } catch (_: Exception) {
                prefs.edit().remove(name).apply()
            }
        }
    }

    fun get(name: String): String? {
        synchronized(lock) {
            val encoded = prefs.getString(name, null) ?: return null
            return try {
                val packed = Base64.decode(encoded, Base64.NO_WRAP)
                if (packed.size <= IV_SIZE) return null
                val iv = packed.copyOfRange(0, IV_SIZE)
                val body = packed.copyOfRange(IV_SIZE, packed.size)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
                String(cipher.doFinal(body), StandardCharsets.UTF_8)
            } catch (_: Exception) {
                null
            }
        }
    }

    fun remove(name: String) {
        synchronized(lock) { prefs.edit().remove(name).apply() }
    }

    private companion object {
        const val KEY_ALIAS = "orca_colab_master_key"
        const val IV_SIZE = 12
    }
}

class ConfigStore(private val secure: SecureStore) {
    fun load(): WatcherConfig {
        val raw = secure.get(KEY_CONFIG) ?: return WatcherConfig()
        return try {
            WatcherConfig.fromJson(JSONObject(raw))
        } catch (_: Exception) {
            WatcherConfig()
        }
    }

    fun save(config: WatcherConfig) {
        secure.put(KEY_CONFIG, config.toJson().toString())
    }

    fun loadClient(): OAuthClient? {
        val raw = secure.get(KEY_CLIENT) ?: return null
        return try {
            OAuthClient.fromJson(JSONObject(raw))
        } catch (_: Exception) {
            null
        }
    }

    fun saveClient(client: OAuthClient?) {
        if (client == null) secure.remove(KEY_CLIENT)
        else secure.put(KEY_CLIENT, client.toJson().toString())
    }

    fun loadToken(): Token? {
        val raw = secure.get(KEY_TOKEN) ?: return null
        return try {
            Token.fromJson(JSONObject(raw))
        } catch (_: Exception) {
            null
        }
    }

    fun saveToken(token: Token?) {
        if (token == null) secure.remove(KEY_TOKEN)
        else secure.put(KEY_TOKEN, token.toJson().toString())
    }

    fun clearToken() = secure.remove(KEY_TOKEN)

    private companion object {
        const val KEY_CONFIG = "watcher_config"
        const val KEY_CLIENT = "oauth_client"
        const val KEY_TOKEN = "oauth_token"
    }
}

class StateStore(context: Context) {
    private val prefs = context.getSharedPreferences("orca_state", Context.MODE_PRIVATE)
    private val lock = Any()

    fun load(): WatcherState {
        synchronized(lock) {
            val raw = prefs.getString("state", null) ?: return WatcherState()
            return try {
                WatcherState.fromJson(JSONObject(raw))
            } catch (_: Exception) {
                WatcherState(phase = Phase.UNCONFIRMED, requestPending = true,
                    statusText = "守候记录无法读取，请先核对 Colab 活跃实例。")
            }
        }
    }

    fun save(state: WatcherState) {
        synchronized(lock) {
            val edit = prefs.edit().putString("state", state.toJson().toString())
            // The create call must never leave the device before its pending marker is durable.
            if (state.requestPending && (state.phase == Phase.PRIMARY || state.phase == Phase.FALLBACK)) {
                check(edit.commit()) { "无法保存申请标记，已终止申请" }
            } else {
                edit.apply()
            }
        }
    }

    fun clear() {
        synchronized(lock) { prefs.edit().remove("state").apply() }
    }
}
