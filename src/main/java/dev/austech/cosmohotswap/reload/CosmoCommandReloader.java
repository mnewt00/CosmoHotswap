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
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.*;

/**
 * Hot-reloader for Cosmo's annotation-driven {@code CommandManager}
 * ({@code dev.austech.cosmo.spigot.command.CommandManager}).
 *
 * <p>Preserves stateful command handler instances (including {@code ModuleCommand<T>} instances
 * injected with their owning Atlas {@code Module}, {@code CosmoCommand}, etc.) by inspecting
 * the live {@code CommandNode} tree and enabled module {@code activeCommands}, cleanly
 * unregistering stale nodes/aliases, and re-registering updated {@code @Command} methods.</p>
 */
public final class CosmoCommandReloader {

    private static final String COMMAND_MANAGER_CLASS = "dev.austech.cosmo.spigot.command.CommandManager";
    private static final String COMMAND_ANNOTATION_CLASS = "dev.austech.cosmo.spigot.command.Command";

    private CosmoCommandReloader() {
    }

    @SuppressWarnings("unchecked")
    public static void processBatch(ReloadContext context) {
        ClassLoader cl = context.getClassLoader();
        Object commandManager = PluginClassLoaderSupport.loadBukkitService(cl, COMMAND_MANAGER_CLASS);
        if (commandManager == null) {
            return;
        }

        Class<? extends Annotation> commandAnnotation;
        Class<?> pluginInterface;
        try {
            commandAnnotation = (Class<? extends Annotation>) Class.forName(COMMAND_ANNOTATION_CLASS, false, cl);
            pluginInterface = Class.forName("org.bukkit.plugin.Plugin", false, cl);
        } catch (ClassNotFoundException ignored) {
            return;
        }

        try {
            Method getRootNode = commandManager.getClass().getMethod("getRootNode");
            Method registerClass = commandManager.getClass().getMethod("register", pluginInterface, Class.class);
            Method registerObject = commandManager.getClass().getMethod("register", pluginInterface, Object.class);
            Method unregisterClass = commandManager.getClass().getMethod("unregister", pluginInterface, Class.class);
            Method unregisterObject = commandManager.getClass().getMethod("unregister", pluginInterface, Object.class);

            AtlasModuleReloader moduleReloader = context.getModuleReloader();

            for (Map.Entry<Class<?>, ReloadKind> entry : context.getBatch().entrySet()) {
                Class<?> clazz = entry.getKey();
                ReloadKind kind = entry.getValue();

                if (context.isHandledByModuleReload(clazz)) {
                    continue;
                }
                if (clazz.isInterface() || Modifier.isAbstract(clazz.getModifiers()) || clazz.isAnonymousClass()) {
                    continue;
                }

                try {
                    reloadCommandClass(
                            context,
                            commandManager,
                            clazz,
                            kind,
                            commandAnnotation,
                            getRootNode,
                            registerClass,
                            registerObject,
                            unregisterClass,
                            unregisterObject,
                            moduleReloader
                    );
                } catch (Throwable t) {
                    HotswapLog.warning("Failed to hot-reload Cosmo commands in " + clazz.getName(), t);
                    context.recordOutcome(new ReloadOutcome(
                            clazz,
                            kind,
                            ReloadOutcome.Category.ERROR,
                            "command reload failed: " + rootMessage(t),
                            t
                    ));
                }
            }
        } catch (Throwable t) {
            HotswapLog.warning("Failed to initialize CosmoCommandReloader", t);
        }
    }

