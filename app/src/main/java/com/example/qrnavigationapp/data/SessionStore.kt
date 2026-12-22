package com.example.qrnavigationapp.data

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec

class SessionStore(context: Context) {

    private data class Account(
        val name: String,
        val login: String,
        val passwordHash: String,
        val salt: String,
        val legacy: Boolean
    )

    private data class SessionState(
        val accounts: LinkedHashMap<String, Account>,
        val currentLogin: String?,
        val loggedIn: Boolean
    )

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val lock = Any()
    private var cached: SessionState? = null

    val isLoggedIn: Boolean
        get() = synchronized(lock) {
            val state = state()
            state.loggedIn && state.currentLogin != null && state.accounts.containsKey(state.currentLogin)
        }

    val hasAccount: Boolean
        get() = synchronized(lock) { state().accounts.isNotEmpty() }

    val userName: String
        get() = synchronized(lock) {
            val state = state()
            state.currentLogin?.let { state.accounts[it]?.name }.orEmpty()
        }

    val login: String
        get() = synchronized(lock) {
            val state = state()
            state.currentLogin?.let { state.accounts[it]?.login }.orEmpty()
        }

    fun register(name: String, login: String, password: String): String? = synchronized(lock) {
        if (name.isBlank() || login.isBlank() || password.isBlank()) return "Заполните все поля"
        val cleanLogin = login.trim()
        val key = cleanLogin.lowercase()
        val state = state()
        if (state.accounts.containsKey(key)) return "Аккаунт с таким логином уже создан — войдите"
        val saltBytes = ByteArray(SALT_SIZE).also { SecureRandom().nextBytes(it) }
        val account = Account(
            name = name.trim(),
            login = cleanLogin,
            passwordHash = hashPassword(password, saltBytes),
            salt = saltBytes.toBase64(),
            legacy = false
        )
        val updated = state.copy(
            accounts = LinkedHashMap(state.accounts).apply { put(key, account) },
            currentLogin = key,
            loggedIn = true
        )
        if (!save(updated)) return "Не удалось сохранить аккаунт"
        cached = updated
        null
    }

    fun signIn(login: String, password: String): String? = synchronized(lock) {
        if (login.isBlank() || password.isBlank()) return "Заполните все поля"
        val key = login.trim().lowercase()
        val state = state()
        val account = state.accounts[key] ?: return "Неверный логин или пароль"
        val matches = if (account.legacy) {
            MessageDigest.isEqual(
                legacyHash(password).toByteArray(),
                account.passwordHash.toByteArray()
            )
        } else {
            val salt = runCatching { account.salt.fromBase64() }.getOrNull() ?: return "Не удалось проверить пароль"
            MessageDigest.isEqual(
                hashPassword(password, salt).toByteArray(),
                account.passwordHash.toByteArray()
            )
        }
        if (!matches) return "Неверный логин или пароль"

        var updatedAccount = account
        if (account.legacy) {
            val saltBytes = ByteArray(SALT_SIZE).also { SecureRandom().nextBytes(it) }
            updatedAccount = account.copy(
                passwordHash = hashPassword(password, saltBytes),
                salt = saltBytes.toBase64(),
                legacy = false
            )
        }
        val updated = state.copy(
            accounts = LinkedHashMap(state.accounts).apply { put(key, updatedAccount) },
            currentLogin = key,
            loggedIn = true
        )
        if (!save(updated)) return "Не удалось сохранить сессию"
        cached = updated
        null
    }

    fun logout() = synchronized(lock) {
        val state = state()
        val updated = state.copy(currentLogin = null, loggedIn = false)
        save(updated)
        cached = updated
    }

    private fun state(): SessionState = cached ?: load().also { cached = it }

    private fun load(): SessionState {
        prefs.getString(KEY_BLOB, null)?.let { blob ->
            runCatching { decrypt(blob) }
                .getOrNull()
                ?.let { json -> runCatching { parseState(json) }.getOrNull() }
                ?.let { return it }
        }
        return migrateLegacy()
    }

