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

import java.lang.reflect.Method;
import java.util.IdentityHashMap;
import java.util.Map;

/**
 * Hot-reloader for standard Bukkit {@code PluginCommand} {@code CommandExecutor} and
 * {@code TabCompleter} implementations.
 *
 * <p>Uses superclass-walking reflection to locate {@code commandMap} and {@code knownCommands}
 * across Spigot, CraftBukkit, Paper, and PandaSpigot.</p>
 */
public final class BukkitCommandReloader {

    private BukkitCommandReloader() {
    }

    @SuppressWarnings("unchecked")
    public static void processBatch(ReloadContext context) {
        ClassLoader cl = context.getClassLoader();
        Class<?> executorClass;
        Class<?> tabCompleterClass;
        Class<?> pluginCommandClass;
        Class<?> bukkitClass;
        try {
            executorClass = Class.forName("org.bukkit.command.CommandExecutor", false, cl);
            tabCompleterClass = Class.forName("org.bukkit.command.TabCompleter", false, cl);
            pluginCommandClass = Class.forName("org.bukkit.command.PluginCommand", false, cl);
            bukkitClass = Class.forName("org.bukkit.Bukkit", false, cl);
        } catch (ClassNotFoundException ignored) {
            return;
        }

        // Fast check: does any class in the batch implement CommandExecutor or TabCompleter?
        boolean anyRelevant = false;
        for (Class<?> clazz : context.getBatch().keySet()) {
            if (executorClass.isAssignableFrom(clazz) || tabCompleterClass.isAssignableFrom(clazz)) {
                anyRelevant = true;
                break;
            }
        }
        if (!anyRelevant) {
            return;
        }

        try {
            Map<String, Object> knownCommands = resolveKnownCommands(bukkitClass);
            if (knownCommands == null || knownCommands.isEmpty()) {
                return;
            }

            Method getExecutor = pluginCommandClass.getMethod("getExecutor");
            Method getTabCompleter = pluginCommandClass.getMethod("getTabCompleter");
            Method setTabCompleter = pluginCommandClass.getMethod("setTabCompleter", tabCompleterClass);

            for (Map.Entry<Class<?>, ReloadKind> entry : context.getBatch().entrySet()) {
                Class<?> clazz = entry.getKey();
                ReloadKind kind = entry.getValue();
                if (!executorClass.isAssignableFrom(clazz) && !tabCompleterClass.isAssignableFrom(clazz)) {
                    continue;
                }

                Map<Object, Boolean> matchedCommands = new IdentityHashMap<Object, Boolean>();
                for (Object cmd : knownCommands.values()) {
                    if (!pluginCommandClass.isInstance(cmd)) {
                        continue;
                    }
                    Object exec = getExecutor.invoke(cmd);
                    Object tab = getTabCompleter.invoke(cmd);
                    if ((exec != null && exec.getClass() == clazz) || (tab != null && tab.getClass() == clazz)) {
                        matchedCommands.put(cmd, Boolean.TRUE);
                    }
                }

                if (matchedCommands.isEmpty()) {
                    continue;
                }

                for (Object cmd : matchedCommands.keySet()) {
                    Object exec = getExecutor.invoke(cmd);
                    Object tab = getTabCompleter.invoke(cmd);
                    if (exec != null && exec.getClass() == clazz) {
                        boolean isTabCompleter = tabCompleterClass.isInstance(exec);
                        if (isTabCompleter && tab == null) {
                            setTabCompleter.invoke(cmd, exec);
                        } else if (!isTabCompleter && tab == exec) {
                            setTabCompleter.invoke(cmd, new Object[]{null});
                        }
                    }
                }

                context.recordOutcome(new ReloadOutcome(
                        clazz,
                        kind,
                        ReloadOutcome.Category.BUKKIT_COMMAND,
                        "reloaded Bukkit command (" + matchedCommands.size() + " binding"
                                + (matchedCommands.size() == 1 ? "" : "s") + ")"
                ));
            }
        } catch (Throwable t) {
            HotswapLog.warning("Failed to inspect Bukkit CommandMap during hot-reload", t);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> resolveKnownCommands(Class<?> bukkitClass) throws Exception {
        Object server = bukkitClass.getMethod("getServer").invoke(null);
        Object commandMap = null;

        if (server != null) {
            commandMap = PluginClassLoaderSupport.readFieldValue(server, "commandMap");
        }
        if (commandMap == null) {
            Object pluginManager = bukkitClass.getMethod("getPluginManager").invoke(null);
            if (pluginManager != null) {
                commandMap = PluginClassLoaderSupport.readFieldValue(pluginManager, "commandMap");
            }
        }
        if (commandMap == null) {
            return null;
        }
        Object known = PluginClassLoaderSupport.readFieldValue(commandMap, "knownCommands");
        return known instanceof Map ? (Map<String, Object>) known : null;
    }
}
