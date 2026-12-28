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
import java.util.*;

/**
 * Live-refreshes open Cosmo {@code MenuSession}s when a {@code Menu} or {@code MenuButton}
 * class (or an inner class of a {@code Menu}) is hot-swapped.
 */
public final class CosmoMenuReloader {

    private static final String MENU_MANAGER_CLASS = "dev.austech.cosmo.spigot.menu.MenuManager";
    private static final String MENU_CLASS = "dev.austech.cosmo.spigot.menu.Menu";
    private static final String MENU_BUTTON_CLASS = "dev.austech.cosmo.spigot.menu.button.MenuButton";

    private CosmoMenuReloader() {
    }

    @SuppressWarnings("unchecked")
    public static void processBatch(ReloadContext context) {
        if (!context.getConfig().isRefreshMenus()) {
            return;
        }

        ClassLoader cl = context.getClassLoader();
        Object menuManager = PluginClassLoaderSupport.loadBukkitService(cl, MENU_MANAGER_CLASS);
        if (menuManager == null) {
            return;
        }

        Class<?> menuBaseClass;
        Class<?> menuButtonClass;
        try {
            menuBaseClass = Class.forName(MENU_CLASS, false, cl);
            menuButtonClass = Class.forName(MENU_BUTTON_CLASS, false, cl);
        } catch (ClassNotFoundException ignored) {
            return;
        }

        Map<Class<?>, ReloadKind> menuClassesToRefresh = new IdentityHashMap<Class<?>, ReloadKind>();
        Map<Class<?>, ReloadKind> buttonClassesToRefresh = new IdentityHashMap<Class<?>, ReloadKind>();

        for (Map.Entry<Class<?>, ReloadKind> entry : context.getBatch().entrySet()) {
            Class<?> clazz = entry.getKey();
            ReloadKind kind = entry.getValue();

            if (menuBaseClass.isAssignableFrom(clazz) && clazz != menuBaseClass) {
                menuClassesToRefresh.put(clazz, kind);
            } else if (menuButtonClass.isAssignableFrom(clazz) && clazz != menuButtonClass) {
                buttonClassesToRefresh.put(clazz, kind);
            } else {
                // If an anonymous/inner class of a Menu was edited, refresh its enclosing Menu
                Class<?> enclosing = clazz.getEnclosingClass();
                while (enclosing != null) {
                    if (menuBaseClass.isAssignableFrom(enclosing) && enclosing != menuBaseClass) {
                        menuClassesToRefresh.putIfAbsent(enclosing, kind);
                        context.markSpecialized(clazz);
                        break;
                    }
                    enclosing = enclosing.getEnclosingClass();
                }
            }
        }

        if (menuClassesToRefresh.isEmpty() && buttonClassesToRefresh.isEmpty()) {
            return;
        }

        List<Object> activeSessions = snapshotActiveSessions(menuManager);

        try {
            Method refreshAll = menuManager.getClass().getMethod("refreshAll", Class.class);

            for (Map.Entry<Class<?>, ReloadKind> entry : menuClassesToRefresh.entrySet()) {
                Class<?> menuClass = entry.getKey();
                int matchingSessions = countSessionsForMenu(activeSessions, menuClass);
                if (matchingSessions > 0) {
                    refreshAll.invoke(menuManager, menuClass);
                }
                if (context.getBatch().containsKey(menuClass) || matchingSessions > 0) {
                    context.recordOutcome(new ReloadOutcome(
                            menuClass,
                            entry.getValue(),
                            ReloadOutcome.Category.COSMO_MENU,
                            matchingSessions > 0
                                    ? "refreshed " + matchingSessions + " open menu" + (matchingSessions == 1 ? "" : "s")
                                    : "updated menu"
                    ));
                }
            }

            for (Map.Entry<Class<?>, ReloadKind> entry : buttonClassesToRefresh.entrySet()) {
                Class<?> buttonClass = entry.getKey();
                int refreshed = refreshSessionsContainingButton(activeSessions, buttonClass);
                context.recordOutcome(new ReloadOutcome(
                        buttonClass,
                        entry.getValue(),
                        ReloadOutcome.Category.COSMO_MENU,
                        refreshed > 0
                                ? "refreshed " + refreshed + " open menu" + (refreshed == 1 ? "" : "s") + " (button)"
                                : "updated menu button"
                ));
            }
        } catch (Throwable t) {
            HotswapLog.warning("Failed to refresh Cosmo menus during hot-reload", t);
        }
    }

    private static List<Object> snapshotActiveSessions(Object menuManager) {
        Object sessionsObj = PluginClassLoaderSupport.readFieldValue(menuManager, "sessions");
        if (sessionsObj instanceof Map) {
            return new ArrayList<Object>(((Map<?, ?>) sessionsObj).values());
        }
        return new ArrayList<Object>();
    }

    private static int countSessionsForMenu(List<Object> sessions, Class<?> menuClass) {
        int count = 0;
        for (Object session : sessions) {
            try {
                Object menu = session.getClass().getMethod("getMenu").invoke(session);
                if (menu != null && menuClass.isInstance(menu)) {
                    count++;
                }
            } catch (Throwable ignored) {
                // Ignore
            }
        }
        return count;
    }

    private static int refreshSessionsContainingButton(List<Object> sessions, Class<?> buttonClass) {
        int count = 0;
        for (Object session : sessions) {
            try {
                Object buttonsObj = session.getClass().getMethod("getRenderedButtons").invoke(session);
                if (!(buttonsObj instanceof Map)) {
                    continue;
                }
                Collection<?> buttons = ((Map<?, ?>) buttonsObj).values();
                boolean matched = false;
                for (Object button : buttons) {
                    if (button != null && buttonClass.isInstance(button)) {
                        matched = true;
                        break;
                    }
                }
                if (matched) {
                    session.getClass().getMethod("refresh").invoke(session);
                    count++;
                }
            } catch (Throwable ignored) {
                // Ignore
            }
        }
        return count;
    }
}
