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

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Runtime configuration for CosmoHotswap.
 *
 * <p>Values may be supplied via JVM system properties ({@code -Dcosmohotswap.<key>=<value>})
 * or via {@code -javaagent:CosmoHotswap.jar=key=value,key2=value2} arguments.</p>
 */
public final class HotswapConfig {

    private static final String PROP_PREFIX = "cosmohotswap.";

    private volatile int delayMs = 100;
    private volatile boolean notifyStaff = true;
    private volatile String notifyPermission = "cosmohotswap.notify";
    private volatile boolean notifyPlainClasses = true;
    private volatile boolean reloadModules = true;
    private volatile boolean reloadOwningModule = true;
    private volatile boolean reinstantiateModules = true;
    private volatile boolean refreshMenus = true;
    private volatile boolean autoRegisterNewListeners = true;
    private volatile boolean watchEnabled = true;
    private volatile int watchPollMs = 400;
    private volatile List<String> watchDirs = Collections.emptyList();

    public HotswapConfig() {
        applySystemProperties();
    }

    public void applySystemProperties() {
        delayMs = parseInt(System.getProperty(PROP_PREFIX + "delayMs"), delayMs, 0, 10_000);
        notifyStaff = parseBoolean(System.getProperty(PROP_PREFIX + "notifyStaff"), notifyStaff);
        String perm = System.getProperty(PROP_PREFIX + "notifyPermission");
        if (perm != null && !perm.trim().isEmpty()) {
            notifyPermission = perm.trim();
        }
        notifyPlainClasses = parseBoolean(System.getProperty(PROP_PREFIX + "notifyPlainClasses"), notifyPlainClasses);
        reloadModules = parseBoolean(System.getProperty(PROP_PREFIX + "reloadModules"), reloadModules);
        reloadOwningModule = parseBoolean(System.getProperty(PROP_PREFIX + "reloadOwningModule"), reloadOwningModule);
        reinstantiateModules = parseBoolean(System.getProperty(PROP_PREFIX + "reinstantiateModules"), reinstantiateModules);
        refreshMenus = parseBoolean(System.getProperty(PROP_PREFIX + "refreshMenus"), refreshMenus);
        autoRegisterNewListeners = parseBoolean(
                System.getProperty(PROP_PREFIX + "autoRegisterNewListeners"),
                autoRegisterNewListeners
        );
        watchEnabled = parseBoolean(System.getProperty(PROP_PREFIX + "watchEnabled"), watchEnabled);
        watchPollMs = parseInt(System.getProperty(PROP_PREFIX + "watchPollMs"), watchPollMs, 100, 5_000);
        String dirs = System.getProperty(PROP_PREFIX + "watchDirs");
        if (dirs != null && !dirs.trim().isEmpty()) {
            watchDirs = parsePathList(dirs);
        }
    }

    public void applyAgentArgs(String agentArgs) {
        if (agentArgs == null || agentArgs.trim().isEmpty()) {
            return;
        }
        Map<String, String> parsed = parseArgs(agentArgs);
        if (parsed.containsKey("delayMs")) {
            delayMs = parseInt(parsed.get("delayMs"), delayMs, 0, 10_000);
        }
        if (parsed.containsKey("notifyStaff")) {
            notifyStaff = parseBoolean(parsed.get("notifyStaff"), notifyStaff);
        }
        if (parsed.containsKey("notifyPermission")) {
            String perm = parsed.get("notifyPermission");
            if (perm != null && !perm.trim().isEmpty()) {
                notifyPermission = perm.trim();
            }
        }
        if (parsed.containsKey("notifyPlainClasses")) {
            notifyPlainClasses = parseBoolean(parsed.get("notifyPlainClasses"), notifyPlainClasses);
        }
        if (parsed.containsKey("reloadModules")) {
            reloadModules = parseBoolean(parsed.get("reloadModules"), reloadModules);
        }
        if (parsed.containsKey("reloadOwningModule")) {
            reloadOwningModule = parseBoolean(parsed.get("reloadOwningModule"), reloadOwningModule);
        }
        if (parsed.containsKey("reinstantiateModules")) {
            reinstantiateModules = parseBoolean(parsed.get("reinstantiateModules"), reinstantiateModules);
        }
        if (parsed.containsKey("refreshMenus")) {
            refreshMenus = parseBoolean(parsed.get("refreshMenus"), refreshMenus);
        }
        if (parsed.containsKey("autoRegisterNewListeners")) {
            autoRegisterNewListeners = parseBoolean(parsed.get("autoRegisterNewListeners"), autoRegisterNewListeners);
        }
        if (parsed.containsKey("watchEnabled")) {
            watchEnabled = parseBoolean(parsed.get("watchEnabled"), watchEnabled);
        }
        if (parsed.containsKey("watchPollMs")) {
            watchPollMs = parseInt(parsed.get("watchPollMs"), watchPollMs, 100, 5_000);
        }
        if (parsed.containsKey("watchDirs")) {
            watchDirs = parsePathList(parsed.get("watchDirs"));
        }
    }

