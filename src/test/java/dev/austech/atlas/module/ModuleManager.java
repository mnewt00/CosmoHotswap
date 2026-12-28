package dev.austech.atlas.module;

import dev.austech.cosmo.spigot.command.CommandManager;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Test double mirroring Atlas {@code ModuleManager}'s lifecycle and reflection surface.
 */
public final class ModuleManager {

    private final Plugin plugin;
    private final CommandManager commandManager;
    private final Map<String, Module> modulesByKey = new LinkedHashMap<String, Module>();
    private final Map<Class<? extends Module>, Module> modulesByClass = new LinkedHashMap<Class<? extends Module>, Module>();

    public final List<String> persistedChanges = new ArrayList<String>();
    public final List<String> lifecycleEvents = new ArrayList<String>();
    public boolean allowAllServerEligible = true;

    public ModuleManager(Plugin plugin, CommandManager commandManager) {
        this.plugin = plugin;
        this.commandManager = commandManager;
    }

    public synchronized void registerModule(Module module) {
        registerModule(module, module.isEnabledByDefault() && isEligibleForServer(module));
    }

    public synchronized void registerModule(Module module, boolean autoEnable) {
        String key = normalize(module.getName());
        if (modulesByKey.containsKey(key)) {
            throw new IllegalArgumentException("Duplicate module name: " + module.getName());
        }
        modulesByKey.put(key, module);
        modulesByClass.put(module.getClass(), module);
        lifecycleEvents.add("register:" + module.getName());
        if (autoEnable) {
            enableModuleInternal(module, false, false);
        }
    }

    public synchronized boolean unregisterModule(Module module) {
        String key = normalize(module.getName());
        if (modulesByKey.get(key) != module) {
            return false;
        }
        disableModuleInternal(module, true, false);
        modulesByKey.remove(key);
        modulesByClass.remove(module.getClass());
        lifecycleEvents.add("unregister:" + module.getName());
        return true;
    }

    public synchronized boolean enableModule(Module module, boolean force) {
        return enableModuleInternal(module, force, true);
    }

    public synchronized boolean reloadModule(Module module) {
        if (!modulesByKey.containsValue(module)) {
            return false;
        }
        lifecycleEvents.add("reloadInPlace:" + module.getName());
        boolean wasForced = module.isEnabled() && !isEligibleForServer(module);
        List<Module> deps = getEnabledDependents(module);
        for (Module d : deps) {
            disableModuleInternal(d, false, false);
        }
        disableModuleInternal(module, false, false);
        boolean ok = enableModuleInternal(module, wasForced, false);
        if (ok) {
            for (Module d : deps) {
                enableModuleInternal(d, !isEligibleForServer(d), false);
            }
        }
        return ok;
    }

    private boolean enableModuleInternal(Module module, boolean force, boolean persist) {
        if (module.isEnabled()) {
            return false;
        }
        if (!force && !isEligibleForServer(module)) {
            return false;
        }
        for (String depName : module.getDepends()) {
            Module dep = modulesByKey.get(normalize(depName));
            if (dep == null || !dep.isEnabled()) {
                return false;
            }
        }
        boolean enabled = module.enable(plugin, commandManager);
        if (enabled) {
            lifecycleEvents.add("enable:" + module.getName());
            if (persist) {
                persistedChanges.add("persist-enable:" + module.getName());
            }
        }
        return enabled;
    }

    private boolean disableModuleInternal(Module module, boolean cascade, boolean persist) {
        if (!module.isEnabled()) {
            return false;
        }
        if (cascade) {
            for (Module dep : getEnabledDependents(module)) {
                disableModuleInternal(dep, true, persist);
            }
        }
        boolean disabled = module.disable();
        if (disabled) {
            lifecycleEvents.add("disable:" + module.getName());
            if (persist) {
                persistedChanges.add("persist-disable:" + module.getName());
            }
        }
        return disabled;
    }

    public synchronized boolean isEligibleForServer(Module module) {
        return allowAllServerEligible;
    }

    public synchronized List<Module> getEnabledDependents(Module module) {
        String key = normalize(module.getName());
        List<Module> deps = new ArrayList<Module>();
        for (Module candidate : modulesByKey.values()) {
            if (candidate == module || !candidate.isEnabled()) {
                continue;
            }
            for (String d : candidate.getDepends()) {
                if (normalize(d).equals(key)) {
                    deps.add(candidate);
                    break;
                }
            }
        }
        return deps;
    }

    public synchronized <T extends Module> Optional<T> getModule(Class<T> type) {
        Module m = modulesByClass.get(type);
        return m != null ? Optional.of(type.cast(m)) : Optional.<T>empty();
    }

    public synchronized Collection<Module> getModules() {
        return Collections.unmodifiableList(new ArrayList<Module>(modulesByKey.values()));
    }

    public synchronized List<Module> getEnabledModules() {
        List<Module> enabled = new ArrayList<Module>();
        for (Module m : modulesByKey.values()) {
            if (m.isEnabled()) {
                enabled.add(m);
            }
        }
        return enabled;
    }

    private static String normalize(String name) {
        return name.trim().toLowerCase(Locale.ROOT);
    }
}
