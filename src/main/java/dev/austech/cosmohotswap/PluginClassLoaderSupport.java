/*
 * Copyright (C) 2026 AusTech Development
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 *
 */

package dev.austech.cosmohotswap;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * ClassLoader and reflection helpers for Spigot / Paper / PandaSpigot {@code PluginClassLoader}s.
 */
public final class PluginClassLoaderSupport {

    private PluginClassLoaderSupport() {
    }

    /**
     * Returns {@code true} if {@code classLoader} appears to be a Bukkit/Spigot/Paper plugin classloader.
     */
    public static boolean isPluginClassLoader(ClassLoader classLoader) {
        if (classLoader == null) {
            return false;
        }
        Class<?> cursor = classLoader.getClass();
        while (cursor != null && cursor != Object.class) {
            String name = cursor.getName();
            if (name.endsWith("PluginClassLoader") || name.endsWith("ConfiguredPluginClassLoader")) {
                return true;
            }
            cursor = cursor.getSuperclass();
        }
        return false;
    }

    /**
     * Resolves the owning Bukkit {@code Plugin} instance for a plugin {@link ClassLoader}.
     */
    public static Object resolveOwningPlugin(ClassLoader classLoader, Class<?> sampleClass) {
        if (classLoader == null) {
            return null;
        }

        // 1. Spigot / PandaSpigot / Paper PluginClassLoader stores 'plugin' (JavaPlugin) field
        Object fromField = readFieldValue(classLoader, "plugin");
        if (fromField != null) {
            return fromField;
        }

        // 2. Fallback: public Bukkit API JavaPlugin.getProvidingPlugin(Class)
        if (sampleClass != null) {
            try {
                Class<?> javaPluginClass = Class.forName("org.bukkit.plugin.java.JavaPlugin", false, classLoader);
                Method getProvidingPlugin = javaPluginClass.getMethod("getProvidingPlugin", Class.class);
                return getProvidingPlugin.invoke(null, sampleClass);
            } catch (Throwable ignored) {
                // Not a JavaPlugin-provided class or Bukkit not loaded yet
            }
        }
        return null;
    }

    /**
     * Checks whether a Bukkit {@code Plugin} instance is currently enabled.
     */
    public static boolean isPluginEnabled(Object plugin) {
        if (plugin == null) {
            return false;
        }
        try {
            Method isEnabled = plugin.getClass().getMethod("isEnabled");
            Object result = isEnabled.invoke(plugin);
            return Boolean.TRUE.equals(result);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Returns the display name of a Bukkit {@code Plugin} instance.
     */
    public static String getPluginName(Object plugin) {
        if (plugin == null) {
            return "unknown";
        }
        try {
            Method getName = plugin.getClass().getMethod("getName");
            Object result = getName.invoke(plugin);
            return result != null ? String.valueOf(result) : plugin.getClass().getSimpleName();
        } catch (Throwable ignored) {
            return plugin.getClass().getSimpleName();
        }
    }

    /**
     * Finds a declared field walking up the superclass hierarchy (inclusive of {@code clazz}).
     */
    public static Field findField(Class<?> clazz, String fieldName) {
        Class<?> cursor = clazz;
        while (cursor != null && cursor != Object.class) {
            try {
                Field field = cursor.getDeclaredField(fieldName);
                field.setAccessible(true);
                return field;
            } catch (NoSuchFieldException ignored) {
                cursor = cursor.getSuperclass();
            }
        }
        return null;
    }

    /**
     * Reads a field value from {@code target}, walking its superclass hierarchy.
     */
    public static Object readFieldValue(Object target, String fieldName) {
        if (target == null) {
            return null;
        }
        Field field = findField(target.getClass(), fieldName);
        if (field == null) {
            return null;
        }
        try {
            return field.get(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * Loads a Bukkit service from {@code Bukkit.getServicesManager().load(serviceClass)}.
     */
    public static Object loadBukkitService(ClassLoader classLoader, String serviceClassName) {
        try {
            Class<?> serviceClass = Class.forName(serviceClassName, false, classLoader);
            Class<?> bukkitClass = Class.forName("org.bukkit.Bukkit", false, classLoader);
            Object servicesManager = bukkitClass.getMethod("getServicesManager").invoke(null);
            if (servicesManager == null) {
                return null;
            }
            Method loadMethod = servicesManager.getClass().getMethod("load", Class.class);
            return loadMethod.invoke(servicesManager, serviceClass);
        } catch (ClassNotFoundException ignored) {
            return null;
        } catch (Throwable t) {
            HotswapLog.debug("Could not load Bukkit service " + serviceClassName + ": " + t.getMessage());
            return null;
        }
    }

    /**
     * Returns {@code true} if {@code clazz} is annotated with {@code dev.austech.atlas.module.NoRegister}.
     */
    public static boolean isAnnotatedNoRegister(ClassLoader classLoader, Class<?> clazz) {
        try {
            @SuppressWarnings("unchecked")
            Class<? extends java.lang.annotation.Annotation> noRegister =
                    (Class<? extends java.lang.annotation.Annotation>) Class.forName(
                            "dev.austech.atlas.module.NoRegister", false, classLoader
                    );
            return clazz.isAnnotationPresent(noRegister);
        } catch (ClassNotFoundException ignored) {
            return false;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Returns a clean human-readable class name (handles anonymous classes gracefully).
     */
    public static String displayClassName(Class<?> clazz) {
        if (clazz == null) {
            return "unknown";
        }
        String simple = clazz.getSimpleName();
        if (simple != null && !simple.isEmpty()) {
            return simple;
        }
        String full = clazz.getName();
        int lastDot = full.lastIndexOf('.');
        return lastDot >= 0 ? full.substring(lastDot + 1) : full;
    }
}