    private fun migrateLegacy(): SessionState {
        val login = prefs.getString(KEY_LEGACY_LOGIN, null)?.trim()
        val pass = prefs.getString(KEY_LEGACY_PASS, null)
        if (login.isNullOrBlank() || pass.isNullOrBlank()) {
            return SessionState(LinkedHashMap(), null, false)
        }
        val key = login.lowercase()
        val account = Account(
            name = prefs.getString(KEY_LEGACY_NAME, "").orEmpty(),
            login = login,
            passwordHash = pass,
            salt = "",
            legacy = true
        )
        val state = SessionState(
            accounts = linkedMapOf(key to account),
            currentLogin = key,
            loggedIn = prefs.getBoolean(KEY_LEGACY_LOGGED_IN, true)
        )
        save(state)
        return state
    }

    private fun save(state: SessionState): Boolean = runCatching {
        val blob = encrypt(serialize(state))
        prefs.edit()
            .putString(KEY_BLOB, blob)
            .remove(KEY_LEGACY_LOGGED_IN)
            .remove(KEY_LEGACY_LOGIN)
            .remove(KEY_LEGACY_NAME)
            .remove(KEY_LEGACY_PASS)
            .commit()
    }.getOrDefault(false)

    private fun serialize(state: SessionState): String {
        val accounts = JSONArray()
        state.accounts.values.forEach { account ->
            accounts.put(
                JSONObject()
                    .put("name", account.name)
                    .put("login", account.login)
                    .put("passwordHash", account.passwordHash)
                    .put("salt", account.salt)
                    .put("legacy", account.legacy)
            )
        }
        return JSONObject()
            .put("accounts", accounts)
            .put("currentLogin", state.currentLogin ?: JSONObject.NULL)
            .put("loggedIn", state.loggedIn)
            .toString()
    }

    private fun parseState(json: String): SessionState {
        val root = JSONObject(json)
        val arr = root.optJSONArray("accounts") ?: JSONArray()
        val accounts = LinkedHashMap<String, Account>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val login = o.getString("login")
            accounts[login.lowercase()] = Account(
                name = o.optString("name", ""),
                login = login,
                passwordHash = o.getString("passwordHash"),
                salt = o.optString("salt", ""),
                legacy = o.optBoolean("legacy", false)
            )
        }
        val current = if (root.isNull("currentLogin")) null else root.optString("currentLogin").ifBlank { null }
        return SessionState(
            accounts = accounts,
            currentLogin = current,
            loggedIn = root.optBoolean("loggedIn", false)
        )
    }

    private fun encrypt(plainText: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val encrypted = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
        return "$BLOB_VERSION:${cipher.iv.toBase64()}:${encrypted.toBase64()}"
    }

    private fun decrypt(blob: String): String {
        val parts = blob.split(":", limit = 3)
        require(parts.size == 3 && parts[0] == BLOB_VERSION)
        val iv = parts[1].fromBase64()
        val encrypted = parts[2].fromBase64()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
        return String(cipher.doFinal(encrypted), Charsets.UTF_8)
    }

    private fun secretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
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

    private fun hashPassword(password: String, salt: ByteArray): String {
        val spec = PBEKeySpec(password.toCharArray(), salt, PBKDF2_ITERATIONS, HASH_BITS)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1")
                .generateSecret(spec)
                .encoded
                .toHex()
        } finally {
            spec.clearPassword()
        }
    }

    private fun legacyHash(password: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest((LEGACY_SALT + password).toByteArray())
            .toHex()

    private fun ByteArray.toBase64(): String = Base64.encodeToString(this, Base64.NO_WRAP)

    private fun String.fromBase64(): ByteArray = Base64.decode(this, Base64.NO_WRAP)

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    companion object {
        private const val PREFS_NAME = "qr_session"
        private const val KEY_BLOB = "encrypted_session"
        private const val KEY_LEGACY_LOGGED_IN = "logged_in"
        private const val KEY_LEGACY_LOGIN = "login"
        private const val KEY_LEGACY_NAME = "name"
        private const val KEY_LEGACY_PASS = "pass_hash"
        private const val LEGACY_SALT = "qrtpu-salt-v1"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "qr_navigation_session_key"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val BLOB_VERSION = "v1"
        private const val GCM_TAG_BITS = 128
        private const val SALT_SIZE = 16
        private const val HASH_BITS = 256
        private const val PBKDF2_ITERATIONS = 60_000
    }
}
