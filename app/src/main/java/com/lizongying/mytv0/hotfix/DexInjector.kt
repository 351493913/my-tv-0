package com.lizongying.mytv0.hotfix

import android.os.Build
import android.util.Log
import org.lsposed.hiddenapibypass.HiddenApiBypass
import java.io.File
import java.io.IOException
import java.lang.reflect.Method
import java.nio.ByteBuffer

/**
 * 把补丁 dex 注入到当前进程的 PathClassLoader 中（放在原有 dex 之前，优先加载）。
 * 参考 Tinker 的 SystemClassLoaderAdder 实现，适配 Android 5.0 ~ 15。
 */
internal object DexInjector {
    private const val TAG = "HotFixDexInjector"

    fun inject(classLoader: ClassLoader, dexFiles: List<File>, optimizedDir: File): Boolean {
        if (dexFiles.isEmpty()) {
            return false
        }
        if (!dexFiles.all { it.isFile && it.length() > 0 }) {
            Log.e(TAG, "invalid dex files: $dexFiles")
            return false
        }
        bypassHiddenApi()
        try {
            val pathListField = findField(classLoader.javaClass, "pathList")
                ?: run {
                    Log.e(TAG, "pathList field not found in ${classLoader.javaClass.name}")
                    return false
                }
            val dexPathList = pathListField.get(classLoader) ?: return false
            val dexElementsField = findField(dexPathList.javaClass, "dexElements") ?: run {
                Log.e(TAG, "dexElements field not found in ${dexPathList.javaClass.name}")
                return false
            }
            val oldElements = dexElementsField.get(dexPathList) as? Array<*> ?: emptyArray<Any>()

            var newElements: Array<*>? = null
            // Android 8.0+ 优先使用内存 dex，避开可写目录加载 dex 的限制
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                newElements = tryMakeInMemoryElements(dexPathList, dexFiles)
            }
            if (newElements == null) {
                newElements = tryMakeFileElements(dexPathList, classLoader, dexFiles, optimizedDir)
            }
            if (newElements == null || newElements.isEmpty()) {
                Log.e(TAG, "make dex elements failed")
                return false
            }

            val componentType = dexElementsField.type.componentType ?: Any::class.java
            val combined = java.lang.reflect.Array.newInstance(
                componentType, oldElements.size + newElements.size
            ) as Array<Any?>
            System.arraycopy(newElements, 0, combined, 0, newElements.size)
            System.arraycopy(oldElements, 0, combined, newElements.size, oldElements.size)
            dexElementsField.set(dexPathList, combined)
            Log.i(TAG, "injected ${newElements.size} dex element(s), total=${combined.size}")
            return true
        } catch (t: Throwable) {
            Log.e(TAG, "inject failed", t)
            return false
        }
    }

    private fun bypassHiddenApi() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                HiddenApiBypass.setHiddenApiExemptions("L")
            } catch (t: Throwable) {
                Log.w(TAG, "bypass hidden api failed", t)
            }
        }
    }

    private fun tryMakeInMemoryElements(
        dexPathList: Any,
        dexFiles: List<File>
    ): Array<*>? {
        return try {
            val buffers = ArrayList<ByteBuffer>(dexFiles.size)
            for (file in dexFiles) {
                val bytes = file.readBytes()
                val buffer = ByteBuffer.allocateDirect(bytes.size)
                buffer.put(bytes)
                buffer.flip()
                buffers.add(buffer)
            }
            val suppressed = ArrayList<IOException>()
            val result = invokeMakeMethod(
                dexPathList,
                listOf("makeInMemoryDexElements", "makeInMemoryDexElement"),
                listOf(
                    listOf(buffers, suppressed, dexPathList.javaClass.classLoader),
                    listOf(buffers, suppressed),
                )
            )
            if (suppressed.isNotEmpty()) {
                Log.w(TAG, "makeInMemoryDexElements suppressed ${suppressed.size} error(s): ${suppressed.firstOrNull()}")
                return null
            }
            result
        } catch (t: Throwable) {
            Log.w(TAG, "makeInMemoryDexElements failed: ${t.message}")
            null
        }
    }

    private fun tryMakeFileElements(
        dexPathList: Any,
        classLoader: ClassLoader,
        dexFiles: List<File>,
        optimizedDir: File
    ): Array<*>? {
        if (!optimizedDir.exists()) {
            optimizedDir.mkdirs()
        }
        val files = ArrayList(dexFiles)
        val suppressed = ArrayList<IOException>()
        val attempts = listOf(
            Pair(
                listOf("makePathElements", "makeDexElements"),
                listOf(files, optimizedDir, suppressed, classLoader)
            ),
            Pair(
                listOf("makePathElements", "makeDexElements"),
                listOf(files, optimizedDir, suppressed)
            ),
        )
        for ((names, args) in attempts) {
            try {
                suppressed.clear()
                val result = invokeMakeMethod(dexPathList, names, listOf(args))
                if (suppressed.isNotEmpty()) {
                    Log.w(TAG, "make elements suppressed ${suppressed.size} error(s): ${suppressed.firstOrNull()}")
                    return null
                }
                if (result != null && result.isNotEmpty()) {
                    return result
                }
            } catch (t: Throwable) {
                Log.w(TAG, "make elements failed for ${names}: ${t.message}")
            }
        }
        return null
    }

    @Suppress("UNCHECKED_CAST")
    private fun invokeMakeMethod(
        dexPathList: Any,
        names: List<String>,
        argCandidates: List<List<Any>>
    ): Array<*>? {
        val clazz = dexPathList.javaClass
        val methods = clazz.declaredMethods.filter { it.name in names }
        for (args in argCandidates) {
            val method: Method = methods.firstOrNull { matches(it, args) } ?: continue
            try {
                method.isAccessible = true
            } catch (_: Throwable) {
            }
            val result = method.invoke(null, *args.toTypedArray())
            val array: Array<*> = when (result) {
                is Array<*> -> result
                is List<*> -> result.toTypedArray()
                else -> continue
            }
            if (array.isNotEmpty()) {
                return array
            }
        }
        return null
    }

    private fun matches(method: Method, args: List<Any>): Boolean {
        val types = method.parameterTypes
        if (types.size != args.size) {
            return false
        }
        for (i in types.indices) {
            val arg = args[i]
            val type = types[i]
            if (type == Int::class.javaPrimitiveType || type == Int::class.javaObjectType) {
                if (arg !is Int) return false
            } else if (!type.isInstance(arg)) {
                return false
            }
        }
        return true
    }

    private fun findField(clazz: Class<*>, name: String): java.lang.reflect.Field? {
        var current: Class<*>? = clazz
        while (current != null) {
            try {
                val field = current.getDeclaredField(name)
                field.isAccessible = true
                return field
            } catch (_: NoSuchFieldException) {
                current = current.superclass
            } catch (t: Throwable) {
                Log.w(TAG, "findField $name failed", t)
                return null
            }
        }
        return null
    }
}
