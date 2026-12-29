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

import java.lang.reflect.Method;
import java.util.*;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

/**
 * Debounces, deduplicates, and batches class redefinition/creation events per {@link ClassLoader},
 * then dispatches each batch onto the Bukkit main server thread.
 */
public final class ReloadCoordinator {

    @FunctionalInterface
    public interface DelayScheduler {
        void schedule(Runnable task, int delayMs);
    }

    @FunctionalInterface
    public interface MainThreadDispatcher {
        void dispatch(ClassLoader classLoader, Object ownerPlugin, Runnable task);
    }

    private static final ReloadCoordinator INSTANCE = new ReloadCoordinator();

    private final HotswapConfig config;
    private final DelayScheduler defaultDelayScheduler;
    private final MainThreadDispatcher mainThreadDispatcher;

    private final Object lock = new Object();
    private final Map<ClassLoader, PendingBatch> pendingBatches = new WeakHashMap<ClassLoader, PendingBatch>();
    private final Map<ClassLoader, Set<Class<?>>> hotCreatedClasses = new WeakHashMap<ClassLoader, Set<Class<?>>>();
    private final Map<Class<?>, Long> lastRedefinedAtMillis = new WeakHashMap<Class<?>, Long>();

    private volatile ScheduledExecutorService fallbackExecutor;

    private ReloadCoordinator() {
        this.config = new HotswapConfig();
        this.defaultDelayScheduler = this::scheduleWithFallbackExecutor;
        this.mainThreadDispatcher = ReloadCoordinator::dispatchToBukkitMainThread;
    }

    ReloadCoordinator(
            HotswapConfig config,
            DelayScheduler delayScheduler,
            MainThreadDispatcher mainThreadDispatcher
    ) {
        this.config = config;
        this.defaultDelayScheduler = delayScheduler != null ? delayScheduler : this::scheduleWithFallbackExecutor;
        this.mainThreadDispatcher = mainThreadDispatcher != null
                ? mainThreadDispatcher
                : ReloadCoordinator::dispatchToBukkitMainThread;
    }

    public static ReloadCoordinator getInstance() {
        return INSTANCE;
    }

    public HotswapConfig getConfig() {
        return config;
    }

    public void enqueueRedefined(ClassLoader classLoader, Class<?> clazz) {
        markRedefinedNow(clazz);
        enqueue(classLoader, clazz, ReloadKind.REDEFINED, defaultDelayScheduler);
    }

    public void enqueueRedefined(ClassLoader classLoader, Class<?> clazz, DelayScheduler scheduler) {
        markRedefinedNow(clazz);
        enqueue(classLoader, clazz, ReloadKind.REDEFINED, scheduler != null ? scheduler : defaultDelayScheduler);
    }

    public boolean wasRecentlyRedefined(Class<?> clazz, long windowMs) {
        if (clazz == null) {
            return false;
        }
        synchronized (lock) {
            Long ts = lastRedefinedAtMillis.get(clazz);
            return ts != null && (System.currentTimeMillis() - ts.longValue()) <= windowMs;
        }
    }

    private void markRedefinedNow(Class<?> clazz) {
        if (clazz == null) {
            return;
        }
        synchronized (lock) {
            lastRedefinedAtMillis.put(clazz, Long.valueOf(System.currentTimeMillis()));
        }
    }

    public void enqueueCreated(ClassLoader classLoader, Class<?> clazz) {
        enqueue(classLoader, clazz, ReloadKind.CREATED, defaultDelayScheduler);
    }

    public void enqueueCreated(ClassLoader classLoader, Class<?> clazz, DelayScheduler scheduler) {
        enqueue(classLoader, clazz, ReloadKind.CREATED, scheduler != null ? scheduler : defaultDelayScheduler);
    }

    /**
     * Returns all classes dynamically created (e.g. via {@code extraClasspath}) for {@code classLoader}.
     */
    public Set<Class<?>> getHotCreatedClasses(ClassLoader classLoader) {
        synchronized (lock) {
            Set<Class<?>> tracked = hotCreatedClasses.get(classLoader);
            if (tracked == null || tracked.isEmpty()) {
                return Collections.emptySet();
            }
            return Collections.unmodifiableSet(new LinkedHashSet<Class<?>>(tracked));
        }
    }

