package dev.austech.cosmo.spigot.menu;

import dev.austech.cosmo.spigot.menu.button.MenuButton;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

public final class MenuSession {
    private final Menu menu;
    private final Map<Integer, MenuButton> renderedButtons = new LinkedHashMap<Integer, MenuButton>();
    public int refreshCount;

    public MenuSession(Menu menu, MenuButton... buttons) {
        this.menu = menu;
        for (int i = 0; i < buttons.length; i++) {
            renderedButtons.put(i, buttons[i]);
        }
    }

    public Menu getMenu() {
        return menu;
    }

    public Map<Integer, MenuButton> getRenderedButtons() {
        return Collections.unmodifiableMap(renderedButtons);
    }

    public void refresh() {
        refreshCount++;
    }
}
