package com.muyuchat.mca

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import java.io.ByteArrayInputStream
import java.io.File
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalImageModelRenameTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `renameModel updates displayName while preserving model id file path and fingerprint`() {
        val root = tempFolder.newFolder("rename_store_test")
        val documents = linkedMapOf<String, InMemorySharedPreferences>()
        val context = object : ContextWrapper(null) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = File(root, "files").apply { mkdirs() }
            override fun getCacheDir(): File = File(root, "cache").apply { mkdirs() }
            override fun getExternalFilesDir(type: String?): File =
                File(root, "external/${type ?: "default"}").apply { mkdirs() }
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
                documents.getOrPut(name) { InMemorySharedPreferences() }.instance
        }

        val store = LocalImageModelStore(context)
        val payload = ByteArray(256) { (it * 3).toByte() }
        val registered = store.importFromSource(
            fileName = "rename-source.safetensors",
            openSource = { ByteArrayInputStream(payload) }
        )

        val renamed = store.renameModel(registered.id, "  My Custom Diffusion  ")
        assertNotNull(renamed)
        assertEquals("My Custom Diffusion", renamed?.displayName)
        assertEquals(registered.id, renamed?.id)
        assertEquals(registered.path, renamed?.path)
        assertEquals(registered.sha256, renamed?.sha256)
        assertEquals(registered.contentFingerprint, renamed?.contentFingerprint)

        val reloaded = store.loadModels(discover = false).first { it.id == registered.id }
        assertEquals("My Custom Diffusion", reloaded.displayName)

        try {
            store.renameModel(registered.id, "   ")
            fail("Expected blank name to be rejected")
        } catch (_: IllegalArgumentException) {
            // expected
        }

        try {
            store.renameModel(registered.id, "a".repeat(81))
            fail("Expected name longer than 80 chars to be rejected")
        } catch (_: IllegalArgumentException) {
            // expected
        }

        assertNull(store.renameModel("missing-id", "Valid Name"))
        store.deleteModel(registered.id)
    }

    private class InMemorySharedPreferences {
        private val values = linkedMapOf<String, Any?>()
        private val removed = Any()

        val instance: SharedPreferences = Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(SharedPreferences::class.java)
        ) { proxy, method, rawArgs ->
            val args = rawArgs ?: emptyArray<Any?>()
            when (method.name) {
                "edit" -> editor()
                "contains" -> values.containsKey(args[0] as String)
                "getAll" -> values.toMap()
                "getStringSet" -> @Suppress("UNCHECKED_CAST") (values[args[0] as String] as? Set<String>) ?: (args[1] as? Set<String>)
                "getString", "getInt", "getLong", "getFloat", "getBoolean" ->
                    values[args[0] as String] ?: args[1]
                "toString" -> "InMemorySharedPreferences"
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> args[0] === proxy
                else -> null
            }
        } as SharedPreferences

        private fun editor(): SharedPreferences.Editor {
            val pending = linkedMapOf<String, Any?>()
            var clearAll = false
            return Proxy.newProxyInstance(
                javaClass.classLoader,
                arrayOf(SharedPreferences.Editor::class.java)
            ) { proxy, method, rawArgs ->
                val args = rawArgs ?: emptyArray<Any?>()
                when {
                    method.name.startsWith("put") -> {
                        pending[args[0] as String] = args[1]
                        proxy
                    }
                    method.name == "remove" -> {
                        pending[args[0] as String] = removed
                        proxy
                    }
                    method.name == "clear" -> {
                        clearAll = true
                        proxy
                    }
                    method.name == "commit" || method.name == "apply" -> {
                        if (clearAll) values.clear()
                        pending.forEach { (key, value) ->
                            if (value == null || value === removed) {
                                values.remove(key)
                            } else {
                                values[key] = value
                            }
                        }
                        if (method.name == "commit") true else null
                    }
                    method.name == "toString" -> "InMemorySharedPreferences.Editor"
                    method.name == "hashCode" -> System.identityHashCode(proxy)
                    method.name == "equals" -> args[0] === proxy
                    else -> null
                }
            } as SharedPreferences.Editor
        }
    }
}
