package dev.austech.atlas.module;

import dev.austech.cosmo.spigot.command.CommandManager;
import org.bukkit.Bukkit;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.plugin.Plugin;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Test double mirroring Atlas {@code Module}'s lifecycle, fields, and public API.
 */
public abstract class Module {

    private final String name;
    private final boolean enabledByDefault;
    private final boolean autoDiscoverCommands;
    private final Set<String> depends;

    private final Set<CommandEntry> declaredCommands = new LinkedHashSet<CommandEntry>();
    private final Set<CommandEntry> activeCommands = new LinkedHashSet<CommandEntry>();
    private final Set<Listener> declaredListeners = new LinkedHashSet<Listener>();
    private final Set<Listener> activeListeners = new LinkedHashSet<Listener>();

    private Plugin plugin;
    private CommandManager commandManager;
    private boolean enabled;

    public int enableCalls;
    public int disableCalls;

    protected Module() {
        ModuleInfo info = getClass().getAnnotation(ModuleInfo.class);
        if (info == null) {
            throw new IllegalStateException("Missing @ModuleInfo");
        }
        this.name = info.name();
        this.enabledByDefault = info.enabledByDefault();
        this.autoDiscoverCommands = info.autoDiscoverCommands();
        this.depends = new LinkedHashSet<String>(Arrays.asList(info.depends()));
    }

    public String getName() {
        return name;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public boolean isEnabledByDefault() {
        return enabledByDefault;
    }

    public boolean isAutoDiscoverCommands() {
        return autoDiscoverCommands;
    }

    public Set<String> getDepends() {
        return Collections.unmodifiableSet(depends);
    }

    public Plugin getPlugin() {
        return plugin;
    }

    public void registerListener(Listener listener) {
        if (!enabled) {
            declaredListeners.add(listener);
            return;
        }
        activateListener(listener);
    }

    public void registerCommand(Class<?> commandClass) {
        CommandEntry entry = new CommandEntry(commandClass, null);
        if (!enabled) {
            declaredCommands.add(entry);
            return;
        }
        activateCommand(entry);
    }

    public void registerCommand(Object commandInstance) {
        CommandEntry entry = new CommandEntry(null, commandInstance);
        if (!enabled) {
            declaredCommands.add(entry);
            return;
        }
        activateCommand(entry);
    }

    public void onEnable() {
    }

    public void onDisable() {
    }

    boolean enable(Plugin plugin, CommandManager commandManager) {
        if (enabled) {
            return false;
        }
        this.plugin = plugin;
        this.commandManager = commandManager;
        this.enabled = true;
        for (Listener listener : declaredListeners) {
            activateListener(listener);
        }
        if (this instanceof Listener) {
            activateListener((Listener) this);
        }
        for (CommandEntry entry : declaredCommands) {
            activateCommand(entry);
        }
        enableCalls++;
        onEnable();
        return true;
    }

    boolean disable() {
        if (!enabled) {
            return false;
        }
        disableCalls++;
        onDisable();
        for (Listener listener : activeListeners) {
            HandlerList.unregisterAll(listener);
        }
        activeListeners.clear();
        for (CommandEntry entry : activeCommands) {
            if (commandManager != null && plugin != null) {
                if (entry.commandInstance != null) {
                    commandManager.unregister(plugin, entry.commandInstance);
                } else if (entry.commandClass != null) {
                    commandManager.unregister(plugin, entry.commandClass);
                }
            }
        }
        activeCommands.clear();
        enabled = false;
        return true;
    }

    private void activateListener(Listener listener) {
        if (activeListeners.add(listener) && Bukkit.getServer() != null && plugin != null) {
            Bukkit.getPluginManager().registerEvents(listener, plugin);
        }
    }

    private void activateCommand(CommandEntry entry) {
        if (activeCommands.add(entry) && commandManager != null && plugin != null) {
            if (entry.commandInstance != null) {
                commandManager.register(plugin, entry.commandInstance);
            } else if (entry.commandClass != null) {
                commandManager.register(plugin, entry.commandClass);
            }
        }
    }

    public static final class CommandEntry {
        private final Class<?> commandClass;
        private final Object commandInstance;

        CommandEntry(Class<?> commandClass, Object commandInstance) {
            this.commandClass = commandClass;
            this.commandInstance = commandInstance;
        }
    }
}
