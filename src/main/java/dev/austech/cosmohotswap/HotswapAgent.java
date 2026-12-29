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

import org.hotswap.agent.annotation.*;
import org.hotswap.agent.command.Command;
import org.hotswap.agent.command.Scheduler;
import org.hotswap.agent.config.PluginConfiguration;
import org.hotswap.agent.javassist.CtClass;
import org.hotswap.agent.javassist.CtConstructor;
import org.hotswap.agent.util.PluginManagerInvoker;

/**
 * HotswapAgent {@link Plugin} integration for Bukkit, Cosmo, and Atlas.
 *
 * <p>All global hooks are {@code static} because HotswapAgent's {@code AnnotationProcessor} only
 * scans {@code static} {@code @Init} and {@code @OnClassLoadEvent} declarations during initial
 * plugin registration. Per-{@code PluginClassLoader} instances are initialized via
 * {@link #initPluginClassLoader(PluginConfiguration, ClassLoader)} to watch newly created
 * {@code .class} files in {@code extraClasspath}.</p>
 */
@Plugin(
        name = "CosmoHotswap",
        description = "Thread-safe hot-reload for Bukkit Listeners/Commands, Cosmo Commands/Menus, and Atlas Modules",
        testedVersions = {"1.8.8"},
        expectedVersions = {"1.8+"}
)
public class HotswapAgent {

    @Init
    static Scheduler scheduler;

    /**
     * Patches Bukkit's {@code PluginClassLoader} constructors so HotswapAgent automatically
     * initializes {@code extraClasspath}, {@code autoHotswap}, and file watchers for every
     * loaded Bukkit plugin.
     */
    @OnClassLoadEvent(
            classNameRegexp = "org\\.bukkit\\.plugin\\.java\\.PluginClassLoader",
            events = LoadEvent.DEFINE
    )
    public static void patchPluginClassLoader(CtClass ctClass) {
        try {
            for (CtConstructor ctor : ctClass.getDeclaredConstructors()) {
                ctor.insertAfter(
                        "try { org.hotswap.agent.config.PluginManager.getInstance().initClassLoader(this); }"
                                + " catch (Throwable ignored) {}"
                );
            }
            HotswapLog.info("Patched PluginClassLoader for automatic HotswapAgent initialization.");
        } catch (Throwable t) {
            HotswapLog.warning("Could not patch PluginClassLoader constructor", t);
        }
    }

    /**
     * Called by HotswapAgent whenever a classloader is initialized; binds a per-classloader
     * {@link HotswapAgent} plugin instance to each Bukkit {@code PluginClassLoader} so
     * {@link #onClassFileCreated(ClassLoader, String)} watches newly compiled classes.
     */
    @Init
    public static void initPluginClassLoader(PluginConfiguration configuration, ClassLoader appClassLoader) {
        if (!PluginClassLoaderSupport.isPluginClassLoader(appClassLoader)) {
            return;
        }
        ClassDirectoryWatcher.getInstance().registerPluginClassLoader(appClassLoader);
        try {
            PluginManagerInvoker.callInitializePlugin(HotswapAgent.class, appClassLoader);
            HotswapLog.debug("Initialized CosmoHotswap watcher for " + appClassLoader);
        } catch (Throwable t) {
            HotswapLog.warning("Failed to initialize CosmoHotswap plugin for " + appClassLoader, t);
        }
    }

    /**
     * Global redefinition hook (zero overhead during normal class loading).
     */
    @OnClassLoadEvent(classNameRegexp = ".*", events = LoadEvent.REDEFINE)
    public static void onClassRedefined(ClassLoader classLoader, Class<?> clazz) {
        if (clazz == null || !PluginClassLoaderSupport.isPluginClassLoader(classLoader)) {
            return;
        }
        ReloadCoordinator.getInstance().enqueueRedefined(classLoader, clazz, HotswapAgent::scheduleDelayed);
    }

    /**
     * Per-PluginClassLoader watcher for brand-new {@code .class} files written into {@code extraClasspath}.
     */
    @OnClassFileEvent(classNameRegexp = ".*", events = {FileEvent.CREATE})
    public void onClassFileCreated(ClassLoader classLoader, String className) {
        if (className == null || !PluginClassLoaderSupport.isPluginClassLoader(classLoader)) {
            return;
        }
        // Skip anonymous inner classes (Foo$1)
        if (className.matches(".*\\$\\d+$")) {
            return;
        }
        try {
            Class<?> loaded = Class.forName(className, false, classLoader);
            ReloadCoordinator.getInstance().enqueueCreated(classLoader, loaded, HotswapAgent::scheduleDelayed);
        } catch (Throwable t) {
            HotswapLog.debug("Deferred loading newly created class " + className + ": " + t.getMessage());
        }
    }

    private static void scheduleDelayed(final Runnable task, int delayMs) {
        Scheduler activeScheduler = scheduler;
        if (activeScheduler != null) {
            activeScheduler.scheduleCommand(new Command() {
                @Override
                public void executeCommand() {
                    task.run();
                }
            }, Math.max(0, delayMs));
        } else {
            ReloadCoordinator.getInstance().scheduleFallback(task, delayMs);
        }
    }
}
