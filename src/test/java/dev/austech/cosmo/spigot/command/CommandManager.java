package dev.austech.cosmo.spigot.command;

import org.bukkit.plugin.Plugin;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

/**
 * Test double matching Cosmo Spigot's {@code CommandManager} public API.
 */
public final class CommandManager {

    private final CommandNode root = new CommandNode("");
    public final List<String> events = new ArrayList<String>();

    public CommandNode getRootNode() {
        return root;
    }

    public void register(Plugin plugin, Object commandInstance) {
        events.add("registerInstance:" + commandInstance.getClass().getSimpleName() + "@" + System.identityHashCode(commandInstance));
        bindMethods(plugin, commandInstance.getClass(), commandInstance);
    }

    public void register(Plugin plugin, Class<?> commandClass) {
        events.add("registerClass:" + commandClass.getSimpleName());
        Object instance = null;
        for (Method m : commandClass.getDeclaredMethods()) {
            if (m.isAnnotationPresent(Command.class) && !Modifier.isStatic(m.getModifiers())) {
                try {
                    Constructor<?> ctor = commandClass.getDeclaredConstructor();
                    ctor.setAccessible(true);
                    instance = ctor.newInstance();
                } catch (Exception e) {
                    throw new IllegalArgumentException("No-arg constructor required for " + commandClass.getName(), e);
                }
                break;
            }
        }
        bindMethods(plugin, commandClass, instance);
    }

    public void unregister(Plugin plugin, Class<?> commandClass) {
        events.add("unregisterClass:" + commandClass.getSimpleName());
        prune(root, plugin, null, commandClass);
    }

    public void unregister(Plugin plugin, Object commandInstance) {
        events.add("unregisterInstance:" + commandInstance.getClass().getSimpleName() + "@" + System.identityHashCode(commandInstance));
        prune(root, plugin, commandInstance, commandInstance.getClass());
    }

    private void bindMethods(Plugin plugin, Class<?> clazz, Object instance) {
        for (Method m : clazz.getDeclaredMethods()) {
            Command ann = m.getAnnotation(Command.class);
            if (ann == null || ann.names().length == 0) {
                continue;
            }
            Object target = Modifier.isStatic(m.getModifiers()) ? null : instance;
            CommandNode node = root.getOrCreateChild(ann.names()[0]);
            node.bind(plugin, target, clazz);
        }
    }

    private void prune(CommandNode parent, Plugin plugin, Object targetInstance, Class<?> clazz) {
        for (CommandNode child : new ArrayList<CommandNode>(parent.getCanonicalChildren())) {
            prune(child, plugin, targetInstance, clazz);
            boolean match = plugin.equals(child.getOwningPlugin())
                    && (targetInstance != null
                    ? (child.getTargetInstance() == targetInstance
                    || (child.getTargetInstance() == null && clazz.equals(child.getOwningClass())))
                    : clazz.equals(child.getOwningClass()));
            if (match) {
                child.clear();
            }
            if (!child.isExecutable() && child.getCanonicalChildren().isEmpty()) {
                parent.removeChild(child.getName());
            }
        }
    }
}
