package dev.austech.cosmohotswap.fixtures.modenabled;

import dev.austech.atlas.module.Module;
import dev.austech.atlas.module.ModuleInfo;
import dev.austech.cosmo.spigot.command.Command;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

@ModuleInfo(name = "EnabledMod", version = "1.0.0")
public class EnabledFixtureModule extends Module {
    public final EnabledModuleListener listener;
    public final EnabledModuleCommand command;

    public EnabledFixtureModule() {
        this.listener = new EnabledModuleListener(this);
        this.command = new EnabledModuleCommand(this);
        registerListener(listener);
        registerCommand(command);
    }

    public static final class EnabledModuleListener implements Listener {
        public final EnabledFixtureModule module;

        public EnabledModuleListener(EnabledFixtureModule module) {
            this.module = module;
        }

        @EventHandler
        public void onJoin(PlayerJoinEvent event) {
        }
    }

    public static final class ZeroHandlerModuleListener implements Listener {
        public final EnabledFixtureModule module;

        public ZeroHandlerModuleListener(EnabledFixtureModule module) {
            this.module = module;
        }
    }

    public static final class ConditionalUnregisteredListener implements Listener {
        @EventHandler
        public void onJoin(PlayerJoinEvent event) {
        }
    }

    public static final class EnabledModuleCommand {
        public final EnabledFixtureModule module;

        public EnabledModuleCommand(EnabledFixtureModule module) {
            this.module = module;
        }

        @Command(names = {"enabledcmd"})
        public void execute() {
        }
    }

    public static final class NewlyAddedModuleCommand {
        public final EnabledFixtureModule module;

        public NewlyAddedModuleCommand(EnabledFixtureModule module) {
            this.module = module;
        }

        @Command(names = {"newmodcmd"})
        public void execute() {
        }
    }
}
