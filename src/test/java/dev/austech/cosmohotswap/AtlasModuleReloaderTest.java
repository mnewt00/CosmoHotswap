package dev.austech.cosmohotswap;

import dev.austech.atlas.module.Module;
import dev.austech.atlas.module.ModuleInfo;
import dev.austech.atlas.module.ModuleManager;
import dev.austech.atlas.module.NoRegister;
import dev.austech.cosmo.spigot.command.CommandManager;
import dev.austech.cosmo.spigot.menu.MenuManager;
import dev.austech.cosmo.spigot.menu.MenuSession;
import dev.austech.cosmohotswap.fixtures.moddisabled.DisabledFixtureModule;
import dev.austech.cosmohotswap.fixtures.modenabled.EnabledFixtureModule;
import dev.austech.cosmohotswap.fixtures.modenabled.items.ChildHelperItem;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class AtlasModuleReloaderTest {

    @Test
    void reinstantiatesEnabledModuleRestoresDependentsWithoutPersistingAndDeduplicatesOwnedClasses() throws Exception {
        try (FakeBukkitEnvironment env = new FakeBukkitEnvironment()) {
            CommandManager cm = new CommandManager();
            ModuleManager mm = new ModuleManager(env.ownerPlugin, cm);
            env.registerService(CommandManager.class, cm);
            env.registerService(ModuleManager.class, mm);

            EnabledFixtureModule oldParent = new EnabledFixtureModule();
            DependentFixtureModule dependent = new DependentFixtureModule();
            mm.registerModule(oldParent, true);
            mm.registerModule(dependent, true);

            mm.lifecycleEvents.clear();
            mm.persistedChanges.clear();
            cm.events.clear();
            env.registeredEventCalls.clear();

            // Simulate editing the Module AND its Listener AND its Command in the same compile batch
            Map<Class<?>, ReloadKind> batch = new LinkedHashMap<Class<?>, ReloadKind>();
            batch.put(EnabledFixtureModule.class, ReloadKind.REDEFINED);
            batch.put(EnabledFixtureModule.EnabledModuleListener.class, ReloadKind.REDEFINED);
            batch.put(EnabledFixtureModule.EnabledModuleCommand.class, ReloadKind.REDEFINED);

            Set<Class<?>> hotCreated = Collections.<Class<?>>singleton(
                    EnabledFixtureModule.NewlyAddedModuleCommand.class
            );

            HotswapConfig config = new HotswapConfig();
            config.setNotifyStaff(false);

            List<ReloadOutcome> outcomes = ReloadPipeline.executeBatch(
                    env.pluginClassLoader, env.ownerPlugin, batch, hotCreated, config
            );

            // 1. A fresh EnabledFixtureModule instance replaced the old one and is enabled
            EnabledFixtureModule freshParent = mm.getModule(EnabledFixtureModule.class).orElse(null);
            assertNotNull(freshParent);
            assertNotSame(oldParent, freshParent);
            assertTrue(freshParent.isEnabled());
            assertFalse(oldParent.isEnabled());

            // 2. Dependent module was cleanly disabled before parent and re-enabled after parent
            assertTrue(dependent.isEnabled());
            assertEquals(1, dependent.disableCalls);
            assertEquals(2, dependent.enableCalls);

            // 3. Hot-reload NEVER mutated persisted modules.yml state
            assertTrue(mm.persistedChanges.isEmpty(), "Hot-reloading must not persist state changes");

            // 4. Owned Listener & Command in the same batch were NOT redundantly double-reloaded
            assertEquals(1, env.registeredEventCalls.size(), "Listener should only be registered once by module enable");
            assertSame(freshParent.listener, env.registeredEventCalls.get(0));
            assertEquals(1, outcomes.size(), "Only the Module outcome should be recorded when its owned classes were handled");
            assertEquals(ReloadOutcome.Category.MODULE, outcomes.get(0).getCategory());

            // 5. Previously hot-created command in this module's package survived the module reload
            assertTrue(cm.events.stream().anyMatch(e -> e.startsWith("registerInstance:NewlyAddedModuleCommand@")));
        }
    }

    @Test
    void updatesDisabledModuleWithoutEnablingIt() throws Exception {
        try (FakeBukkitEnvironment env = new FakeBukkitEnvironment()) {
            CommandManager cm = new CommandManager();
            ModuleManager mm = new ModuleManager(env.ownerPlugin, cm);
            env.registerService(CommandManager.class, cm);
            env.registerService(ModuleManager.class, mm);

            DisabledFixtureModule oldDisabled = new DisabledFixtureModule();
            mm.registerModule(oldDisabled, false);

            Map<Class<?>, ReloadKind> batch = Collections.<Class<?>, ReloadKind>singletonMap(
                    DisabledFixtureModule.class, ReloadKind.REDEFINED
            );
            HotswapConfig config = new HotswapConfig();
            config.setNotifyStaff(false);

            ReloadPipeline.executeBatch(
                    env.pluginClassLoader, env.ownerPlugin, batch, Collections.<Class<?>>emptySet(), config
            );

            DisabledFixtureModule fresh = mm.getModule(DisabledFixtureModule.class).orElse(null);
            assertNotNull(fresh);
            assertNotSame(oldDisabled, fresh);
            assertFalse(fresh.isEnabled(), "Disabled module must remain disabled after hotswap");
            assertTrue(mm.persistedChanges.isEmpty());
        }
    }

    @Test
    void fallsBackToInPlaceReloadWhenConfiguredOrNoNoArgConstructor() throws Exception {
        try (FakeBukkitEnvironment env = new FakeBukkitEnvironment()) {
            CommandManager cm = new CommandManager();
            ModuleManager mm = new ModuleManager(env.ownerPlugin, cm);
            env.registerService(CommandManager.class, cm);
            env.registerService(ModuleManager.class, mm);

            CustomCtorModule custom = new CustomCtorModule("dependency");
            mm.registerModule(custom, true);
            mm.lifecycleEvents.clear();

            Map<Class<?>, ReloadKind> batch = Collections.<Class<?>, ReloadKind>singletonMap(
                    CustomCtorModule.class, ReloadKind.REDEFINED
            );
            HotswapConfig config = new HotswapConfig();
            config.setNotifyStaff(false);

            List<ReloadOutcome> outcomes = ReloadPipeline.executeBatch(
                    env.pluginClassLoader, env.ownerPlugin, batch, Collections.<Class<?>>emptySet(), config
            );

            assertSame(custom, mm.getModule(CustomCtorModule.class).orElse(null));
            assertTrue(custom.isEnabled());
            assertEquals(1, custom.disableCalls);
            assertEquals(2, custom.enableCalls);
            assertTrue(mm.lifecycleEvents.contains("reloadInPlace:CustomCtor"));
            assertTrue(outcomes.get(0).getDetail().contains("in-place"));
        }
    }

    @Test
    void registersBrandNewModuleAndUnregistersNoRegisterModule() throws Exception {
        try (FakeBukkitEnvironment env = new FakeBukkitEnvironment()) {
            CommandManager cm = new CommandManager();
            ModuleManager mm = new ModuleManager(env.ownerPlugin, cm);
            env.registerService(CommandManager.class, cm);
            env.registerService(ModuleManager.class, mm);

            NoRegisterModule alreadyRegistered = new NoRegisterModule();
            mm.registerModule(alreadyRegistered, true);

            Map<Class<?>, ReloadKind> batch = new LinkedHashMap<Class<?>, ReloadKind>();
            batch.put(BrandNewModule.class, ReloadKind.CREATED);
            batch.put(NoRegisterModule.class, ReloadKind.REDEFINED);

            HotswapConfig config = new HotswapConfig();
            config.setNotifyStaff(false);

            ReloadPipeline.executeBatch(
                    env.pluginClassLoader, env.ownerPlugin, batch, Collections.<Class<?>>emptySet(), config
            );

            BrandNewModule registered = mm.getModule(BrandNewModule.class).orElse(null);
            assertNotNull(registered);
            assertTrue(registered.isEnabled());

            assertFalse(mm.getModule(NoRegisterModule.class).isPresent());
            assertFalse(alreadyRegistered.isEnabled());
        }
    }

    @Test
    void reloadsOwningEnabledModuleOnceWhenInternalChildClassesChange() throws Exception {
        try (FakeBukkitEnvironment env = new FakeBukkitEnvironment()) {
            CommandManager cm = new CommandManager();
            ModuleManager mm = new ModuleManager(env.ownerPlugin, cm);
            env.registerService(CommandManager.class, cm);
            env.registerService(ModuleManager.class, mm);

            EnabledFixtureModule oldMod = new EnabledFixtureModule();
            mm.registerModule(oldMod, true);
            mm.lifecycleEvents.clear();
            mm.persistedChanges.clear();

            // Simulate editing two ModModeItem-like classes in a subpackage of EnabledFixtureModule
            Map<Class<?>, ReloadKind> batch = new LinkedHashMap<Class<?>, ReloadKind>();
            batch.put(ChildHelperItem.class, ReloadKind.REDEFINED);
            batch.put(ChildHelperItem.SecondChildHelperItem.class, ReloadKind.REDEFINED);

            HotswapConfig config = new HotswapConfig();
            config.setNotifyStaff(false);

            List<ReloadOutcome> outcomes = ReloadPipeline.executeBatch(
                    env.pluginClassLoader, env.ownerPlugin, batch, Collections.<Class<?>>emptySet(), config
            );

            // Owning module was reloaded exactly once (fresh instance enabled, old disabled)
            EnabledFixtureModule freshMod = mm.getModule(EnabledFixtureModule.class).orElse(null);
            assertNotNull(freshMod);
            assertNotSame(oldMod, freshMod);
            assertTrue(freshMod.isEnabled());
            assertFalse(oldMod.isEnabled());
            assertEquals(1, freshMod.enableCalls);
            assertTrue(mm.persistedChanges.isEmpty());
            assertEquals(2, outcomes.size());
            assertEquals(ReloadOutcome.Category.MODULE, outcomes.get(0).getCategory());
            assertTrue(outcomes.get(0).getDetail().contains("reloaded owning module 'EnabledMod'"));
        }
    }

    @Test
    void menuEditInsideModuleRefreshesMenuWithoutReloadingOwningModule() throws Exception {
        try (FakeBukkitEnvironment env = new FakeBukkitEnvironment()) {
            CommandManager cm = new CommandManager();
            ModuleManager mm = new ModuleManager(env.ownerPlugin, cm);
            MenuManager menuManager = new MenuManager();
            env.registerService(CommandManager.class, cm);
            env.registerService(ModuleManager.class, mm);
            env.registerService(MenuManager.class, menuManager);

            EnabledFixtureModule mod = new EnabledFixtureModule();
            mm.registerModule(mod, true);

            ChildHelperItem.ModuleOwnedMenu openMenu = new ChildHelperItem.ModuleOwnedMenu();
            MenuSession session = new MenuSession(openMenu);
            menuManager.putSession(UUID.randomUUID(), session);

            Map<Class<?>, ReloadKind> batch = new LinkedHashMap<Class<?>, ReloadKind>();
            batch.put(ChildHelperItem.ModuleOwnedMenu.InnerHelper.class, ReloadKind.REDEFINED);

            HotswapConfig config = new HotswapConfig();
            config.setNotifyStaff(false);

            ReloadPipeline.executeBatch(
                    env.pluginClassLoader, env.ownerPlugin, batch, Collections.<Class<?>>emptySet(), config
            );

            // Menu refreshed live, while owning module stayed intact (same instance, not disabled)
            assertEquals(1, session.refreshCount);
            assertSame(mod, mm.getModule(EnabledFixtureModule.class).orElse(null));
            assertEquals(0, mod.disableCalls);
        }
    }

    @Test
    void respectsReloadOwningModuleFalseConfig() throws Exception {
        try (FakeBukkitEnvironment env = new FakeBukkitEnvironment()) {
            CommandManager cm = new CommandManager();
            ModuleManager mm = new ModuleManager(env.ownerPlugin, cm);
            env.registerService(CommandManager.class, cm);
            env.registerService(ModuleManager.class, mm);

            EnabledFixtureModule mod = new EnabledFixtureModule();
            mm.registerModule(mod, true);

            Map<Class<?>, ReloadKind> batch = Collections.<Class<?>, ReloadKind>singletonMap(
                    ChildHelperItem.class, ReloadKind.REDEFINED
            );

            HotswapConfig config = new HotswapConfig();
            config.setNotifyStaff(false);
            config.setReloadOwningModule(false);

            List<ReloadOutcome> outcomes = ReloadPipeline.executeBatch(
                    env.pluginClassLoader, env.ownerPlugin, batch, Collections.<Class<?>>emptySet(), config
            );

            assertSame(mod, mm.getModule(EnabledFixtureModule.class).orElse(null));
            assertEquals(0, mod.disableCalls);
            assertEquals(ReloadOutcome.Category.HOTSWAP, outcomes.get(0).getCategory());
        }
    }

    @ModuleInfo(name = "DependentMod", depends = {"EnabledMod"})
    public static final class DependentFixtureModule extends Module {
    }

    @ModuleInfo(name = "CustomCtor")
    public static final class CustomCtorModule extends Module {
        public final String dep;

        public CustomCtorModule(String dep) {
            this.dep = dep;
        }
    }

    @ModuleInfo(name = "BrandNewMod")
    public static final class BrandNewModule extends Module {
    }

    @NoRegister
    @ModuleInfo(name = "NoRegMod")
    public static final class NoRegisterModule extends Module {
    }
}
