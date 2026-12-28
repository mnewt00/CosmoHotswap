package dev.austech.cosmo.spigot.command;

import org.bukkit.plugin.Plugin;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Test double matching Cosmo Spigot's {@code CommandNode} reflection contract.
 */
public final class CommandNode {
    private final String name;
    private final Map<String, CommandNode> canonicalChildren = new LinkedHashMap<String, CommandNode>();
    private Plugin owningPlugin;
    private Object targetInstance;
    private Class<?> owningClass;

    public CommandNode(String name) {
        this.name = name;
    }

    public String getName() {
        return name;
    }

    public boolean isExecutable() {
        return owningClass != null;
    }

    public Plugin getOwningPlugin() {
        return owningPlugin;
    }

    public Object getTargetInstance() {
        return targetInstance;
    }

    public Class<?> getOwningClass() {
        return owningClass;
    }

    public Collection<CommandNode> getCanonicalChildren() {
        return Collections.unmodifiableCollection(canonicalChildren.values());
    }

    public CommandNode getOrCreateChild(String segment) {
        CommandNode child = canonicalChildren.get(segment);
        if (child == null) {
            child = new CommandNode(segment);
            canonicalChildren.put(segment, child);
        }
        return child;
    }

    public void bind(Plugin plugin, Object instance, Class<?> clazz) {
        this.owningPlugin = plugin;
        this.targetInstance = instance;
        this.owningClass = clazz;
    }

    public void clear() {
        this.owningPlugin = null;
        this.targetInstance = null;
        this.owningClass = null;
    }

    public void removeChild(String name) {
        canonicalChildren.remove(name);
    }
}
