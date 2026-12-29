package dev.austech.cosmohotswap;

import dev.austech.atlas.module.ModuleManager;
import dev.austech.cosmo.spigot.command.CommandManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ClassDirectoryWatcherTest {

    @Test
    void dynamicallyDefinesAndRegistersBrandNewModuleAndCommandFromWatchedDirectory(@TempDir Path tempDir) throws Exception {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertNotNull(compiler, "JDK JavaCompiler required for test");

        Path classesDir = tempDir.resolve("classes");
        Path srcDir = tempDir.resolve("src");
        Files.createDirectories(classesDir);
        Files.createDirectories(srcDir);

        try (FakeBukkitEnvironment env = new FakeBukkitEnvironment()) {
            CommandManager cm = new CommandManager();
            ModuleManager mm = new ModuleManager(env.ownerPlugin, cm);
            env.registerService(CommandManager.class, cm);
            env.registerService(ModuleManager.class, mm);

            HotswapConfig config = new HotswapConfig();
            config.setDelayMs(0);
            config.setNotifyStaff(false);

            List<Runnable> pendingTimers = new ArrayList<Runnable>();
            ReloadCoordinator coordinator = new ReloadCoordinator(
                    config,
                    (task, delay) -> pendingTimers.add(task),
                    (cl, plugin, task) -> task.run()
            );

            ClassDirectoryWatcher watcher = new ClassDirectoryWatcher(coordinator);
            watcher.registerPluginClassLoader(env.pluginClassLoader);
            watcher.addWatchDirectory(classesDir.toString(), env.pluginClassLoader);

            // Now compile TWO brand-new classes (a new Module + a new ModuleCommand depending on it)
            // directly into the watched classesDir AFTER baseline scan!
            Path pkgDir = srcDir.resolve("dev/austech/hotdyn/brandnew");
            Files.createDirectories(pkgDir);

            Path moduleJava = pkgDir.resolve("DynamicHotModule.java");
            Files.write(moduleJava, (
                    "package dev.austech.hotdyn.brandnew;\n"
                            + "import dev.austech.atlas.module.Module;\n"
                            + "import dev.austech.atlas.module.ModuleInfo;\n"
                            + "@ModuleInfo(name = \"DynamicHot\")\n"
                            + "public class DynamicHotModule extends Module {\n"
                            + "}\n"
            ).getBytes(StandardCharsets.UTF_8));

            Path cmdJava = pkgDir.resolve("DynamicHotCommand.java");
            Files.write(cmdJava, (
                    "package dev.austech.hotdyn.brandnew;\n"
                            + "import dev.austech.cosmo.spigot.command.Command;\n"
                            + "public class DynamicHotCommand {\n"
                            + "    public final DynamicHotModule module;\n"
                            + "    public DynamicHotCommand(DynamicHotModule module) { this.module = module; }\n"
                            + "    @Command(names = {\"dynamichot\"})\n"
                            + "    public void run() {}\n"
                            + "}\n"
            ).getBytes(StandardCharsets.UTF_8));

            String classpath = System.getProperty("java.class.path");
            int rc = compiler.run(
                    null, null, null,
                    "-cp", classpath,
                    "-d", classesDir.toString(),
                    moduleJava.toString(),
                    cmdJava.toString()
            );
            assertEquals(0, rc, "Dynamic test sources should compile cleanly");

            // Poll once: watcher discovers both brand-new .class files, defines them via defineClass,
            // populates PluginClassLoader.classes, and enqueues them as CREATED!
            watcher.pollOnce();

            // Flush debounced batch
            for (Runnable timer : pendingTimers) {
                timer.run();
            }

            // 1. Both classes were defined into FakePluginClassLoader and cached in its 'classes' map
            Class<?> definedModule = env.pluginClassLoader.classes.get("dev.austech.hotdyn.brandnew.DynamicHotModule");
            Class<?> definedCommand = env.pluginClassLoader.classes.get("dev.austech.hotdyn.brandnew.DynamicHotCommand");
            assertNotNull(definedModule, "Brand-new module class should be defined in PluginClassLoader");
            assertNotNull(definedCommand, "Brand-new command class should be defined in PluginClassLoader");

            // 2. Brand-new Module was automatically registered and enabled in ModuleManager
            assertEquals(1, mm.getModules().size());
            assertTrue(mm.getEnabledModules().stream().anyMatch(m -> "DynamicHot".equals(m.getName())));

            // 3. Brand-new ModuleCommand was instantiated with (DynamicHotModule) and registered in CommandManager!
            assertTrue(cm.events.stream().anyMatch(e -> e.startsWith("registerInstance:DynamicHotCommand@")),
                    "Expected DynamicHotCommand instance to be registered in CommandManager, got: " + cm.events);
        }
    }

    @Test
    void watchesStandaloneBrandNewCommandClass(@TempDir Path tempDir) throws Exception {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertNotNull(compiler);

        Path classesDir = tempDir.resolve("classes");
        Path srcDir = tempDir.resolve("src");
        Files.createDirectories(classesDir);
        Files.createDirectories(srcDir);

        try (FakeBukkitEnvironment env = new FakeBukkitEnvironment()) {
            CommandManager cm = new CommandManager();
            env.registerService(CommandManager.class, cm);

            HotswapConfig config = new HotswapConfig();
            config.setDelayMs(0);
            config.setNotifyStaff(false);

            List<Runnable> pendingTimers = new ArrayList<Runnable>();
            ReloadCoordinator coordinator = new ReloadCoordinator(
                    config,
                    (task, delay) -> pendingTimers.add(task),
                    (cl, plugin, task) -> task.run()
            );

            ClassDirectoryWatcher watcher = new ClassDirectoryWatcher(coordinator);
            watcher.registerPluginClassLoader(env.pluginClassLoader);
            watcher.addWatchDirectory(classesDir.toString(), env.pluginClassLoader);

            Path pkgDir = srcDir.resolve("dev/austech/hotdyn/standalone");
            Files.createDirectories(pkgDir);

            Path cmdJava = pkgDir.resolve("BrandNewStandaloneCommand.java");
            Files.write(cmdJava, (
                    "package dev.austech.hotdyn.standalone;\n"
                            + "import dev.austech.cosmo.spigot.command.Command;\n"
                            + "public class BrandNewStandaloneCommand {\n"
                            + "    @Command(names = {\"brandnew\"})\n"
                            + "    public void run() {}\n"
                            + "}\n"
            ).getBytes(StandardCharsets.UTF_8));

            int rc = compiler.run(
                    null, null, null,
                    "-cp", System.getProperty("java.class.path"),
                    "-d", classesDir.toString(),
                    cmdJava.toString()
            );
            assertEquals(0, rc);

            watcher.pollOnce();
            for (Runnable timer : pendingTimers) {
                timer.run();
            }

            assertTrue(cm.events.contains("registerClass:BrandNewStandaloneCommand"),
                    "Expected BrandNewStandaloneCommand to be registered, got: " + cm.events);
        }
    }

    @Test
    void configParsesWatchDirsAndPollMs() {
        HotswapConfig config = new HotswapConfig();
        config.applyAgentArgs("watchEnabled=true,watchPollMs=250,watchDirs=/tmp/a;/tmp/b");
        assertTrue(config.isWatchEnabled());
        assertEquals(250, config.getWatchPollMs());
        assertEquals(Arrays.asList("/tmp/a", "/tmp/b"), config.getWatchDirs());
    }
}
