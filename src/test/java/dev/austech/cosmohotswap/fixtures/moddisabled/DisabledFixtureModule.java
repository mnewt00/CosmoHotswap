package dev.austech.cosmohotswap.fixtures.moddisabled;

import dev.austech.atlas.module.Module;
import dev.austech.atlas.module.ModuleInfo;
import dev.austech.cosmo.spigot.command.Command;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

@ModuleInfo(name = "DisabledMod", enabledByDefault = false)
public class DisabledFixtureModule extends Module {

    public DisabledFixtureModule() {
        registerListener(new DisabledModuleListener(this));
    }

    public static final class DisabledModuleListener implements Listener {
        public final DisabledFixtureModule module;

        public DisabledModuleListener(DisabledFixtureModule module) {
            this.module = module;
        }

        @EventHandler
        public void onJoin(PlayerJoinEvent event) {
        }
    }

    public static final class DisabledModuleCommand {
        @Command(names = {"disabledcmd"})
        public void execute() {
        }
    }
}
