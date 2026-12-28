package dev.austech.cosmo.spigot.menu;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

public final class MenuManager {
    private final Map<UUID, MenuSession> sessions = new LinkedHashMap<UUID, MenuSession>();

    public void putSession(UUID playerId, MenuSession session) {
        sessions.put(playerId, session);
    }

    public void refreshAll(Class<? extends Menu> menuClass) {
        for (MenuSession session : sessions.values()) {
            if (menuClass.isInstance(session.getMenu())) {
                session.refresh();
            }
        }
    }
}
