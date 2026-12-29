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
import java.util.*;

/**
 * Hot-reloader and ownership bridge for Atlas {@code Module}s ({@code dev.austech.atlas.module.*}).
 *
 * <p>Uses pure reflection against the plugin's {@link ClassLoader} so CosmoHotswap has zero
 * compile-time dependency on Atlas and silently no-ops on servers without Atlas.</p>
 */
public final class AtlasModuleReloader {

    private static final String MODULE_MANAGER_CLASS = "dev.austech.atlas.module.ModuleManager";
    private static final String MODULE_CLASS = "dev.austech.atlas.module.Module";
    private static final String MODULE_INFO_CLASS = "dev.austech.atlas.module.ModuleInfo";
    private static final String COSMO_COMMAND_CLASS = "dev.austech.cosmo.spigot.command.Command";

    private final Object moduleManager;
    private final Class<?> moduleBaseClass;
    private final Class<? extends Annotation> moduleInfoAnnotation;
    private final Class<? extends Annotation> cosmoCommandAnnotation;
    private final Set<Class<?>> reloadedModuleClasses = new LinkedHashSet<Class<?>>();

    @SuppressWarnings("unchecked")
    public static AtlasModuleReloader tryCreate(ClassLoader classLoader) {
        Object manager = PluginClassLoaderSupport.loadBukkitService(classLoader, MODULE_MANAGER_CLASS);
        if (manager == null) {
            return null;
        }
        try {
            Class<?> moduleClass = Class.forName(MODULE_CLASS, false, classLoader);
            Class<? extends Annotation> moduleInfo =
                    (Class<? extends Annotation>) Class.forName(MODULE_INFO_CLASS, false, classLoader);
            Class<? extends Annotation> cmdAnn = null;
            try {
                cmdAnn = (Class<? extends Annotation>) Class.forName(COSMO_COMMAND_CLASS, false, classLoader);
            } catch (ClassNotFoundException ignored) {
                // Cosmo command annotation optional
            }
            return new AtlasModuleReloader(manager, moduleClass, moduleInfo, cmdAnn);
        } catch (Throwable t) {
            HotswapLog.debug("Atlas module classes unavailable: " + t.getMessage());
            return null;
        }
    }

    private AtlasModuleReloader(
            Object moduleManager,
            Class<?> moduleBaseClass,
            Class<? extends Annotation> moduleInfoAnnotation,
            Class<? extends Annotation> cosmoCommandAnnotation
    ) {
        this.moduleManager = moduleManager;
        this.moduleBaseClass = moduleBaseClass;
        this.moduleInfoAnnotation = moduleInfoAnnotation;
        this.cosmoCommandAnnotation = cosmoCommandAnnotation;
    }

    public boolean isModuleClass(Class<?> clazz) {
        return clazz != null && moduleBaseClass.isAssignableFrom(clazz) && clazz != moduleBaseClass;
    }

    /**
     * Step 1 of the reload pipeline: reload, re-instantiate, register, or unregister any Atlas
     * {@code Module} subclasses present in the current batch.
     */
    public void processBatch(ReloadContext context) {
        if (!context.getConfig().isReloadModules()) {
            return;
        }

        for (Map.Entry<Class<?>, ReloadKind> entry : context.getBatch().entrySet()) {
            Class<?> clazz = entry.getKey();
            ReloadKind kind = entry.getValue();
            if (!isModuleClass(clazz)) {
                continue;
            }
            if (clazz.isInterface() || Modifier.isAbstract(clazz.getModifiers()) || clazz.isAnonymousClass()) {
                continue;
            }
            try {
                handleModuleClass(context, clazz, kind);
            } catch (Throwable t) {
                HotswapLog.warning("Failed to hot-reload Atlas module " + clazz.getName(), t);
                context.recordOutcome(new ReloadOutcome(
                        clazz,
                        kind,
                        ReloadOutcome.Category.ERROR,
                        "module reload failed: " + rootMessage(t),
                        t
                ));
            }
        }
        // Reload owning enabled modules when a non-listener/non-command/non-menu child class
        // inside a module's package tree changes (e.g. ModModeItem subclasses, managers, helpers).
        // Executed after specialized in-place reloaders so Listeners, Commands, and Menus stay in-place.
    }

