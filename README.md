# CosmoHotswap

A HotswapAgent plugin and standalone Java agent (heavily based
off [FrozenOrb/HQRebel](https://github.com/FrozenOrb/HQRebel))
that hot-reloads Bukkit listeners & commands, Cosmo `@Command` handlers & `Menu`s, and Atlas `Module`s safely on the
main server thread using HotswapAgent rather than JRebel.

## What It Hot-Reloads

All class redefinitions and creations within a 100ms debounce window are coalesced per `PluginClassLoader`,
deduplicated, and executed in deterministic order on the Bukkit main thread:

1. **Atlas `Module`s (`dev.austech.atlas.module.*`)**
    - Re-instantiates edited `Module` / `ListenerModule` subclasses (picking up `@ModuleInfo`, constructor
      registrations, `onEnable()`/`onDisable()`, and module YAML config), cleanly disabling and re-enabling transitive
      hard dependents without mutating persisted `modules.yml` state.
    - Falls back to `ModuleManager#reloadModule` in-place when a module has no no-arg constructor (or when
      `reinstantiateModules=false`).
    - Preserves disabled state (editing a disabled module never unexpectedly enables it), unregisters modules annotated
      with `@NoRegister`, and auto-registers newly created `@ModuleInfo` modules.
    - Automatically reloads the owning enabled `Module` when an internal module class (such as a `ModModeItem`,
      manager, or helper whose constructor/setup runs during `onEnable()`) is hot-swapped, while keeping `Listener`,
      `@Command`, and `Menu` edits in-place.
    - Deduplicates reloads when a `Module` and its owned `Listener`/`Command` classes are modified in the same compile
      batch.
2. **Bukkit `Listener`s**
    - Re-registers active listener instances found in `HandlerList` and enabled Atlas `Module#activeListeners` (catching
      listeners that previously had zero `@EventHandler` methods) while preserving listener and module runtime state.
    - Never leaks listeners belonging to disabled Atlas modules or conditionally unregistered module listeners.
3. **Cosmo `@Command` classes (`dev.austech.cosmo.spigot.command.CommandManager`)**
    - Unregisters stale nodes/aliases and re-registers updated `@Command`, `@Param`, and `@Flag` declarations on the
      **existing handler instance** (preserving `ModuleCommand<T>` / stateful command instances).
    - Auto-registers newly added command classes inside enabled Atlas modules with `autoDiscoverCommands = true` through
      `module.registerCommand(...)` (injecting `(Module)` constructors automatically).
4. **Bukkit `CommandExecutor` / `TabCompleter`**
    - Inspects `SimpleCommandMap#knownCommands` across Spigot/Paper/PandaSpigot and syncs `TabCompleter` bindings when
      added or removed.
5. **Cosmo `Menu`s & `MenuButton`s**
    - Live-refreshes open `MenuSession`s when a `Menu`, `MenuButton`, or inner class of a `Menu` is redefined.
6. **Staff Notifications**
    - Broadcasts reload summaries to online players with `cosmohotswap.notify`.

## Build

```bash
./gradlew test jar
```

Output JAR: `build/libs/CosmoHotswap-1.0.0.jar`

## Usage

### Option 1: With HotswapAgent (Recommended)

Pass both agents on server startup (works with `-jar server.jar`, no classpath hacks required):

```bash
java \
  -XX:+AllowEnhancedClassRedefinition \
  -javaagent:/path/to/hotswap-agent.jar \
  -javaagent:/path/to/CosmoHotswap-1.0.0.jar \
  -jar server.jar nogui
```

`CosmoHotswap` automatically patches `PluginClassLoader` so HotswapAgent initializes `extraClasspath` / `autoHotswap`
and watches newly compiled `.class` files for each Bukkit plugin.

### Option 2: Standalone Java Agent (No HotswapAgent Required)

Works with IntelliJ JDWP HotSwap or JetBrains Runtime `-XX:+AllowEnhancedClassRedefinition`:

```bash
java \
  -XX:+AllowEnhancedClassRedefinition \
  -agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=5005 \
  -javaagent:/path/to/CosmoHotswap-1.0.0.jar \
  -jar server.jar nogui
```

## Configuration

Pass options either as `-Dcosmohotswap.<key>=<value>` system properties or agent arguments
(`-javaagent:CosmoHotswap-1.0.0.jar=key=value,...`):

| Option                     | Default               | Description                                                                                                                              |
|----------------------------|-----------------------|------------------------------------------------------------------------------------------------------------------------------------------|
| `delayMs`                  | `100`                 | Debounce window (ms) before running the batch on the Bukkit main thread.                                                                 |
| `notifyStaff`              | `true`                | Send reload notifications to online staff players.                                                                                       |
| `notifyPermission`         | `cosmohotswap.notify` | Permission node for staff notifications.                                                                                                 |
| `notifyPlainClasses`       | `true`                | Notify staff when plain non-Bukkit/Cosmo/Atlas classes are hot-swapped.                                                                  |
| `reloadModules`            | `true`                | Enable Atlas `Module` hot-reloading.                                                                                                     |
| `reloadOwningModule`       | `true`                | Reload the owning enabled Atlas `Module` when an internal non-Listener/Command/Menu class in its package (e.g. `ModModeItem`) changes.   |
| `reinstantiateModules`     | `true`                | Re-instantiate modules with a no-arg constructor to pick up `@ModuleInfo` & constructor changes (falls back to in-place `reloadModule`). |
| `refreshMenus`             | `true`                | Live-refresh open Cosmo `MenuSession`s on `Menu`/`MenuButton` reload.                                                                    |
| `autoRegisterNewListeners` | `true`                | Auto-register newly discovered standalone (non-module) `Listener` classes with a no-arg constructor.                                     |
| `watchEnabled`             | `true`                | Watch compiled output dirs (`extraClasspath` from `hotswap-agent.properties` and `watchDirs`) to load brand-new `.class` files live.     |
| `watchPollMs`              | `400`                 | Poll interval (ms) for detecting newly compiled or updated `.class` files on disk (avoids macOS 10s `WatchService` delay).               |
| `watchDirs`                | *(empty)*             | Optional comma/semicolon-separated compiled class directories to watch in addition to each plugin's `extraClasspath`.                    |
