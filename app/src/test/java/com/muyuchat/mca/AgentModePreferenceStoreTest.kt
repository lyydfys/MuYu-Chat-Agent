package com.muyuchat.mca

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `AgentModePreferenceStore` 的真实读写语义。
 *
 * ## 为什么自己造一个 SharedPreferences
 *
 * `:app` 的单测源集没有 Robolectric，也没有可用的 Android `Context`，而这一层的全部风险恰好都在
 * 「磁盘上那个布尔值到底怎么被读写」上。于是照 `GenerationPreferencesContractTest` 的既有做法，
 * 用内存版 `SharedPreferences`（反射代理）顶替真实实现，并按真实语义行事：缺 key 返回默认值，
 * 类型不符抛 `ClassCastException`，只有 `apply()`/`commit()` 才真正落值。
 *
 * ## 覆盖的都是会让用户丢决定的路径
 *
 * 1. **往返**：写进去的选择必须能被下一次进程（新实例）读回来，否则重启就静默复位；
 * 2. **缺省 / 损坏回退 `false`**：坏文件最多让人以为「模式没开」，绝不能凭空进入 Agent 模式；
 * 3. **写失败不冒泡**：一次持久化失败不该打断用户这次已经生效的模式切换。
 *
 * 文件名与 key 在测试里写成字面量而不是引用常量：`SharedPreferencesSurfaceGoldenTest` 只冻结
 * 文件名、不覆盖 key，所以由本测试把这两个身份钉死——改名会让老用户存下的选择变孤儿。
 */
class AgentModePreferenceStoreTest {

    /** 写入后换一个新实例读：等价于「进程被杀 -> 冷启动」。 */
    @Test
    fun enablingSurvivesANewProcess() {
        val context = MemoryPreferencesContext()
        AgentModePreferenceStore(context).write(true)

        assertTrue(AgentModePreferenceStore(context).read())
    }

    @Test
    fun disablingSurvivesANewProcess() {
        val context = MemoryPreferencesContext()
        AgentModePreferenceStore(context).write(true)
        AgentModePreferenceStore(context).write(false)

        assertFalse(AgentModePreferenceStore(context).read())
    }

    /** 全新安装、从未写入：关闭态是唯一安全的默认值。 */
    @Test
    fun missingValueFallsBackToOff() {
        val context = MemoryPreferencesContext()

        assertFalse(AgentModePreferenceStore(context).read())
    }

    /**
     * 损坏值：同一个 key 下存的是字符串而不是布尔。
     *
     * 真实 `SharedPreferences.getBoolean` 会抛 `ClassCastException`；实现必须把它读成 `false`，
     * 而不是让一个坏掉的偏好文件在启动路径上崩溃。
     */
    @Test
    fun corruptValueFallsBackToOff() {
        val context = MemoryPreferencesContext()
        context.seed(FILE_NAME, KEY_NAME, "true")

        assertFalse(AgentModePreferenceStore(context).read())
    }

    /** 偏好文档整个读不出来（I/O 失败）同样回落到关闭态。 */
    @Test
    fun unreadableDocumentFallsBackToOff() {
        val context = MemoryPreferencesContext(unreadable = true)

        assertFalse(AgentModePreferenceStore(context).read())
    }

    /** 落盘失败不该冒泡到协调器：模式切换本身已经成功了。 */
    @Test
    fun writeFailureNeverThrows() {
        val context = MemoryPreferencesContext(unwritable = true)

        AgentModePreferenceStore(context).write(true)

        assertFalse(AgentModePreferenceStore(context).read())
    }

    /** 文件名与 key 被钉死，改名会让已保存的选择读不回来。 */
    @Test
    fun usesTheFrozenFileAndKey() {
        val context = MemoryPreferencesContext()
        AgentModePreferenceStore(context).write(true)

        assertEquals(listOf(FILE_NAME), context.openedFileNames.distinct())
        assertTrue("同一文档里应能读到写入的 true", context.value(FILE_NAME, KEY_NAME) == true)
    }

