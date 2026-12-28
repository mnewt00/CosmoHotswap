package dev.austech.cosmohotswap;

import dev.austech.atlas.module.Module;
import dev.austech.atlas.module.ModuleInfo;
import dev.austech.atlas.module.ModuleManager;
import dev.austech.atlas.module.NoRegister;
import dev.austech.cosmo.spigot.command.Command;
import dev.austech.cosmo.spigot.command.CommandManager;
import dev.austech.cosmo.spigot.menu.Menu;
import dev.austech.cosmo.spigot.menu.MenuManager;
import dev.austech.cosmo.spigot.menu.MenuSession;
import dev.austech.cosmo.spigot.menu.button.MenuButton;
import dev.austech.cosmohotswap.fixtures.moddisabled.DisabledFixtureModule;
import dev.austech.cosmohotswap.fixtures.modenabled.EnabledFixtureModule;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.command.TabCompleter;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ListenerAndCommandReloaderTest {

    @Test
    void listenerReloaderReloadsActiveAndZeroHandlerModuleListenersWithoutLeakingDisabled() throws Exception {
        try (FakeBukkitEnvironment env = new FakeBukkitEnvironment()) {
            CommandManager cm = new CommandManager();
            ModuleManager mm = new ModuleManager(env.ownerPlugin, cm);
            env.registerService(CommandManager.class, cm);
            env.registerService(ModuleManager.class, mm);

            EnabledFixtureModule enabledMod = new EnabledFixtureModule();
            EnabledFixtureModule.ZeroHandlerModuleListener zeroHandler =
                    new EnabledFixtureModule.ZeroHandlerModuleListener(enabledMod);
            enabledMod.registerListener(zeroHandler);
            mm.registerModule(enabledMod, true);

            DisabledFixtureModule disabledMod = new DisabledFixtureModule();
            mm.registerModule(disabledMod, false);

            env.registeredEventCalls.clear();

            Map<Class<?>, ReloadKind> batch = new LinkedHashMap<Class<?>, ReloadKind>();
            batch.put(EnabledFixtureModule.EnabledModuleListener.class, ReloadKind.REDEFINED);
            batch.put(EnabledFixtureModule.ZeroHandlerModuleListener.class, ReloadKind.REDEFINED);
            batch.put(EnabledFixtureModule.ConditionalUnregisteredListener.class, ReloadKind.REDEFINED);
            batch.put(DisabledFixtureModule.DisabledModuleListener.class, ReloadKind.REDEFINED);
            batch.put(StandaloneNewListener.class, ReloadKind.CREATED);

            HotswapConfig config = new HotswapConfig();
            config.setNotifyStaff(false);

            List<ReloadOutcome> outcomes = ReloadPipeline.executeBatch(
                    env.pluginClassLoader, env.ownerPlugin, batch, Collections.<Class<?>>emptySet(), config
            );

            // Active module listener and zero-handler active module listener are reloaded with exact identity
            assertTrue(env.registeredEventCalls.contains(enabledMod.listener));
            assertTrue(env.registeredEventCalls.contains(zeroHandler));

            // Conditional module listener and disabled module listener MUST NOT be auto-registered
            for (Listener registered : env.registeredEventCalls) {
                assertNotEquals(EnabledFixtureModule.ConditionalUnregisteredListener.class, registered.getClass());
                assertNotEquals(DisabledFixtureModule.DisabledModuleListener.class, registered.getClass());
            }

            // Standalone new listener with @EventHandler and no-arg ctor IS auto-registered
            assertTrue(env.registeredEventCalls.stream().anyMatch(l -> l.getClass() == StandaloneNewListener.class));

            // Verify outcomes reflect listener reloads
            long listenerOutcomes = outcomes.stream()
                    .filter(o -> o.getCategory() == ReloadOutcome.Category.LISTENER)
                    .count();
            assertEquals(3, listenerOutcomes);
        }
    }

    @Test
    void cosmoCommandReloaderPreservesStatefulInstancesAndRespectsModuleOwnership() throws Exception {
        try (FakeBukkitEnvironment env = new FakeBukkitEnvironment()) {
            CommandManager cm = new CommandManager();
            ModuleManager mm = new ModuleManager(env.ownerPlugin, cm);
            env.registerService(CommandManager.class, cm);
            env.registerService(ModuleManager.class, mm);

            EnabledFixtureModule enabledMod = new EnabledFixtureModule();
            mm.registerModule(enabledMod, true);

            DisabledFixtureModule disabledMod = new DisabledFixtureModule();
            mm.registerModule(disabledMod, false);

            StatefulStandaloneCommand stateful = new StatefulStandaloneCommand("kept-state");
            cm.register(env.ownerPlugin, stateful);
            cm.register(env.ownerPlugin, StaticOnlyCommand.class);
            cm.events.clear();

            Map<Class<?>, ReloadKind> batch = new LinkedHashMap<Class<?>, ReloadKind>();
            batch.put(EnabledFixtureModule.EnabledModuleCommand.class, ReloadKind.REDEFINED);
            batch.put(EnabledFixtureModule.NewlyAddedModuleCommand.class, ReloadKind.CREATED);
            batch.put(DisabledFixtureModule.DisabledModuleCommand.class, ReloadKind.CREATED);
            batch.put(StatefulStandaloneCommand.class, ReloadKind.REDEFINED);
            batch.put(StaticOnlyCommand.class, ReloadKind.REDEFINED);
            batch.put(StandaloneNoArgCommand.class, ReloadKind.CREATED);

            HotswapConfig config = new HotswapConfig();
            config.setNotifyStaff(false);

            ReloadPipeline.executeBatch(
                    env.pluginClassLoader, env.ownerPlugin, batch, Collections.<Class<?>>emptySet(), config
            );

            // 1. Existing stateful module command kept its exact instance identity
            String modCmdId = "@" + System.identityHashCode(enabledMod.command);
            assertTrue(cm.events.contains("unregisterInstance:EnabledModuleCommand" + modCmdId));
            assertTrue(cm.events.contains("registerInstance:EnabledModuleCommand" + modCmdId));

            // 2. Existing stateful standalone command kept its exact instance identity
            String statefulId = "@" + System.identityHashCode(stateful);
            assertTrue(cm.events.contains("unregisterInstance:StatefulStandaloneCommand" + statefulId));
            assertTrue(cm.events.contains("registerInstance:StatefulStandaloneCommand" + statefulId));

            // 3. Static-only command reloaded cleanly via class
            assertTrue(cm.events.contains("unregisterClass:StaticOnlyCommand"));
            assertTrue(cm.events.contains("registerClass:StaticOnlyCommand"));

            // 4. Newly added module command was instantiated with (EnabledFixtureModule) and registered on the module!
            assertTrue(cm.events.stream().anyMatch(e -> e.startsWith("registerInstance:NewlyAddedModuleCommand@")));

            // 5. Disabled module's command was NOT registered
            assertFalse(cm.events.stream().anyMatch(e -> e.contains("DisabledModuleCommand")));

            // 6. Standalone no-arg command WAS registered
            assertTrue(cm.events.contains("registerClass:StandaloneNoArgCommand"));
        }
    }

    @Test
    void bukkitCommandCosmoMenuAndStaffNotifierWorkEndToEnd() throws Exception {
        try (FakeBukkitEnvironment env = new FakeBukkitEnvironment()) {
            MenuManager menuManager = new MenuManager();
            env.registerService(MenuManager.class, menuManager);

            SampleMenu menu = new SampleMenu();
            SampleButton button = new SampleButton();
            MenuSession session = new MenuSession(menu, button);
            menuManager.putSession(UUID.randomUUID(), session);

            DualExecutorAndTabCompleter executor = new DualExecutorAndTabCompleter();
            PluginCommand pluginCommand = env.createPluginCommand("testcmd", executor);
            pluginCommand.setTabCompleter(null);

            FakeBukkitEnvironment.TestPlayer staff = env.addOnlinePlayer("Staff", "cosmohotswap.notify");
            FakeBukkitEnvironment.TestPlayer regular = env.addOnlinePlayer("Player");

            Map<Class<?>, ReloadKind> batch = new LinkedHashMap<Class<?>, ReloadKind>();
            batch.put(DualExecutorAndTabCompleter.class, ReloadKind.REDEFINED);
            batch.put(SampleMenu.class, ReloadKind.REDEFINED);
            batch.put(SampleButton.class, ReloadKind.REDEFINED);
            batch.put(PlainHelperClass.class, ReloadKind.REDEFINED);

            HotswapConfig config = new HotswapConfig();
            config.setNotifyStaff(true);
            config.setNotifyPlainClasses(true);

            List<ReloadOutcome> outcomes = ReloadPipeline.executeBatch(
                    env.pluginClassLoader, env.ownerPlugin, batch, Collections.<Class<?>>emptySet(), config
            );

            // BukkitCommandReloader found knownCommands on SimpleCommandMap superclass and bound TabCompleter
            assertSame(executor, pluginCommand.getTabCompleter());

            // Menu + MenuButton both refreshed the open session
            assertEquals(2, session.refreshCount);

            // Staff player received notifications for all 4 outcomes; regular player received none
            assertEquals(4, outcomes.size());
            assertEquals(4, staff.receivedMessages.size());
            assertTrue(regular.receivedMessages.isEmpty());
        }
    }

    public static final class StandaloneNewListener implements Listener {
        @EventHandler
        public void onJoin(PlayerJoinEvent event) {
        }
    }

    public static final class StatefulStandaloneCommand {
        public final String state;

        public StatefulStandaloneCommand(String state) {
            this.state = state;
        }

        @Command(names = {"stateful"})
        public void run() {
        }
    }

    public static final class StaticOnlyCommand {
        @Command(names = {"staticcmd"})
        public static void run() {
        }
    }

    public static final class StandaloneNoArgCommand {
        @Command(names = {"noargcmd"})
        public void run() {
        }
    }

    public static final class DualExecutorAndTabCompleter implements CommandExecutor, TabCompleter {
        @Override
        public boolean onCommand(CommandSender sender, org.bukkit.command.Command command, String label, String[] args) {
            return true;
        }

        @Override
        public List<String> onTabComplete(CommandSender sender, org.bukkit.command.Command command, String alias, String[] args) {
            return Collections.emptyList();
        }
    }

    public static final class SampleMenu extends Menu {
    }

    public static final class SampleButton implements MenuButton {
    }

    public static final class PlainHelperClass {
    }

    @NoRegister
    @ModuleInfo(name = "Ignored")
    public static final class IgnoredModule extends Module {
    }
}