    /**
     * Step 6 of the reload pipeline: for any remaining unhandled classes inside an enabled Atlas
     * module's package tree (such as {@code ModModeItem} implementations, managers, or helpers whose
     * constructor/onEnable wiring must re-run), reload their owning module once per batch.
     */
    public void processOwningModulesForUnhandledClasses(ReloadContext context) {
        if (!context.getConfig().isReloadModules() || !context.getConfig().isReloadOwningModule()) {
            return;
        }

        // Group unhandled classes by owning enabled module while preserving batch order
        Map<Object, List<Map.Entry<Class<?>, ReloadKind>>> byModule =
                new IdentityHashMap<Object, List<Map.Entry<Class<?>, ReloadKind>>>();
        List<Object> orderedModules = new ArrayList<Object>();

        for (Map.Entry<Class<?>, ReloadKind> entry : context.getBatch().entrySet()) {
            Class<?> clazz = entry.getKey();
            if (context.isSpecialized(clazz) || isModuleClass(clazz)) {
                continue;
            }
            Object owningModule = findOwningModuleForClass(clazz);
            if (owningModule == null || !isModuleEnabled(owningModule)) {
                continue;
            }
            if (reloadedModuleClasses.contains(owningModule.getClass())) {
                context.markSpecialized(clazz);
                continue;
            }
            List<Map.Entry<Class<?>, ReloadKind>> list = byModule.get(owningModule);
            if (list == null) {
                list = new ArrayList<Map.Entry<Class<?>, ReloadKind>>();
                byModule.put(owningModule, list);
                orderedModules.add(owningModule);
            }
            list.add(entry);
        }

        for (Object owningModule : orderedModules) {
            List<Map.Entry<Class<?>, ReloadKind>> triggers = byModule.get(owningModule);
            String moduleName = getModuleName(owningModule);
            try {
                boolean enabled = reloadExistingModule(context, owningModule);
                reloadedModuleClasses.add(owningModule.getClass());
                for (Map.Entry<Class<?>, ReloadKind> trigger : triggers) {
                    context.recordOutcome(new ReloadOutcome(
                            trigger.getKey(),
                            trigger.getValue(),
                            ReloadOutcome.Category.MODULE,
                            enabled
                                    ? "reloaded owning module '" + moduleName + "'"
                                    : "failed to re-enable owning module '" + moduleName + "'"
                    ));
                }
            } catch (Throwable t) {
                HotswapLog.warning("Failed to reload owning module '" + moduleName + "'", t);
                for (Map.Entry<Class<?>, ReloadKind> trigger : triggers) {
                    context.recordOutcome(new ReloadOutcome(
                            trigger.getKey(),
                            trigger.getValue(),
                            ReloadOutcome.Category.ERROR,
                            "owning module '" + moduleName + "' reload failed: " + rootMessage(t),
                            t
                    ));
                }
            }
        }
    }

    private boolean reloadExistingModule(ReloadContext context, Object existing) throws Exception {
        Class<?> moduleClass = existing.getClass();
        boolean wasForced = !isEligibleForServer(existing);
        List<Object> transitiveDependents = collectTransitiveEnabledDependents(existing);
        Map<Object, Boolean> dependentForcedFlags = new IdentityHashMap<Object, Boolean>();
        for (Object dep : transitiveDependents) {
            dependentForcedFlags.put(dep, Boolean.valueOf(!isEligibleForServer(dep)));
        }

        Constructor<?> noArgCtor = findNoArgConstructor(moduleClass);
        if (context.getConfig().isReinstantiateModules() && noArgCtor != null) {
            noArgCtor.setAccessible(true);
            Object fresh = noArgCtor.newInstance();

            invokeUnregisterModule(existing);
            try {
                invokeRegisterModule(fresh, false);
            } catch (Exception registerEx) {
                try {
                    invokeRegisterModule(existing, false);
                    enableModuleWithoutPersisting(existing, wasForced);
                } catch (Throwable rollbackEx) {
                    HotswapLog.warning("Failed to roll back module '" + getModuleName(existing) + "'", rollbackEx);
                }
                throw registerEx;
            }

            boolean enabled = enableModuleWithoutPersisting(fresh, wasForced);
            if (enabled) {
                registerHotCreatedCommandsForModule(context, fresh);
                List<Object> restoreOrder = new ArrayList<Object>(transitiveDependents);
                Collections.reverse(restoreOrder);
                for (Object dep : restoreOrder) {
                    boolean depForced = Boolean.TRUE.equals(dependentForcedFlags.get(dep));
                    enableModuleWithoutPersisting(dep, depForced);
                }
            }
            markModuleAndOwnedClassesHandled(context, fresh);
            return enabled;
        }

        boolean enabled = invokeReloadModule(existing);
        if (enabled) {
            registerHotCreatedCommandsForModule(context, existing);
        }
        markModuleAndOwnedClassesHandled(context, existing);
        return enabled;
    }

