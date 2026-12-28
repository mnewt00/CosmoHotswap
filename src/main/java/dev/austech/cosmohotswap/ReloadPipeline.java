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

import dev.austech.cosmohotswap.reload.*;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Main-thread execution pipeline for a debounced batch of hot-reloaded classes.
 *
 * <p>Executes in deterministic dependency order:
 * <ol>
 *   <li>Atlas {@code Module}s (reloading a module refreshes its owned listeners/commands atomically)</li>
 *   <li>Bukkit {@code Listener}s (module-aware, preserving runtime state)</li>
 *   <li>Cosmo {@code @Command} classes (preserving stateful command instances and module ownership)</li>
 *   <li>Bukkit {@code CommandExecutor} / {@code TabCompleter} classes</li>
 *   <li>Cosmo {@code Menu} / {@code MenuButton} live refreshes</li>
 *   <li>Staff and console notifications</li>
 * </ol>
 * </p>
 */
public final class ReloadPipeline {

    private ReloadPipeline() {
    }

    public static List<ReloadOutcome> executeBatch(
            ClassLoader classLoader,
            Object ownerPlugin,
            Map<Class<?>, ReloadKind> batch,
            Set<Class<?>> hotCreatedClasses,
            HotswapConfig config
    ) {
        ReloadContext context = new ReloadContext(classLoader, ownerPlugin, batch, hotCreatedClasses, config);

        // 1. Atlas Modules first (also initializes the module ownership bridge for steps 2 & 3)
        AtlasModuleReloader moduleReloader = AtlasModuleReloader.tryCreate(classLoader);
        context.setModuleReloader(moduleReloader);
        if (moduleReloader != null) {
            moduleReloader.processBatch(context);
        }

        // 2. Bukkit Listeners
        ListenerReloader.processBatch(context);

        // 3. Cosmo @Command handlers
        CosmoCommandReloader.processBatch(context);

        // 4. Standard Bukkit CommandExecutor / TabCompleter
        BukkitCommandReloader.processBatch(context);

        // 5. Live-refresh open Cosmo Menus / MenuButtons
        CosmoMenuReloader.processBatch(context);

        // 6. Reload owning enabled Atlas Module for unhandled child classes (e.g. ModModeItems, managers, helpers)
        if (moduleReloader != null) {
            moduleReloader.processOwningModulesForUnhandledClasses(context);
        }

        // 7. Record plain hot-swapped classes (not matched by any specialized reloader)
        for (Map.Entry<Class<?>, ReloadKind> entry : batch.entrySet()) {
            Class<?> clazz = entry.getKey();
            if (!context.isSpecialized(clazz)) {
                context.recordOutcome(new ReloadOutcome(
                        clazz,
                        entry.getValue(),
                        ReloadOutcome.Category.HOTSWAP,
                        "hot-swapped"
                ));
            }
        }

        // 7. Log & notify online staff
        ReloadNotifier.notifyBatch(context);

        return context.getOutcomes();
    }
}