    private static void reloadCommandClass(
            ReloadContext context,
            Object commandManager,
            Class<?> clazz,
            ReloadKind kind,
            Class<? extends Annotation> commandAnnotation,
            Method getRootNode,
            Method registerClass,
            Method registerObject,
            Method unregisterClass,
            Method unregisterObject,
            AtlasModuleReloader moduleReloader
    ) throws Exception {
        Object rootNode = getRootNode.invoke(commandManager);

        // Collect all currently registered (plugin, instance) bindings for clazz in CommandManager
        List<ExistingBinding> bindings = collectExistingBindings(rootNode, clazz);

        // Also include active module command entries (handles case where all @Command methods were temporarily removed)
        if (moduleReloader != null) {
            List<AtlasModuleReloader.CommandBinding> modBindings =
                    moduleReloader.findActiveCommandBindingsOfType(clazz, context.getOwnerPlugin());
            for (AtlasModuleReloader.CommandBinding mb : modBindings) {
                if (!containsBinding(bindings, mb.getPlugin(), mb.getTargetInstance())) {
                    bindings.add(new ExistingBinding(mb.getPlugin(), mb.getTargetInstance()));
                }
            }
        }

        boolean hasCommands = hasCommandMethods(clazz, commandAnnotation);
        boolean noRegister = PluginClassLoaderSupport.isAnnotatedNoRegister(context.getClassLoader(), clazz);

        if (!bindings.isEmpty()) {
            int reloadedCount = 0;
            for (ExistingBinding binding : bindings) {
                Object plugin = binding.plugin != null ? binding.plugin : context.getOwnerPlugin();
                if (binding.targetInstance != null) {
                    unregisterObject.invoke(commandManager, plugin, binding.targetInstance);
                    if (hasCommands && !noRegister) {
                        registerObject.invoke(commandManager, plugin, binding.targetInstance);
                        reloadedCount++;
                    }
                } else {
                    unregisterClass.invoke(commandManager, plugin, clazz);
                    if (hasCommands && !noRegister) {
                        registerClass.invoke(commandManager, plugin, clazz);
                        reloadedCount++;
                    }
                }
            }

            String detail = reloadedCount > 0
                    ? "reloaded Cosmo commands"
                    : "unregistered Cosmo commands";
            context.recordOutcome(new ReloadOutcome(
                    clazz,
                    kind,
                    ReloadOutcome.Category.COSMO_COMMAND,
                    detail
            ));
            return;
        }

        // Not currently registered: only consider registering if it now has @Command methods and is not @NoRegister
        if (!hasCommands || noRegister) {
            return;
        }
        if (moduleReloader != null && moduleReloader.isModuleClass(clazz)) {
            return;
        }

        // Check Atlas module ownership first so disabled modules never leak commands and enabled modules own them
        if (moduleReloader != null) {
            Object owningModule = moduleReloader.findOwningModuleForClass(clazz);
            if (owningModule != null) {
                if (!moduleReloader.isModuleEnabled(owningModule)) {
                    context.markSpecialized(clazz);
                    HotswapLog.debug("Skipped command class " + clazz.getSimpleName()
                            + ": owning module '" + moduleReloader.getModuleName(owningModule) + "' is disabled.");
                    return;
                }
                if (!moduleReloader.isModuleAutoDiscoverCommands(owningModule)) {
                    context.markSpecialized(clazz);
                    HotswapLog.debug("Skipped command class " + clazz.getSimpleName()
                            + ": owning module '" + moduleReloader.getModuleName(owningModule)
                            + "' has autoDiscoverCommands=false.");
                    return;
                }
                boolean registered = moduleReloader.registerNewCommandOnModule(owningModule, clazz);
                if (registered) {
                    context.recordOutcome(new ReloadOutcome(
                            clazz,
                            kind,
                            ReloadOutcome.Category.COSMO_COMMAND,
                            "registered command on module '" + moduleReloader.getModuleName(owningModule) + "'"
                    ));
                } else {
                    HotswapLog.warning("Cannot auto-register new command class " + clazz.getName()
                            + " on module '" + moduleReloader.getModuleName(owningModule)
                            + "': requires unsupported constructor arguments.");
                }
                return;
            }
        }

        // Standalone Cosmo command class (not belonging to any Atlas module)
        if (hasInstanceCommandMethods(clazz, commandAnnotation) && !hasNoArgConstructor(clazz)) {
            HotswapLog.warning("Cannot auto-register new Cosmo command class " + clazz.getName()
                    + ": requires constructor arguments and was not previously registered.");
            return;
        }

        registerClass.invoke(commandManager, context.getOwnerPlugin(), clazz);
        context.recordOutcome(new ReloadOutcome(
                clazz,
                kind,
                ReloadOutcome.Category.COSMO_COMMAND,
                "registered new Cosmo command"
        ));
    }

    private static List<ExistingBinding> collectExistingBindings(Object rootNode, Class<?> targetClass) throws Exception {
        List<ExistingBinding> bindings = new ArrayList<ExistingBinding>();
        if (rootNode == null) {
            return bindings;
        }
        Map<Object, Boolean> visitedNodes = new IdentityHashMap<Object, Boolean>();
        walkNodes(rootNode, targetClass, visitedNodes, bindings);
        return bindings;
    }

    @SuppressWarnings("unchecked")
    private static void walkNodes(
            Object node,
            Class<?> targetClass,
            Map<Object, Boolean> visitedNodes,
            List<ExistingBinding> out
    ) throws Exception {
        if (node == null || visitedNodes.put(node, Boolean.TRUE) != null) {
            return;
        }

        Method isExecutable = node.getClass().getMethod("isExecutable");
        if (Boolean.TRUE.equals(isExecutable.invoke(node))) {
            Object owningClass = node.getClass().getMethod("getOwningClass").invoke(node);
            if (targetClass.equals(owningClass)) {
                Object owningPlugin = node.getClass().getMethod("getOwningPlugin").invoke(node);
                Object targetInstance = node.getClass().getMethod("getTargetInstance").invoke(node);
                if (!containsBinding(out, owningPlugin, targetInstance)) {
                    out.add(new ExistingBinding(owningPlugin, targetInstance));
                }
            }
        }

        Collection<Object> children = (Collection<Object>) node.getClass().getMethod("getCanonicalChildren").invoke(node);
        if (children != null) {
            for (Object child : children) {
                walkNodes(child, targetClass, visitedNodes, out);
            }
        }
    }

    private static boolean containsBinding(List<ExistingBinding> bindings, Object plugin, Object targetInstance) {
        for (ExistingBinding b : bindings) {
            boolean samePlugin = (b.plugin == plugin) || (b.plugin != null && b.plugin.equals(plugin));
            if (samePlugin && b.targetInstance == targetInstance) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasCommandMethods(Class<?> clazz, Class<? extends Annotation> commandAnnotation) {
        for (Method m : clazz.getDeclaredMethods()) {
            if (m.isAnnotationPresent(commandAnnotation)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasInstanceCommandMethods(Class<?> clazz, Class<? extends Annotation> commandAnnotation) {
        for (Method m : clazz.getDeclaredMethods()) {
            if (m.isAnnotationPresent(commandAnnotation) && !Modifier.isStatic(m.getModifiers())) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasNoArgConstructor(Class<?> clazz) {
        try {
            clazz.getDeclaredConstructor();
            return true;
        } catch (NoSuchMethodException ignored) {
            return false;
        }
    }

    private static String rootMessage(Throwable t) {
        Throwable cursor = t;
        while (cursor.getCause() != null) {
            cursor = cursor.getCause();
        }
        String msg = cursor.getMessage();
        return msg != null && !msg.isEmpty() ? msg : cursor.getClass().getSimpleName();
    }

    private static final class ExistingBinding {
        final Object plugin;
        final Object targetInstance;

        ExistingBinding(Object plugin, Object targetInstance) {
            this.plugin = plugin;
            this.targetInstance = targetInstance;
        }
    }
}
