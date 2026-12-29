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

import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.Method;
import java.security.ProtectionDomain;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Standard Java agent entry point ({@code -javaagent:CosmoHotswap.jar}).
 *
 * <p>Works both standalone (with JDWP HotSwap or JetBrains Runtime {@code -XX:+AllowEnhancedClassRedefinition})
 * and alongside {@code -javaagent:hotswap-agent.jar}. When HotswapAgent is also present, this agent
 * automatically registers the {@code dev.austech.cosmohotswap} plugin package if not already scanned,
 * while {@link ReloadCoordinator} deduplicates all class events.</p>
 */
public final class CosmoHotswapAgent {

    private static final AtomicBoolean INSTALLED = new AtomicBoolean(false);

    private CosmoHotswapAgent() {
    }

    public static void premain(String agentArgs, Instrumentation instrumentation) {
        install(agentArgs, instrumentation);
    }

    public static void agentmain(String agentArgs, Instrumentation instrumentation) {
        install(agentArgs, instrumentation);
    }

    private static void install(String agentArgs, Instrumentation instrumentation) {
        ReloadCoordinator coordinator = ReloadCoordinator.getInstance();
        coordinator.getConfig().applyAgentArgs(agentArgs);

        if (!INSTALLED.compareAndSet(false, true)) {
            return;
        }

        ClassDirectoryWatcher watcher = ClassDirectoryWatcher.getInstance();
        watcher.setInstrumentation(instrumentation);

        instrumentation.addTransformer(new ClassFileTransformer() {
            @Override
            public byte[] transform(
                    ClassLoader loader,
                    String className,
                    Class<?> classBeingRedefined,
                    ProtectionDomain protectionDomain,
                    byte[] classfileBuffer
            ) {
                if (!PluginClassLoaderSupport.isPluginClassLoader(loader)) {
                    return null;
                }
                // Register each PluginClassLoader once (O(1) lookup) to auto-watch its extraClasspath/watchDirs
                watcher.registerPluginClassLoader(loader);

                if (classBeingRedefined != null) {
                    coordinator.enqueueRedefined(loader, classBeingRedefined);
                }
                return null;
            }
        }, true);

        tryRegisterWithHotswapAgentIfPresent();
        HotswapLog.info("CosmoHotswap Java agent installed (delayMs="
                + coordinator.getConfig().getDelayMs()
                + ", reloadModules=" + coordinator.getConfig().isReloadModules()
                + ", refreshMenus=" + coordinator.getConfig().isRefreshMenus() + ").");
    }

    /**
     * If {@code -javaagent:hotswap-agent.jar} was initialized before {@code CosmoHotswap.jar},
     * register our plugin package with HotswapAgent so {@code PluginClassLoader} patching and
     * {@code @OnClassFileEvent} new-class watching activate automatically without extra config.
     */
    private static void tryRegisterWithHotswapAgentIfPresent() {
        try {
            Class<?> pmClass = Class.forName("org.hotswap.agent.config.PluginManager");
            Object pm = pmClass.getMethod("getInstance").invoke(null);
            Object inst = pmClass.getMethod("getInstrumentation").invoke(pm);
            if (inst == null) {
                // HotswapAgent has not run premain yet; it will scan pluginPackages when it initializes
                return;
            }
            Object registry = pmClass.getMethod("getPluginRegistry").invoke(pm);
            Class<?> pluginClass = Class.forName("dev.austech.cosmohotswap.HotswapAgent");
            Method getRegisteredPlugins = registry.getClass().getMethod("getRegisteredPlugins");
            @SuppressWarnings("unchecked")
            java.util.Map<Class<?>, ?> registered = (java.util.Map<Class<?>, ?>) getRegisteredPlugins.invoke(registry);
            if (registered != null && registered.containsKey(pluginClass)) {
                return;
            }
            Method scanPlugins = registry.getClass().getMethod("scanPlugins", ClassLoader.class, String.class);
            scanPlugins.invoke(registry, CosmoHotswapAgent.class.getClassLoader(), "dev.austech.cosmohotswap");
            HotswapLog.info("Registered CosmoHotswap plugin with active HotswapAgent.");
        } catch (ClassNotFoundException ignored) {
            // Running standalone without HotswapAgent - totally fine
        } catch (Throwable t) {
            HotswapLog.debug("Skipped automatic HotswapAgent plugin registration: " + t.getMessage());
        }
    }
}