    private void handleModuleClass(ReloadContext context, Class<?> moduleClass, ReloadKind kind) throws Exception {
        Object existing = findRegisteredModule(moduleClass);
        boolean noRegister = PluginClassLoaderSupport.isAnnotatedNoRegister(context.getClassLoader(), moduleClass);

        if (existing != null) {
            if (noRegister) {
                String name = getModuleName(existing);
                invokeUnregisterModule(existing);
                context.markHandledByModuleReload(moduleClass);
                context.recordOutcome(new ReloadOutcome(
                        moduleClass,
                        kind,
                        ReloadOutcome.Category.MODULE,
                        "unregistered module '" + name + "' (@NoRegister)"
                ));
                return;
            }

            boolean wasEnabled = isModuleEnabled(existing);
            boolean wasForced = wasEnabled && !isEligibleForServer(existing);
            List<Object> transitiveDependents = wasEnabled
                    ? collectTransitiveEnabledDependents(existing)
                    : Collections.emptyList();
            Map<Object, Boolean> dependentForcedFlags = new IdentityHashMap<Object, Boolean>();
            for (Object dep : transitiveDependents) {
                dependentForcedFlags.put(dep, Boolean.valueOf(!isEligibleForServer(dep)));
            }

            Constructor<?> noArgCtor = findNoArgConstructor(moduleClass);
            if (context.getConfig().isReinstantiateModules() && noArgCtor != null) {
                // Instantiate BEFORE unregistering so a broken constructor/annotation never drops the live module
                noArgCtor.setAccessible(true);
                Object fresh = noArgCtor.newInstance();

                invokeUnregisterModule(existing);
                try {
                    invokeRegisterModule(fresh, false);
                } catch (Exception registerEx) {
                    // Roll back to previous module instance if new @ModuleInfo name collides or fails validation
                    try {
                        invokeRegisterModule(existing, false);
                        if (wasEnabled) {
                            enableModuleWithoutPersisting(existing, wasForced);
                        }
                    } catch (Throwable rollbackEx) {
                        HotswapLog.warning("Failed to roll back module '" + getModuleName(existing) + "'", rollbackEx);
                    }
                    throw registerEx;
                }

                if (wasEnabled) {
                    boolean enabled = enableModuleWithoutPersisting(fresh, wasForced);
                    if (enabled) {
                        registerHotCreatedCommandsForModule(context, fresh);
                        List<Object> restoreOrder = new ArrayList<Object>(transitiveDependents);
                        Collections.reverse(restoreOrder);
                        for (Object dep : restoreOrder) {
                            boolean depForced = Boolean.TRUE.equals(dependentForcedFlags.get(dep));
                            enableModuleWithoutPersisting(dep, depForced);
                        }
                    }
                    markModuleAndOwnedClassesHandled(context, fresh);
                    String name = getModuleName(fresh);
                    context.recordOutcome(new ReloadOutcome(
                            moduleClass,
                            kind,
                            ReloadOutcome.Category.MODULE,
                            enabled
                                    ? "reloaded module '" + name + "'"
                                    : "re-registered module '" + name + "' (failed to enable)"
                    ));
                } else {
                    context.markHandledByModuleReload(moduleClass);
                    context.recordOutcome(new ReloadOutcome(
                            moduleClass,
                            kind,
                            ReloadOutcome.Category.MODULE,
                            "updated disabled module '" + getModuleName(fresh) + "'"
                    ));
                }
            } else {
                // In-place reload fallback when module requires constructor arguments or reinstantiation is disabled
                if (wasEnabled) {
                    boolean enabled = invokeReloadModule(existing);
                    if (enabled) {
                        registerHotCreatedCommandsForModule(context, existing);
                    }
                    markModuleAndOwnedClassesHandled(context, existing);
                    context.recordOutcome(new ReloadOutcome(
                            moduleClass,
                            kind,
                            ReloadOutcome.Category.MODULE,
                            enabled
                                    ? "reloaded module '" + getModuleName(existing) + "' (in-place)"
                                    : "failed to re-enable module '" + getModuleName(existing) + "'"
                    ));
                } else {
                    context.markHandledByModuleReload(moduleClass);
                    context.recordOutcome(new ReloadOutcome(
                            moduleClass,
                            kind,
                            ReloadOutcome.Category.MODULE,
                            "updated disabled module '" + getModuleName(existing) + "'"
                    ));
                }
            }
            return;
        }

        // Brand-new module (or one that previously had @NoRegister removed)
        if (!noRegister && moduleClass.isAnnotationPresent(moduleInfoAnnotation)) {
            Constructor<?> noArgCtor = findNoArgConstructor(moduleClass);
            if (noArgCtor == null) {
                HotswapLog.warning("Cannot auto-register new Module " + moduleClass.getName()
                        + ": no no-arg constructor.");
                return;
            }
            noArgCtor.setAccessible(true);
            Object fresh = noArgCtor.newInstance();
            invokeRegisterModuleDefault(fresh);
            if (isModuleEnabled(fresh)) {
                registerHotCreatedCommandsForModule(context, fresh);
            }
            markModuleAndOwnedClassesHandled(context, fresh);
            context.recordOutcome(new ReloadOutcome(
                    moduleClass,
                    kind,
                    ReloadOutcome.Category.MODULE,
                    "registered new module '" + getModuleName(fresh) + "'"
                            + (isModuleEnabled(fresh) ? " (enabled)" : " (disabled)")
            ));
        }
    }

