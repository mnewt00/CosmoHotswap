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

package dev.austech.cosmohotswap.reload;

import dev.austech.cosmohotswap.HotswapLog;
import dev.austech.cosmohotswap.PluginClassLoaderSupport;
import dev.austech.cosmohotswap.ReloadKind;
import dev.austech.cosmohotswap.ReloadOutcome;

import java.lang.annotation.Annotation;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * Hot-reloader for Bukkit {@code Listener} classes.
 *
 * <p>Re-registers active listener instances found in Bukkit's {@code HandlerList} and/or in
 * enabled Atlas {@code Module#activeListeners} (preserving listener and module state, and
 * catching listeners that previously had zero {@code @EventHandler} methods).</p>
 */
public final class ListenerReloader {

    private ListenerReloader() {
    }

    @SuppressWarnings("unchecked")
    public static void processBatch(ReloadContext context) {
        ClassLoader cl = context.getClassLoader();
        Class<?> listenerInterface;
        Class<? extends Annotation> eventHandlerAnnotation;
        Class<?> handlerListClass;
        Class<?> regListenerClass;
        Class<?> bukkitClass;
        Class<?> pluginInterface;
        try {
            listenerInterface = Class.forName("org.bukkit.event.Listener", false, cl);
            eventHandlerAnnotation = (Class<? extends Annotation>) Class.forName(
                    "org.bukkit.event.EventHandler", false, cl
            );
            handlerListClass = Class.forName("org.bukkit.event.HandlerList", false, cl);
            regListenerClass = Class.forName("org.bukkit.plugin.RegisteredListener", false, cl);
            bukkitClass = Class.forName("org.bukkit.Bukkit", false, cl);
            pluginInterface = Class.forName("org.bukkit.plugin.Plugin", false, cl);
        } catch (ClassNotFoundException ignored) {
            return;
        }

        try {
            Method getHandlerLists = handlerListClass.getMethod("getHandlerLists");
            Method getRegisteredListeners = handlerListClass.getMethod("getRegisteredListeners");
            Method getListener = regListenerClass.getMethod("getListener");
            Method getPlugin = regListenerClass.getMethod("getPlugin");
            Method unregisterAll = handlerListClass.getMethod("unregisterAll", listenerInterface);

            Object pluginManager = bukkitClass.getMethod("getPluginManager").invoke(null);
            if (pluginManager == null) {
                return;
            }
            Method registerEvents = pluginManager.getClass().getMethod("registerEvents", listenerInterface, pluginInterface);

            AtlasModuleReloader moduleReloader = context.getModuleReloader();

            for (Map.Entry<Class<?>, ReloadKind> entry : context.getBatch().entrySet()) {
                Class<?> clazz = entry.getKey();
                ReloadKind kind = entry.getValue();

                if (context.isHandledByModuleReload(clazz)) {
                    continue;
                }
                if (!listenerInterface.isAssignableFrom(clazz) || clazz == listenerInterface) {
                    continue;
                }
                if (clazz.isInterface() || Modifier.isAbstract(clazz.getModifiers())) {
                    continue;
                }

                try {
                    reloadListenerClass(
                            context,
                            clazz,
                            kind,
                            eventHandlerAnnotation,
                            getHandlerLists,
                            getRegisteredListeners,
                            getListener,
                            getPlugin,
                            unregisterAll,
                            pluginManager,
                            registerEvents,
                            moduleReloader
                    );
                } catch (Throwable t) {
                    HotswapLog.warning("Failed to hot-reload Listener " + clazz.getName(), t);
                    context.recordOutcome(new ReloadOutcome(
                            clazz,
                            kind,
                            ReloadOutcome.Category.ERROR,
                            "listener reload failed: " + t.getMessage(),
                            t
                    ));
                }
            }
        } catch (Throwable t) {
            HotswapLog.warning("Failed to initialize ListenerReloader", t);
        }
    }