    private class MemoryPreferencesContext(
        private val unreadable: Boolean = false,
        private val unwritable: Boolean = false
    ) : ContextWrapper(null) {

        private val documents = linkedMapOf<String, MemoryPreferences>()
        val openedFileNames = mutableListOf<String>()

        /** 与真实 `Context` 一致：store 读到的就是 application context 上的同一份文档。 */
        override fun getApplicationContext(): Context = this

        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
            openedFileNames += name
            if (unreadable) return unreadablePreferences
            return documents.getOrPut(name) { MemoryPreferences(unwritable) }.instance
        }

        fun seed(fileName: String, key: String, value: Any?) {
            documents.getOrPut(fileName) { MemoryPreferences(unwritable) }.values[key] = value
        }

        fun value(fileName: String, key: String): Any? = documents[fileName]?.values?.get(key)

        /** 任何方法都抛：模拟文档损坏到无法读取。 */
        private val unreadablePreferences: SharedPreferences = Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(SharedPreferences::class.java)
        ) { _, _, _ -> throw IllegalStateException("unreadable preference document") } as SharedPreferences
    }

    /** 一个进程内、一份文档的内存实现；语义对齐真实 `SharedPreferences`。 */
    private class MemoryPreferences(private val unwritable: Boolean) {

        private val removed = Any()
        val values = linkedMapOf<String, Any?>()

        val instance: SharedPreferences = Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(SharedPreferences::class.java)
        ) { proxy, method, rawArgs ->
            // 无参方法（`edit()`）的 rawArgs 是 **null**，不是空数组：JDK 的
            // InvocationHandler 对零参方法传 null。所以这里绝不能提前 `rawArgs!!`——
            // 那样 `edit()` 先抛 NPE，被 store 的 runCatching 吞掉，结果就是「写入静默失败、
            // 读回默认 false」，而测试只看到 final value 不对。
            val args = rawArgs ?: emptyArray<Any?>()
            when (method.name) {
                // 缺 key 给默认值；类型不符时返回非 Boolean，由调用方转换为 boolean 时抛
                // ClassCastException，和真实 SharedPreferences 的行为一致。
                "getBoolean" -> {
                    val stored = values[args[0] as String]
                    stored ?: args[1]
                }
                "getString" -> (values[args[0] as String] as? String) ?: (args[1] as? String)
                "contains" -> values.containsKey(args[0] as String)
                "getAll" -> values.toMap()
                "edit" -> editor()
                "toString" -> "MemoryPreferences"
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> args[0] === proxy
                else -> null
            }
        } as SharedPreferences

        private fun editor(): SharedPreferences.Editor {
            val pending = linkedMapOf<String, Any?>()
            return Proxy.newProxyInstance(
                javaClass.classLoader,
                arrayOf(SharedPreferences.Editor::class.java)
            ) { proxy, method, rawArgs ->
                // `apply()`/`commit()`/`clear()` 都没有参数，rawArgs 为 null（同上）。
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
                        pending.clear()
                        proxy
                    }
                    method.name == "apply" || method.name == "commit" -> {
                        // apply() 是真正落盘的那一刻：坏盘在这里表现为写入失败。
                        if (unwritable) throw IllegalStateException("unwritable preference document")
                        pending.forEach { (key, value) ->
                            if (value === removed) values.remove(key) else values[key] = value
                        }
                        true
                    }
                    method.name == "toString" -> "MemoryPreferences.Editor"
                    method.name == "hashCode" -> System.identityHashCode(proxy)
                    method.name == "equals" -> args[0] === proxy
                    else -> null
                }
            } as SharedPreferences.Editor
        }
    }

    private companion object {
        /** 与 `AgentModePreferenceStore` 里冻结的名字一致；由本测试守住。 */
        const val FILE_NAME = "mca_agent_mode"
        const val KEY_NAME = "agentModeEnabled"
    }
}