    // ---- Ownership & resource queries used by ListenerReloader and CosmoCommandReloader ----

    /**
     * Resolves the registered Atlas {@code Module} that owns {@code clazz}, checking:
     * <ol>
     *   <li>Direct membership in any module's active or declared listeners/commands</li>
     *   <li>Most-specific package ownership matching {@code Module.runCommandDiscovery} rules</li>
     * </ol>
     */
    public Object findOwningModuleForClass(Class<?> clazz) {
        if (clazz == null) {
            return null;
        }
        Collection<Object> modules = getAllModules();
        if (modules.isEmpty()) {
            return null;
        }

        // 1. Direct membership in declared/active listeners or commands
        for (Object module : modules) {
            if (module.getClass() == clazz) {
                return module;
            }
            if (containsListenerClass(module, "activeListeners", clazz)
                    || containsListenerClass(module, "declaredListeners", clazz)
                    || containsCommandClass(module, "activeCommands", clazz)
                    || containsCommandClass(module, "declaredCommands", clazz)) {
                return module;
            }
        }

        // 2. Most-specific package ownership (respecting sibling modules in shared packages)
        String targetPkgName = packageNameOf(clazz);
        if (targetPkgName.isEmpty()) {
            return null;
        }

        Map<String, List<Object>> modulesByPackage = new LinkedHashMap<String, List<Object>>();
        for (Object module : modules) {
            String pkgName = packageNameOf(module.getClass());
            if (pkgName.isEmpty()) {
                continue;
            }
            List<Object> list = modulesByPackage.get(pkgName);
            if (list == null) {
                list = new ArrayList<Object>();
                modulesByPackage.put(pkgName, list);
            }
            list.add(module);
        }

        String bestPkg = null;
        Object bestModule = null;
        for (Map.Entry<String, List<Object>> entry : modulesByPackage.entrySet()) {
            String modPkg = entry.getKey();
            if (!isInPackage(targetPkgName, modPkg)) {
                continue;
            }
            if (bestPkg == null || modPkg.length() > bestPkg.length()) {
                bestPkg = modPkg;
                // Ambiguous if multiple modules share the exact same package
                bestModule = entry.getValue().size() == 1 ? entry.getValue().get(0) : null;
            }
        }
        return bestModule;
    }

    /**
     * Finds all active Bukkit {@code Listener} instances of exact type {@code listenerClass} tracked
     * by currently enabled Atlas modules (catches listeners that previously had 0 {@code @EventHandler} methods).
     *
     * @return identity map of {@code listenerInstance -> owningPlugin}
     */
    public Map<Object, Object> findActiveListenersOfType(Class<?> listenerClass, Object fallbackPlugin) {
        Map<Object, Object> found = new IdentityHashMap<Object, Object>();
        for (Object module : getEnabledModules()) {
            Object plugin = getModulePlugin(module);
            if (plugin == null) {
                plugin = fallbackPlugin;
            }
            for (Object listener : readCollectionField(module, "activeListeners")) {
                if (listener != null && listener.getClass() == listenerClass) {
                    found.put(listener, plugin);
                }
            }
        }
        return found;
    }