    private void enqueue(ClassLoader classLoader, Class<?> clazz, ReloadKind kind, DelayScheduler scheduler) {
        if (classLoader == null || clazz == null) {
            return;
        }
        if (clazz.isSynthetic()) {
            return;
        }

        final long scheduledGeneration;
        synchronized (lock) {
            if (kind == ReloadKind.CREATED) {
                Set<Class<?>> created = hotCreatedClasses.get(classLoader);
                if (created == null) {
                    created = new LinkedHashSet<Class<?>>();
                    hotCreatedClasses.put(classLoader, created);
                }
                created.add(clazz);
            }

            PendingBatch batch = pendingBatches.get(classLoader);
            if (batch == null) {
                batch = new PendingBatch();
                pendingBatches.put(classLoader, batch);
            }
            // Preserve CREATED if the class was just created and immediately redefined in the same burst
            ReloadKind existing = batch.classes.get(clazz);
            if (existing == null || existing == ReloadKind.REDEFINED) {
                batch.classes.put(clazz, existing == ReloadKind.CREATED ? ReloadKind.CREATED : kind);
            }
            batch.generation++;
            scheduledGeneration = batch.generation;
        }

        int delay = config.getDelayMs();
        scheduler.schedule(() -> flushIfCurrent(classLoader, scheduledGeneration), delay);
    }

    private void flushIfCurrent(ClassLoader classLoader, long expectedGeneration) {
        final Map<Class<?>, ReloadKind> snapshot;
        final Set<Class<?>> createdSnapshot;

        synchronized (lock) {
            PendingBatch batch = pendingBatches.get(classLoader);
            if (batch == null || batch.generation != expectedGeneration) {
                return;
            }
            pendingBatches.remove(classLoader);
            snapshot = new LinkedHashMap<Class<?>, ReloadKind>(batch.classes);
            Set<Class<?>> created = hotCreatedClasses.get(classLoader);
            createdSnapshot = created != null
                    ? new LinkedHashSet<Class<?>>(created)
                    : Collections.<Class<?>>emptySet();
        }

        if (snapshot.isEmpty()) {
            return;
        }

        Class<?> sampleClass = snapshot.keySet().iterator().next();
        Object ownerPlugin = PluginClassLoaderSupport.resolveOwningPlugin(classLoader, sampleClass);
        if (ownerPlugin == null) {
            HotswapLog.debug("Skipping hot-reload batch: owning Bukkit Plugin not resolved for " + classLoader);
            return;
        }
        if (!PluginClassLoaderSupport.isPluginEnabled(ownerPlugin)) {
            HotswapLog.debug("Skipping hot-reload batch: owning plugin '"
                    + PluginClassLoaderSupport.getPluginName(ownerPlugin) + "' is not enabled.");
            return;
        }

        mainThreadDispatcher.dispatch(classLoader, ownerPlugin, () -> {
            if (!PluginClassLoaderSupport.isPluginEnabled(ownerPlugin)) {
                return;
            }
            try {
                ReloadPipeline.executeBatch(classLoader, ownerPlugin, snapshot, createdSnapshot, config);
            } catch (Throwable t) {
                HotswapLog.warning("Unhandled error during hot-reload batch for plugin "
                        + PluginClassLoaderSupport.getPluginName(ownerPlugin), t);
            }
        });
    }

    void scheduleFallback(Runnable task, int delayMs) {
        scheduleWithFallbackExecutor(task, delayMs);
    }

    private void scheduleWithFallbackExecutor(Runnable task, int delayMs) {
        ScheduledExecutorService executor = getOrCreateFallbackExecutor();
        if (delayMs <= 0) {
            executor.execute(task);
        } else {
            executor.schedule(task, delayMs, TimeUnit.MILLISECONDS);
        }
    }

    private ScheduledExecutorService getOrCreateFallbackExecutor() {
        ScheduledExecutorService exec = this.fallbackExecutor;
        if (exec != null) {
            return exec;
        }
        synchronized (this) {
            if (this.fallbackExecutor == null) {
                this.fallbackExecutor = Executors.newSingleThreadScheduledExecutor(new ThreadFactory() {
                    @Override
                    public Thread newThread(Runnable r) {
                        Thread t = new Thread(r, "CosmoHotswap-Scheduler");
                        t.setDaemon(true);
                        return t;
                    }
                });
            }
            return this.fallbackExecutor;
        }
    }

    private static void dispatchToBukkitMainThread(ClassLoader cl, Object ownerPlugin, Runnable task) {
        try {
            Class<?> bukkitClass = Class.forName("org.bukkit.Bukkit", false, cl);
            Object server = bukkitClass.getMethod("getServer").invoke(null);
            if (server == null) {
                return;
            }
            Object bukkitScheduler = bukkitClass.getMethod("getScheduler").invoke(null);
            if (bukkitScheduler == null) {
                return;
            }
            Class<?> pluginInterface = Class.forName("org.bukkit.plugin.Plugin", false, cl);
            Method runTask = bukkitScheduler.getClass().getMethod("runTask", pluginInterface, Runnable.class);
            runTask.invoke(bukkitScheduler, ownerPlugin, task);
        } catch (Throwable t) {
            HotswapLog.warning("Failed to schedule main-thread hot-reload task", t);
        }
    }

    private static final class PendingBatch {
        final Map<Class<?>, ReloadKind> classes = new LinkedHashMap<Class<?>, ReloadKind>();
        long generation;
    }
}
