package dev.austech.cosmohotswap;

import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.PluginCommand;
import org.bukkit.command.SimpleCommandMap;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.plugin.EventExecutor;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.RegisteredListener;
import org.bukkit.plugin.ServicesManager;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

/**
 * Lightweight in-process fake Bukkit server environment for testing CosmoHotswap reloaders.
 */
public final class FakeBukkitEnvironment implements AutoCloseable {

    public final Plugin ownerPlugin;
    public final FakePluginClassLoader pluginClassLoader;
    public final Map<Class<?>, Object> services = new LinkedHashMap<Class<?>, Object>();
    public final List<Listener> registeredEventCalls = new ArrayList<Listener>();
    public final List<Player> onlinePlayers = new ArrayList<Player>();
    public final FakeCraftCommandMap commandMap;

    private final Server previousServer;
    private boolean pluginEnabled = true;

    public FakeBukkitEnvironment() throws Exception {
        this.previousServer = readCurrentBukkitServer();

        this.ownerPlugin = (Plugin) Proxy.newProxyInstance(
                getClass().getClassLoader(),
                new Class<?>[]{Plugin.class},
                new InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) {
                        String name = method.getName();
                        if ("getName".equals(name)) {
                            return "TestPlugin";
                        }
                        if ("isEnabled".equals(name)) {
                            return Boolean.valueOf(pluginEnabled);
                        }
                        if ("toString".equals(name)) {
                            return "TestPlugin";
                        }
                        if ("equals".equals(name)) {
                            return Boolean.valueOf(proxy == args[0]);
                        }
                        if ("hashCode".equals(name)) {
                            return Integer.valueOf(System.identityHashCode(proxy));
                        }
                        return defaultValue(method.getReturnType());
                    }
                }
        );

        this.pluginClassLoader = new FakePluginClassLoader(getClass().getClassLoader(), ownerPlugin);

        final ServicesManager servicesManager = (ServicesManager) Proxy.newProxyInstance(
                getClass().getClassLoader(),
                new Class<?>[]{ServicesManager.class},
                new InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) {
                        if ("load".equals(method.getName()) && args != null && args.length == 1) {
                            return services.get(args[0]);
                        }
                        return defaultValue(method.getReturnType());
                    }
                }
        );

        final PluginManager pluginManager = (PluginManager) Proxy.newProxyInstance(
                getClass().getClassLoader(),
                new Class<?>[]{PluginManager.class},
                new InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) throws Exception {
                        if ("registerEvents".equals(method.getName()) && args != null && args.length == 2) {
                            Listener listener = (Listener) args[0];
                            Plugin plugin = (Plugin) args[1];
                            registeredEventCalls.add(listener);
                            registerListenerMethods(listener, plugin);
                            return null;
                        }
                        return defaultValue(method.getReturnType());
                    }
                }
        );

        // Create Server first so SimpleCommandMap can hold it
        final Server[] serverHolder = new Server[1];
        Server serverProxy = (Server) Proxy.newProxyInstance(
                getClass().getClassLoader(),
                new Class<?>[]{Server.class},
                new InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) {
                        String name = method.getName();
                        if ("getPluginManager".equals(name)) {
                            return pluginManager;
                        }
                        if ("getServicesManager".equals(name)) {
                            return servicesManager;
                        }
                        if ("getOnlinePlayers".equals(name)) {
                            return onlinePlayers;
                        }
                        if ("getLogger".equals(name)) {
                            return Logger.getLogger("FakeBukkit");
                        }
                        if ("getName".equals(name)) {
                            return "FakeBukkit";
                        }
                        if ("getVersion".equals(name)) {
                            return "1.8.8-TEST";
                        }
                        if ("getBukkitVersion".equals(name)) {
                            return "1.8.8-R0.1-SNAPSHOT";
                        }
                        return defaultValue(method.getReturnType());
                    }
                }
        );
        serverHolder[0] = serverProxy;
        this.commandMap = new FakeCraftCommandMap(serverProxy);

        // Wrap server with a real class holding a 'commandMap' field like CraftServer
        Server craftServer = new FakeCraftServer(serverProxy, commandMap);
        setBukkitServer(craftServer);
    }

    public void setPluginEnabled(boolean enabled) {
        this.pluginEnabled = enabled;
    }

    public <T> void registerService(Class<T> type, T instance) {
        services.put(type, instance);
    }

    public PluginCommand createPluginCommand(String name, CommandExecutor executor) throws Exception {
        Constructor<PluginCommand> ctor = PluginCommand.class.getDeclaredConstructor(String.class, Plugin.class);
        ctor.setAccessible(true);
        PluginCommand cmd = ctor.newInstance(name, ownerPlugin);
        cmd.setExecutor(executor);
        commandMap.register("testplugin", cmd);
        return cmd;
    }

    public TestPlayer addOnlinePlayer(String name, String... permissions) {
        TestPlayer player = new TestPlayer(name, permissions);
        onlinePlayers.add(player.proxy);
        return player;
    }

    @Override
    public void close() throws Exception {
        HandlerList.unregisterAll();
        setBukkitServer(previousServer);
    }

    private static void registerListenerMethods(Listener listener, Plugin plugin) throws Exception {
        for (Method method : listener.getClass().getDeclaredMethods()) {
            EventHandler handler = method.getAnnotation(EventHandler.class);
            if (handler == null || method.getParameterCount() != 1) {
                continue;
            }
            Class<?> eventClass = method.getParameterTypes()[0];
            if (!Event.class.isAssignableFrom(eventClass)) {
                continue;
            }
            Method getHandlerList = eventClass.getMethod("getHandlerList");
            HandlerList list = (HandlerList) getHandlerList.invoke(null);
            EventExecutor executor = new EventExecutor() {
                @Override
                public void execute(Listener l, Event e) {
                    // no-op for registration testing
                }
            };
            list.register(new RegisteredListener(listener, executor, handler.priority(), plugin, handler.ignoreCancelled()));
        }
    }

    private static Server readCurrentBukkitServer() throws Exception {
        Field serverField = Bukkit.class.getDeclaredField("server");
        serverField.setAccessible(true);
        return (Server) serverField.get(null);
    }

    private static void setBukkitServer(Server server) throws Exception {
        Field serverField = Bukkit.class.getDeclaredField("server");
        serverField.setAccessible(true);
        serverField.set(null, server);
    }

    private static Object defaultValue(Class<?> returnType) {
        if (returnType == boolean.class) return Boolean.FALSE;
        if (returnType == int.class) return Integer.valueOf(0);
        if (returnType == long.class) return Long.valueOf(0L);
        if (returnType == double.class) return Double.valueOf(0.0);
        if (returnType == float.class) return Float.valueOf(0.0f);
        return null;
    }

    public static final class FakePluginClassLoader extends ClassLoader {
        @SuppressWarnings("unused")
        private final Plugin plugin;
        public final Map<String, Class<?>> classes = new LinkedHashMap<String, Class<?>>();

        public FakePluginClassLoader(ClassLoader parent, Plugin plugin) {
            super(parent);
            this.plugin = plugin;
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            Class<?> cached = classes.get(name);
            if (cached != null) {
                return cached;
            }
            return super.findClass(name);
        }
    }

    /**
     * Subclass of {@link SimpleCommandMap} (just like CraftBukkit's {@code CraftCommandMap})
     * so tests verify superclass-walking lookup of {@code knownCommands}.
     */
    public static final class FakeCraftCommandMap extends SimpleCommandMap {
        public FakeCraftCommandMap(Server server) {
            super(server);
        }

        public Map<String, Command> getKnown() {
            return knownCommands;
        }
    }

    /**
     * Concrete Server subclass with a {@code commandMap} field (just like {@code CraftServer}).
     */
    private static final class FakeCraftServer implements Server {
        private final Server delegate;
        @SuppressWarnings("unused")
        private final SimpleCommandMap commandMap;

        FakeCraftServer(Server delegate, SimpleCommandMap commandMap) {
            this.delegate = delegate;
            this.commandMap = commandMap;
        }

        @Override public String getName() { return delegate.getName(); }
        @Override public String getVersion() { return delegate.getVersion(); }
        @Override public String getBukkitVersion() { return delegate.getBukkitVersion(); }
        @Override public Player[] _INVALID_getOnlinePlayers() { return new Player[0]; }
        @Override public Collection<? extends Player> getOnlinePlayers() { return delegate.getOnlinePlayers(); }
        @Override public int getMaxPlayers() { return 0; }
        @Override public int getPort() { return 0; }
        @Override public int getViewDistance() { return 0; }
        @Override public String getIp() { return ""; }
        @Override public String getServerName() { return ""; }
        @Override public String getServerId() { return ""; }
        @Override public String getWorldType() { return ""; }
        @Override public boolean getGenerateStructures() { return false; }
        @Override public boolean getAllowEnd() { return false; }
        @Override public boolean getAllowNether() { return false; }
        @Override public boolean hasWhitelist() { return false; }
        @Override public void setWhitelist(boolean value) {}
        @Override public java.util.Set<org.bukkit.OfflinePlayer> getWhitelistedPlayers() { return null; }
        @Override public void reloadWhitelist() {}
        @Override public int broadcastMessage(String message) { return 0; }
        @Override public String getUpdateFolder() { return ""; }
        @Override public java.io.File getUpdateFolderFile() { return null; }
        @Override public long getConnectionThrottle() { return 0; }
        @Override public int getTicksPerAnimalSpawns() { return 0; }
        @Override public int getTicksPerMonsterSpawns() { return 0; }
        @Override public Player getPlayer(String name) { return null; }
        @Override public Player getPlayerExact(String name) { return null; }
        @Override public List<Player> matchPlayer(String name) { return null; }
        @Override public Player getPlayer(java.util.UUID id) { return null; }
        @Override public PluginManager getPluginManager() { return delegate.getPluginManager(); }
        @Override public org.bukkit.scheduler.BukkitScheduler getScheduler() { return null; }
        @Override public ServicesManager getServicesManager() { return delegate.getServicesManager(); }
        @Override public List<org.bukkit.World> getWorlds() { return null; }
        @Override public org.bukkit.World createWorld(org.bukkit.WorldCreator creator) { return null; }
        @Override public boolean unloadWorld(String name, boolean save) { return false; }
        @Override public boolean unloadWorld(org.bukkit.World world, boolean save) { return false; }
        @Override public org.bukkit.World getWorld(String name) { return null; }
        @Override public org.bukkit.World getWorld(java.util.UUID uid) { return null; }
        @Override public org.bukkit.map.MapView getMap(short id) { return null; }
        @Override public org.bukkit.map.MapView createMap(org.bukkit.World world) { return null; }
        @Override public void reload() {}
        @Override public Logger getLogger() { return delegate.getLogger(); }
        @Override public PluginCommand getPluginCommand(String name) { return null; }
        @Override public void savePlayers() {}
        @Override public boolean dispatchCommand(org.bukkit.command.CommandSender sender, String commandLine) { return false; }
        @Override public void configureDbConfig(com.avaje.ebean.config.ServerConfig config) {}
        @Override public boolean addRecipe(org.bukkit.inventory.Recipe recipe) { return false; }
        @Override public List<org.bukkit.inventory.Recipe> getRecipesFor(org.bukkit.inventory.ItemStack result) { return null; }
        @Override public java.util.Iterator<org.bukkit.inventory.Recipe> recipeIterator() { return null; }
        @Override public void clearRecipes() {}
        @Override public void resetRecipes() {}
        @Override public Map<String, String[]> getCommandAliases() { return null; }
        @Override public int getSpawnRadius() { return 0; }
        @Override public void setSpawnRadius(int value) {}
        @Override public boolean getOnlineMode() { return false; }
        @Override public boolean getAllowFlight() { return false; }
        @Override public boolean isHardcore() { return false; }
        @Override public boolean useExactLoginLocation() { return false; }
        @Override public void shutdown() {}
        @Override public int broadcast(String message, String permission) { return 0; }
        @Override public org.bukkit.OfflinePlayer getOfflinePlayer(String name) { return null; }
        @Override public org.bukkit.OfflinePlayer getOfflinePlayer(java.util.UUID id) { return null; }
        @Override public java.util.Set<String> getIPBans() { return null; }
        @Override public void banIP(String address) {}
        @Override public void unbanIP(String address) {}
        @Override public java.util.Set<org.bukkit.OfflinePlayer> getBannedPlayers() { return null; }
        @Override public org.bukkit.BanList getBanList(org.bukkit.BanList.Type type) { return null; }
        @Override public java.util.Set<org.bukkit.OfflinePlayer> getOperators() { return null; }
        @Override public org.bukkit.GameMode getDefaultGameMode() { return null; }
        @Override public void setDefaultGameMode(org.bukkit.GameMode mode) {}
        @Override public org.bukkit.command.ConsoleCommandSender getConsoleSender() { return null; }
        @Override public java.io.File getWorldContainer() { return null; }
        @Override public org.bukkit.OfflinePlayer[] getOfflinePlayers() { return new org.bukkit.OfflinePlayer[0]; }
        @Override public org.bukkit.plugin.messaging.Messenger getMessenger() { return null; }
        @Override public org.bukkit.help.HelpMap getHelpMap() { return null; }
        @Override public org.bukkit.inventory.Inventory createInventory(org.bukkit.inventory.InventoryHolder owner, org.bukkit.event.inventory.InventoryType type) { return null; }
        @Override public org.bukkit.inventory.Inventory createInventory(org.bukkit.inventory.InventoryHolder owner, org.bukkit.event.inventory.InventoryType type, String title) { return null; }
        @Override public org.bukkit.inventory.Inventory createInventory(org.bukkit.inventory.InventoryHolder owner, int size) { return null; }
        @Override public org.bukkit.inventory.Inventory createInventory(org.bukkit.inventory.InventoryHolder owner, int size, String title) { return null; }
        @Override public int getMonsterSpawnLimit() { return 0; }
        @Override public int getAnimalSpawnLimit() { return 0; }
        @Override public int getWaterAnimalSpawnLimit() { return 0; }
        @Override public int getAmbientSpawnLimit() { return 0; }
        @Override public boolean isPrimaryThread() { return true; }
        @Override public String getMotd() { return ""; }
        @Override public String getShutdownMessage() { return ""; }
        @Override public org.bukkit.Warning.WarningState getWarningState() { return null; }
        @Override public org.bukkit.inventory.ItemFactory getItemFactory() { return null; }
        @Override public org.bukkit.scoreboard.ScoreboardManager getScoreboardManager() { return null; }
        @Override public org.bukkit.util.CachedServerIcon getServerIcon() { return null; }
        @Override public org.bukkit.util.CachedServerIcon loadServerIcon(java.io.File file) { return null; }
        @Override public org.bukkit.util.CachedServerIcon loadServerIcon(java.awt.image.BufferedImage image) { return null; }
        @Override public void setIdleTimeout(int threshold) {}
        @Override public int getIdleTimeout() { return 0; }
        @Override public org.bukkit.generator.ChunkGenerator.ChunkData createChunkData(org.bukkit.World world) { return null; }
        @Override public Spigot spigot() { return null; }
        @Override public org.bukkit.UnsafeValues getUnsafe() { return null; }
        @Override public void sendPluginMessage(Plugin source, String channel, byte[] message) {}
        @Override public java.util.Set<String> getListeningPluginChannels() { return null; }
    }

    public static final class TestPlayer {
        public final Player proxy;
        public final List<String> receivedMessages = new ArrayList<String>();

        TestPlayer(final String name, final String... perms) {
            this.proxy = (Player) Proxy.newProxyInstance(
                    getClass().getClassLoader(),
                    new Class<?>[]{Player.class},
                    new InvocationHandler() {
                        @Override
                        public Object invoke(Object proxy, Method method, Object[] args) {
                            String m = method.getName();
                            if ("getName".equals(m)) {
                                return name;
                            }
                            if ("hasPermission".equals(m) && args != null && args.length == 1) {
                                String target = String.valueOf(args[0]);
                                for (String p : perms) {
                                    if (p.equals(target)) {
                                        return Boolean.TRUE;
                                    }
                                }
                                return Boolean.FALSE;
                            }
                            if ("sendMessage".equals(m) && args != null && args.length == 1) {
                                receivedMessages.add(String.valueOf(args[0]));
                                return null;
                            }
                            return defaultValue(method.getReturnType());
                        }
                    }
            );
        }
    }
}