    /**
     * Finds all active Cosmo command bindings of exact type {@code commandClass} tracked by
     * currently enabled Atlas modules.
     */
    public List<CommandBinding> findActiveCommandBindingsOfType(Class<?> commandClass, Object fallbackPlugin) {
        List<CommandBinding> result = new ArrayList<CommandBinding>();
        for (Object module : getEnabledModules()) {
            Object plugin = getModulePlugin(module);
            if (plugin == null) {
                plugin = fallbackPlugin;
            }
            for (Object entry : readCollectionField(module, "activeCommands")) {
                Class<?> entryClass = resolveCommandEntryClass(entry);
                if (entryClass == commandClass) {
                    Object instance = PluginClassLoaderSupport.readFieldValue(entry, "commandInstance");
                    result.add(new CommandBinding(plugin, instance, module));
                }
            }
        }
        return result;
    }

    /**
     * Instantiates (injecting the owning {@code Module} if a 1-arg module constructor exists) and
     * registers {@code commandClass} through {@code module.registerCommand(...)} so the module
     * manages its lifecycle cleanly.
     */
    public boolean registerNewCommandOnModule(Object module, Class<?> commandClass) throws Exception {
        if (module == null || !isModuleEnabled(module)) {
            return false;
        }
        if (hasInstanceCosmoCommandMethods(commandClass)) {
            Constructor<?> moduleCtor = findModuleInjectedConstructor(commandClass, module.getClass());
            if (moduleCtor != null) {
                moduleCtor.setAccessible(true);
                Object instance = moduleCtor.newInstance(module);
                Method registerInstance = moduleBaseClass.getMethod("registerCommand", Object.class);
                registerInstance.invoke(module, instance);
                return true;
            }
            Constructor<?> noArg = findNoArgConstructor(commandClass);
            if (noArg == null) {
                return false;
            }
        }
        Method registerClass = moduleBaseClass.getMethod("registerCommand", Class.class);
        registerClass.invoke(module, commandClass);
        return true;
    }

    public boolean isModuleEnabled(Object module) {
        try {
            return Boolean.TRUE.equals(moduleBaseClass.getMethod("isEnabled").invoke(module));
        } catch (Throwable ignored) {
            return false;
        }
    }

    public boolean isModuleAutoDiscoverCommands(Object module) {
        try {
            return Boolean.TRUE.equals(moduleBaseClass.getMethod("isAutoDiscoverCommands").invoke(module));
        } catch (Throwable ignored) {
            return false;
        }
    }

    public String getModuleName(Object module) {
        try {
            Object name = moduleBaseClass.getMethod("getName").invoke(module);
            return name != null ? String.valueOf(name) : module.getClass().getSimpleName();
        } catch (Throwable ignored) {
            return module.getClass().getSimpleName();
        }
    }

    public Object getModulePlugin(Object module) {
        try {
            return moduleBaseClass.getMethod("getPlugin").invoke(module);
        } catch (Throwable ignored) {
            return null;
        }
    }

    // ---- Internal helpers ----

    private void registerHotCreatedCommandsForModule(ReloadContext context, Object module) {
        if (!isModuleEnabled(module) || !isModuleAutoDiscoverCommands(module)) {
            return;
        }
        for (Class<?> created : context.getHotCreatedClasses()) {
            if (isModuleClass(created)
                    || created.isInterface()
                    || Modifier.isAbstract(created.getModifiers())
                    || created.isAnonymousClass()
                    || PluginClassLoaderSupport.isAnnotatedNoRegister(context.getClassLoader(), created)) {
                continue;
            }
            if (!hasCosmoCommandMethods(created)) {
                continue;
            }
            if (containsCommandClass(module, "activeCommands", created)) {
                continue;
            }
            if (findOwningModuleForClass(created) == module) {
                try {
                    registerNewCommandOnModule(module, created);
                } catch (Throwable t) {
                    HotswapLog.warning("Failed to re-attach hot-created command " + created.getName()
                            + " to reloaded module '" + getModuleName(module) + "'", t);
                }
            }
        }
    }

