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

import dev.austech.cosmohotswap.HotswapConfig;
import dev.austech.cosmohotswap.ReloadKind;
import dev.austech.cosmohotswap.ReloadOutcome;

import java.util.*;

/**
 * Shared state for a single main-thread hot-reload batch.
 */
public final class ReloadContext {

    private final ClassLoader classLoader;
    private final Object ownerPlugin;
    private final Map<Class<?>, ReloadKind> batch;
    private final Set<Class<?>> hotCreatedClasses;
    private final HotswapConfig config;

    private final Set<Class<?>> handledByModuleReload = new LinkedHashSet<Class<?>>();
    private final Set<Class<?>> specializedClasses = new LinkedHashSet<Class<?>>();
    private final List<ReloadOutcome> outcomes = new ArrayList<ReloadOutcome>();

    private AtlasModuleReloader moduleReloader;

    public ReloadContext(
            ClassLoader classLoader,
            Object ownerPlugin,
            Map<Class<?>, ReloadKind> batch,
            Set<Class<?>> hotCreatedClasses,
            HotswapConfig config
    ) {
        this.classLoader = classLoader;
        this.ownerPlugin = ownerPlugin;
        this.batch = Collections.unmodifiableMap(new LinkedHashMap<Class<?>, ReloadKind>(batch));
        this.hotCreatedClasses = hotCreatedClasses != null
                ? Collections.unmodifiableSet(new LinkedHashSet<Class<?>>(hotCreatedClasses))
                : Collections.<Class<?>>emptySet();
        this.config = config;
    }

    public ClassLoader getClassLoader() {
        return classLoader;
    }

    public Object getOwnerPlugin() {
        return ownerPlugin;
    }

    public Map<Class<?>, ReloadKind> getBatch() {
        return batch;
    }

    public Set<Class<?>> getHotCreatedClasses() {
        return hotCreatedClasses;
    }

    public HotswapConfig getConfig() {
        return config;
    }

    public AtlasModuleReloader getModuleReloader() {
        return moduleReloader;
    }

    public void setModuleReloader(AtlasModuleReloader moduleReloader) {
        this.moduleReloader = moduleReloader;
    }

    public void markHandledByModuleReload(Class<?> clazz) {
        if (clazz != null) {
            handledByModuleReload.add(clazz);
            specializedClasses.add(clazz);
        }
    }

    public boolean isHandledByModuleReload(Class<?> clazz) {
        return handledByModuleReload.contains(clazz);
    }

    public void markSpecialized(Class<?> clazz) {
        if (clazz != null) {
            specializedClasses.add(clazz);
        }
    }

    public boolean isSpecialized(Class<?> clazz) {
        return specializedClasses.contains(clazz);
    }

    public void recordOutcome(ReloadOutcome outcome) {
        if (outcome != null) {
            outcomes.add(outcome);
            if (outcome.getTargetClass() != null && outcome.getCategory() != ReloadOutcome.Category.HOTSWAP) {
                specializedClasses.add(outcome.getTargetClass());
            }
        }
    }

    public List<ReloadOutcome> getOutcomes() {
        return Collections.unmodifiableList(outcomes);
    }
}