    public int getDelayMs() {
        return delayMs;
    }

    public void setDelayMs(int delayMs) {
        this.delayMs = Math.max(0, delayMs);
    }

    public boolean isNotifyStaff() {
        return notifyStaff;
    }

    public void setNotifyStaff(boolean notifyStaff) {
        this.notifyStaff = notifyStaff;
    }

    public String getNotifyPermission() {
        return notifyPermission;
    }

    public void setNotifyPermission(String notifyPermission) {
        if (notifyPermission != null && !notifyPermission.trim().isEmpty()) {
            this.notifyPermission = notifyPermission.trim();
        }
    }

    public boolean isNotifyPlainClasses() {
        return notifyPlainClasses;
    }

    public void setNotifyPlainClasses(boolean notifyPlainClasses) {
        this.notifyPlainClasses = notifyPlainClasses;
    }

    public boolean isReloadModules() {
        return reloadModules;
    }

    public void setReloadModules(boolean reloadModules) {
        this.reloadModules = reloadModules;
    }

    public boolean isReloadOwningModule() {
        return reloadOwningModule;
    }

    public void setReloadOwningModule(boolean reloadOwningModule) {
        this.reloadOwningModule = reloadOwningModule;
    }

    public boolean isReinstantiateModules() {
        return reinstantiateModules;
    }

    public void setReinstantiateModules(boolean reinstantiateModules) {
        this.reinstantiateModules = reinstantiateModules;
    }

    public boolean isRefreshMenus() {
        return refreshMenus;
    }

    public void setRefreshMenus(boolean refreshMenus) {
        this.refreshMenus = refreshMenus;
    }

    public boolean isAutoRegisterNewListeners() {
        return autoRegisterNewListeners;
    }

    public void setAutoRegisterNewListeners(boolean autoRegisterNewListeners) {
        this.autoRegisterNewListeners = autoRegisterNewListeners;
    }

    public boolean isWatchEnabled() {
        return watchEnabled;
    }

    public void setWatchEnabled(boolean watchEnabled) {
        this.watchEnabled = watchEnabled;
    }

    public int getWatchPollMs() {
        return watchPollMs;
    }

    public void setWatchPollMs(int watchPollMs) {
        this.watchPollMs = Math.max(100, Math.min(5_000, watchPollMs));
    }

    public List<String> getWatchDirs() {
        return watchDirs;
    }

    public void setWatchDirs(List<String> watchDirs) {
        this.watchDirs = watchDirs != null
                ? Collections.unmodifiableList(new ArrayList<String>(watchDirs))
                : Collections.<String>emptyList();
    }

    private static List<String> parsePathList(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return Collections.emptyList();
        }
        List<String> result = new ArrayList<String>();
        for (String part : raw.split("[;,]")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                result.add(trimmed);
            }
        }
        return Collections.unmodifiableList(result);
    }

    private static Map<String, String> parseArgs(String agentArgs) {
        Map<String, String> result = new LinkedHashMap<String, String>();
        for (String pair : agentArgs.split(",")) {
            int eq = pair.indexOf('=');
            if (eq <= 0 || eq >= pair.length() - 1) {
                continue;
            }
            result.put(pair.substring(0, eq).trim(), pair.substring(eq + 1).trim());
        }
        return Collections.unmodifiableMap(result);
    }

    private static int parseInt(String raw, int fallback, int min, int max) {
        if (raw == null || raw.trim().isEmpty()) {
            return fallback;
        }
        try {
            int parsed = Integer.parseInt(raw.trim());
            return Math.max(min, Math.min(max, parsed));
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static boolean parseBoolean(String raw, boolean fallback) {
        if (raw == null || raw.trim().isEmpty()) {
            return fallback;
        }
        String normalized = raw.trim().toLowerCase();
        if ("true".equals(normalized) || "1".equals(normalized) || "yes".equals(normalized)) {
            return true;
        }
        if ("false".equals(normalized) || "0".equals(normalized) || "no".equals(normalized)) {
            return false;
        }
        return fallback;
    }
}