    private void markModuleAndOwnedClassesHandled(ReloadContext context, Object module) {
        reloadedModuleClasses.add(module.getClass());
        context.markHandledByModuleReload(module.getClass());
        for (Object listener : readCollectionField(module, "activeListeners")) {
            if (listener != null) {
                context.markHandledByModuleReload(listener.getClass());
            }
        }
        for (Object cmdEntry : readCollectionField(module, "activeCommands")) {
            Class<?> cmdClass = resolveCommandEntryClass(cmdEntry);
            if (cmdClass != null) {
                context.markHandledByModuleReload(cmdClass);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private Object findRegisteredModule(Class<?> moduleClass) {
        try {
            Method getModule = moduleManager.getClass().getMethod("getModule", Class.class);
            Optional<Object> opt = (Optional<Object>) getModule.invoke(moduleManager, moduleClass);
            return opt != null && opt.isPresent() ? opt.get() : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private Collection<Object> getAllModules() {
        try {
            Method getModules = moduleManager.getClass().getMethod("getModules");
            Collection<Object> col = (Collection<Object>) getModules.invoke(moduleManager);
            return col != null ? col : Collections.emptyList();
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
    }

    @SuppressWarnings("unchecked")
    private List<Object> getEnabledModules() {
        try {
            Method getEnabled = moduleManager.getClass().getMethod("getEnabledModules");
            List<Object> list = (List<Object>) getEnabled.invoke(moduleManager);
            return list != null ? list : Collections.emptyList();
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
    }

    private boolean isEligibleForServer(Object module) {
        try {
            Method method = moduleManager.getClass().getMethod("isEligibleForServer", moduleBaseClass);
            return Boolean.TRUE.equals(method.invoke(moduleManager, module));
        } catch (Throwable ignored) {
            return true;
        }
    }

    private List<Object> collectTransitiveEnabledDependents(Object rootModule) {
        List<Object> ordered = new ArrayList<Object>();
        Set<Object> visited = Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>());
        visitEnabledDependents(rootModule, visited, ordered);
        return ordered;
    }

    @SuppressWarnings("unchecked")
    private void visitEnabledDependents(Object current, Set<Object> visited, List<Object> postOrder) {
        try {
            Method getDeps = moduleManager.getClass().getMethod("getEnabledDependents", moduleBaseClass);
            List<Object> deps = (List<Object>) getDeps.invoke(moduleManager, current);
            if (deps == null) {
                return;
            }
            for (Object dep : deps) {
                if (visited.add(dep)) {
                    visitEnabledDependents(dep, visited, postOrder);
                    postOrder.add(dep);
                }
            }
        } catch (Throwable ignored) {
            // Ignore
        }
    }

    private void invokeUnregisterModule(Object module) throws Exception {
        Method unregister = moduleManager.getClass().getMethod("unregisterModule", moduleBaseClass);
        unregister.invoke(moduleManager, module);
    }

    private void invokeRegisterModule(Object module, boolean autoEnable) throws Exception {
        Method register = moduleManager.getClass().getMethod("registerModule", moduleBaseClass, boolean.class);
        register.invoke(moduleManager, module, Boolean.valueOf(autoEnable));
    }

    private void invokeRegisterModuleDefault(Object module) throws Exception {
        Method register = moduleManager.getClass().getMethod("registerModule", moduleBaseClass);
        register.invoke(moduleManager, module);
    }

    private boolean invokeReloadModule(Object module) throws Exception {
        Method reload = moduleManager.getClass().getMethod("reloadModule", moduleBaseClass);
        return Boolean.TRUE.equals(reload.invoke(moduleManager, module));
    }

    private boolean enableModuleWithoutPersisting(Object module, boolean force) throws Exception {
        // Prefer internal method with persist=false so hot-reloading never mutates modules.yml
        try {
            Method internal = moduleManager.getClass().getDeclaredMethod(
                    "enableModuleInternal", moduleBaseClass, boolean.class, boolean.class
            );
            internal.setAccessible(true);
            synchronized (moduleManager) {
                return Boolean.TRUE.equals(internal.invoke(
                        moduleManager, module, Boolean.valueOf(force), Boolean.FALSE
                ));
            }
        } catch (NoSuchMethodException ignored) {
            Method enable = moduleManager.getClass().getMethod("enableModule", moduleBaseClass, boolean.class);
            return Boolean.TRUE.equals(enable.invoke(moduleManager, module, Boolean.valueOf(force)));
        }
    }

    private boolean containsListenerClass(Object module, String fieldName, Class<?> targetClass) {
        for (Object listener : readCollectionField(module, fieldName)) {
            if (listener != null && listener.getClass() == targetClass) {
                return true;
            }
        }
        return false;
    }

    private boolean containsCommandClass(Object module, String fieldName, Class<?> targetClass) {
        for (Object entry : readCollectionField(module, fieldName)) {
            if (resolveCommandEntryClass(entry) == targetClass) {
                return true;
            }
        }
        return false;
    }

    private static Collection<?> readCollectionField(Object target, String fieldName) {
        Object value = PluginClassLoaderSupport.readFieldValue(target, fieldName);
        if (value instanceof Collection) {
            return new ArrayList<Object>((Collection<?>) value);
        }
        return Collections.emptyList();
    }

    private static Class<?> resolveCommandEntryClass(Object entry) {
        if (entry == null) {
            return null;
        }
        Object instance = PluginClassLoaderSupport.readFieldValue(entry, "commandInstance");
        if (instance != null) {
            return instance.getClass();
        }
        Object clazz = PluginClassLoaderSupport.readFieldValue(entry, "commandClass");
        return clazz instanceof Class ? (Class<?>) clazz : null;
    }

    private boolean hasCosmoCommandMethods(Class<?> clazz) {
        if (cosmoCommandAnnotation == null) {
            return false;
        }
        for (Method m : clazz.getDeclaredMethods()) {
            if (m.isAnnotationPresent(cosmoCommandAnnotation)) {
                return true;
            }
        }
        return false;
    }

    private boolean hasInstanceCosmoCommandMethods(Class<?> clazz) {
        if (cosmoCommandAnnotation == null) {
            return false;
        }
        for (Method m : clazz.getDeclaredMethods()) {
            if (m.isAnnotationPresent(cosmoCommandAnnotation) && !Modifier.isStatic(m.getModifiers())) {
                return true;
            }
        }
        return false;
    }

    private Constructor<?> findModuleInjectedConstructor(Class<?> commandClass, Class<?> concreteModuleClass) {
        Constructor<?> fallback = null;
        for (Constructor<?> ctor : commandClass.getDeclaredConstructors()) {
            Class<?>[] params = ctor.getParameterTypes();
            if (params.length == 1
                    && moduleBaseClass.isAssignableFrom(params[0])
                    && params[0].isAssignableFrom(concreteModuleClass)) {
                if (params[0] == concreteModuleClass) {
                    return ctor;
                }
                fallback = ctor;
            }
        }
        return fallback;
    }

    private static Constructor<?> findNoArgConstructor(Class<?> clazz) {
        try {
            return clazz.getDeclaredConstructor();
        } catch (NoSuchMethodException ignored) {
            return null;
        }
    }

    private static String packageNameOf(Class<?> clazz) {
        Package pkg = clazz.getPackage();
        if (pkg != null) {
            return pkg.getName();
        }
        String name = clazz.getName();
        int lastDot = name.lastIndexOf('.');
        return lastDot >= 0 ? name.substring(0, lastDot) : "";
    }

    private static boolean isInPackage(String packageName, String basePackage) {
        return packageName.equals(basePackage) || packageName.startsWith(basePackage + ".");
    }

    private static String rootMessage(Throwable t) {
        Throwable cursor = t;
        while (cursor.getCause() != null) {
            cursor = cursor.getCause();
        }
        String msg = cursor.getMessage();
        return msg != null && !msg.isEmpty() ? msg : cursor.getClass().getSimpleName();
    }

    /**
     * Represents an existing command handler binding tracked by a {@code Module}.
     */
    public static final class CommandBinding {
        private final Object plugin;
        private final Object targetInstance;
        private final Object owningModule;

        public CommandBinding(Object plugin, Object targetInstance, Object owningModule) {
            this.plugin = plugin;
            this.targetInstance = targetInstance;
            this.owningModule = owningModule;
        }

        public Object getPlugin() {
            return plugin;
        }

        public Object getTargetInstance() {
            return targetInstance;
        }

        public Object getOwningModule() {
            return owningModule;
        }
    }
}
