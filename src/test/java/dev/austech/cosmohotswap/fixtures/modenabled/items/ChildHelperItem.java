package dev.austech.cosmohotswap.fixtures.modenabled.items;

import dev.austech.cosmo.spigot.menu.Menu;

/**
 * Fixtures nested in a subpackage of {@code EnabledFixtureModule} (mirroring
 * {@code modmode.items.impl.VanishOffItem} and module-owned menus).
 */
public final class ChildHelperItem {

    public static final class SecondChildHelperItem {
    }

    public static final class ModuleOwnedMenu extends Menu {
        public static final class InnerHelper {
        }
    }
}
