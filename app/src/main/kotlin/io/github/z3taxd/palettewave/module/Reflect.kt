package io.github.z3taxd.palettewave.module

import java.lang.reflect.Field
import java.lang.reflect.Method

internal object Reflect {
    fun field(target: Any, name: String): Any? = findField(target.javaClass, name).get(target)

    fun findField(type: Class<*>, name: String): Field {
        var current: Class<*>? = type
        while (current != null) {
            try {
                return current.getDeclaredField(name).apply { isAccessible = true }
            } catch (_: NoSuchFieldException) {
                current = current.superclass
            }
        }
        throw NoSuchFieldException("${type.name}#$name")
    }

    fun call(target: Any, name: String, vararg args: Any?): Any? {
        val method = findMethod(target.javaClass, name, args)
        return method.invoke(target, *args)
    }

    private fun findMethod(type: Class<*>, name: String, args: Array<out Any?>): Method {
        var current: Class<*>? = type
        while (current != null) {
            for (m in current.declaredMethods) {
                if (m.name == name && matches(m.parameterTypes, args)) {
                    m.isAccessible = true
                    return m
                }
            }
            current = current.superclass
        }
        throw NoSuchMethodException("${type.name}#$name(${args.size} args)")
    }

    private fun matches(paramTypes: Array<Class<*>>, args: Array<out Any?>): Boolean {
        if (paramTypes.size != args.size) return false
        for (i in paramTypes.indices) {
            val arg = args[i]
            val p = paramTypes[i]
            if (arg == null) {
                if (p.isPrimitive) return false
            } else {
                val boxed = if (p.isPrimitive) boxedType(p) else p
                if (!boxed.isInstance(arg)) return false
            }
        }
        return true
    }

    private fun boxedType(primitive: Class<*>): Class<*> = when (primitive) {
        java.lang.Boolean.TYPE -> java.lang.Boolean::class.java
        java.lang.Byte.TYPE -> java.lang.Byte::class.java
        java.lang.Short.TYPE -> java.lang.Short::class.java
        java.lang.Character.TYPE -> java.lang.Character::class.java
        java.lang.Integer.TYPE -> java.lang.Integer::class.java
        java.lang.Long.TYPE -> java.lang.Long::class.java
        java.lang.Float.TYPE -> java.lang.Float::class.java
        java.lang.Double.TYPE -> java.lang.Double::class.java
        else -> primitive
    }
}
