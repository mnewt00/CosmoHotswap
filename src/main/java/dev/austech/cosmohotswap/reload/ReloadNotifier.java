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

import dev.austech.cosmohotswap.*;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * Logs batch outcomes and notifies online staff players with the configured permission
 * (similar to HQRebel's {@code StaffMessageClassReloadListener}).
 */
public final class ReloadNotifier {

    private ReloadNotifier() {
    }

    public static void notifyBatch(ReloadContext context) {
        List<ReloadOutcome> outcomes = context.getOutcomes();
        if (outcomes.isEmpty()) {
            return;
        }

        HotswapConfig config = context.getConfig();
        List<String> staffMessages = new ArrayList<String>();

        for (ReloadOutcome outcome : outcomes) {
            String className = PluginClassLoaderSupport.displayClassName(outcome.getTargetClass());
            if (outcome.getCategory() == ReloadOutcome.Category.ERROR) {
                HotswapLog.warning(className + ": " + outcome.getDetail());
                if (config.isNotifyStaff()) {
                    staffMessages.add("\u00a77[CosmoHS] \u00a7cFailed \u00a7e" + className
                            + " \u00a77(" + outcome.getDetail() + ")");
                }
            } else if (outcome.getCategory() == ReloadOutcome.Category.HOTSWAP) {
                HotswapLog.info("Hot-swapped " + className);
                if (config.isNotifyStaff() && config.isNotifyPlainClasses()) {
                    String color = outcome.getKind() == ReloadKind.CREATED ? "\u00a7a" : "\u00a7f";
                    staffMessages.add("\u00a77[CosmoHS] " + color + className);
                }
            } else {
                HotswapLog.info(className + " -> " + outcome.getDetail());
                if (config.isNotifyStaff()) {
                    String color = outcome.getKind() == ReloadKind.CREATED ? "\u00a7a" : "\u00a76";
                    staffMessages.add("\u00a77[CosmoHS] " + color + className
                            + " \u00a77(" + outcome.getDetail() + ")");
                }
            }
        }

        if (!staffMessages.isEmpty()) {
            broadcastToStaff(context.getClassLoader(), config.getNotifyPermission(), staffMessages);
        }
    }

    private static void broadcastToStaff(ClassLoader cl, String permission, List<String> messages) {
        try {
            Class<?> bukkitClass = Class.forName("org.bukkit.Bukkit", false, cl);
            Object onlineObj = bukkitClass.getMethod("getOnlinePlayers").invoke(null);
            if (onlineObj == null) {
                return;
            }

            Object[] players;
            if (onlineObj instanceof Collection) {
                players = ((Collection<?>) onlineObj).toArray();
            } else if (onlineObj instanceof Object[]) {
                players = (Object[]) onlineObj;
            } else {
                return;
            }

            for (Object player : players) {
                if (player == null) {
                    continue;
                }
                Method hasPermission = player.getClass().getMethod("hasPermission", String.class);
                if (!Boolean.TRUE.equals(hasPermission.invoke(player, permission))) {
                    continue;
                }
                Method sendMessage = player.getClass().getMethod("sendMessage", String.class);
                for (String msg : messages) {
                    sendMessage.invoke(player, msg);
                }
            }
        } catch (Throwable t) {
            HotswapLog.debug("Could not broadcast staff hot-reload notification: " + t.getMessage());
        }
    }
}