    @SuppressWarnings("unchecked")
    private static void reloadListenerClass(
            ReloadContext context,
            Class<?> clazz,
            ReloadKind kind,
            Class<? extends Annotation> eventHandlerAnnotation,
            Method getHandlerLists,
            Method getRegisteredListeners,
            Method getListener,
            Method getPlugin,
            Method unregisterAll,
            Object pluginManager,
            Method registerEvents,
            AtlasModuleReloader moduleReloader
    ) throws Exception {
        // Deduplicate active instances by identity, preserving each listener's owning Plugin
        Map<Object, Object> activeInstances = new IdentityHashMap<Object, Object>();

        List<Object> allLists = (List<Object>) getHandlerLists.invoke(null);
        if (allLists != null) {
            for (Object handlerList : allLists) {
                Object[] registered = (Object[]) getRegisteredListeners.invoke(handlerList);
                if (registered == null) {
                    continue;
                }
                for (Object reg : registered) {
                    Object instance = getListener.invoke(reg);
                    if (instance != null && instance.getClass() == clazz) {
                        Object regPlugin = getPlugin.invoke(reg);
                        activeInstances.put(instance, regPlugin != null ? regPlugin : context.getOwnerPlugin());
                    }
                }
            }
        }

        // Also check enabled Atlas modules' activeListeners (catches listeners that previously had 0 @EventHandler methods)
        if (moduleReloader != null) {
            Map<Object, Object> moduleListeners = moduleReloader.findActiveListenersOfType(
                    clazz, context.getOwnerPlugin()
            );
            for (Map.Entry<Object, Object> modEntry : moduleListeners.entrySet()) {
                activeInstances.putIfAbsent(modEntry.getKey(), modEntry.getValue());
            }
        }

        if (!activeInstances.isEmpty()) {
            for (Map.Entry<Object, Object> active : activeInstances.entrySet()) {
                Object listener = active.getKey();
                Object owningPlugin = active.getValue();
                unregisterAll.invoke(null, listener);
                registerEvents.invoke(pluginManager, listener, owningPlugin);
            }
            context.recordOutcome(new ReloadOutcome(
                    clazz,
                    kind,
                    ReloadOutcome.Category.LISTENER,
                    activeInstances.size() == 1
                            ? "reloaded listener"
                            : "reloaded " + activeInstances.size() + " listener instances"
            ));
            return;
        }

        // No active instances found: check whether this listener belongs to an Atlas module
        if (moduleReloader != null) {
            Object owningModule = moduleReloader.findOwningModuleForClass(clazz);
            if (owningModule != null) {
                // Do not auto-register module listeners outside module lifecycle (e.g. disabled module or conditional listener)
                context.markSpecialized(clazz);
                HotswapLog.debug("Skipped inactive module listener " + clazz.getSimpleName()
                        + " (owned by module '" + moduleReloader.getModuleName(owningModule) + "').");
                return;
            }
        }

        // Standalone Bukkit Listener: optionally auto-register if it has @EventHandler methods and a no-arg constructor
        if (!context.getConfig().isAutoRegisterNewListeners()
                || clazz.isAnonymousClass()
                || PluginClassLoaderSupport.isAnnotatedNoRegister(context.getClassLoader(), clazz)
                || !hasEventHandlerMethods(clazz, eventHandlerAnnotation)) {
            return;
        }

        Constructor<?> noArg = findNoArgConstructor(clazz);
        if (noArg == null) {
            HotswapLog.debug("Skipped unregistered Listener " + clazz.getSimpleName()
                    + " (requires constructor arguments).");
            return;
        }

        noArg.setAccessible(true);
        Object instance = noArg.newInstance();
        registerEvents.invoke(pluginManager, instance, context.getOwnerPlugin());
        context.recordOutcome(new ReloadOutcome(
                clazz,
                kind,
                ReloadOutcome.Category.LISTENER,
                "registered new listener"
        ));
    }

    private static boolean hasEventHandlerMethods(Class<?> clazz, Class<? extends Annotation> eventHandlerAnnotation) {
        Class<?> cursor = clazz;
        while (cursor != null && cursor != Object.class) {
            for (Method method : cursor.getDeclaredMethods()) {
                if (method.isAnnotationPresent(eventHandlerAnnotation)) {
                    return true;
                }
            }
            cursor = cursor.getSuperclass();
        }
        return false;
    }

    private static Constructor<?> findNoArgConstructor(Class<?> clazz) {
        try {
            return clazz.getDeclaredConstructor();
        } catch (NoSuchMethodException ignored) {
            return null;
        }
    }
}
