package dev.austech.cosmohotswap;

import org.hotswap.agent.annotation.Init;
import org.hotswap.agent.annotation.OnClassLoadEvent;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class HotswapConfigAndCoordinatorTest {

    @Test
    void hotswapAgentGlobalAnnotationsAreStatic() throws Exception {
        // HotswapAgent's AnnotationProcessor only scans static @Init and @OnClassLoadEvent at startup
        Field schedulerField = HotswapAgent.class.getDeclaredField("scheduler");
        assertTrue(schedulerField.isAnnotationPresent(Init.class));
        assertTrue(Modifier.isStatic(schedulerField.getModifiers()), "@Init Scheduler must be static");

        Method onRedefined = HotswapAgent.class.getDeclaredMethod("onClassRedefined", ClassLoader.class, Class.class);
        assertTrue(onRedefined.isAnnotationPresent(OnClassLoadEvent.class));
        assertTrue(Modifier.isStatic(onRedefined.getModifiers()), "@OnClassLoadEvent must be static");

        Method patchMethod = HotswapAgent.class.getDeclaredMethod(
                "patchPluginClassLoader", org.hotswap.agent.javassist.CtClass.class
        );
        assertTrue(patchMethod.isAnnotationPresent(OnClassLoadEvent.class));
        assertTrue(Modifier.isStatic(patchMethod.getModifiers()));
    }

    @Test
    void configParsesAgentArgsAndClampsDelay() {
        HotswapConfig config = new HotswapConfig();
        config.applyAgentArgs(
                "delayMs=250,notifyStaff=false,notifyPermission=custom.perm,"
                        + "notifyPlainClasses=false,reloadModules=false,reinstantiateModules=false,"
                        + "refreshMenus=false,autoRegisterNewListeners=false"
        );

        assertEquals(250, config.getDelayMs());
        assertFalse(config.isNotifyStaff());
        assertEquals("custom.perm", config.getNotifyPermission());
        assertFalse(config.isNotifyPlainClasses());
        assertFalse(config.isReloadModules());
        assertFalse(config.isReinstantiateModules());
        assertFalse(config.isRefreshMenus());
        assertFalse(config.isAutoRegisterNewListeners());

        config.applyAgentArgs("delayMs=-50");
        assertEquals(0, config.getDelayMs());
    }

    @Test
    void coordinatorDebouncesDeduplicatesAndBatchesBurstIntoSingleDispatch() throws Exception {
        try (FakeBukkitEnvironment env = new FakeBukkitEnvironment()) {
            HotswapConfig config = new HotswapConfig();
            config.setDelayMs(100);
            config.setNotifyStaff(false);

            List<Runnable> pendingTimers = new ArrayList<Runnable>();
            AtomicInteger mainThreadDispatches = new AtomicInteger(0);

            ReloadCoordinator coordinator = new ReloadCoordinator(
                    config,
                    (task, delay) -> pendingTimers.add(task),
                    (cl, plugin, task) -> {
                        mainThreadDispatches.incrementAndGet();
                        task.run();
                    }
            );

            // Simulate duplicate events for String.class + another class in one burst
            coordinator.enqueueCreated(env.pluginClassLoader, SampleClassA.class);
            coordinator.enqueueRedefined(env.pluginClassLoader, SampleClassA.class);
            coordinator.enqueueRedefined(env.pluginClassLoader, SampleClassB.class);

            assertEquals(3, pendingTimers.size());

            // Earlier generations are stale no-ops; only the final generation flushes once
            for (Runnable timer : pendingTimers) {
                timer.run();
            }

            assertEquals(1, mainThreadDispatches.get(), "Burst should coalesce into a single main-thread dispatch");
            assertTrue(coordinator.getHotCreatedClasses(env.pluginClassLoader).contains(SampleClassA.class));
            assertFalse(coordinator.getHotCreatedClasses(env.pluginClassLoader).contains(SampleClassB.class));
        }
    }

    @Test
    void coordinatorSkipsDisabledPlugin() throws Exception {
        try (FakeBukkitEnvironment env = new FakeBukkitEnvironment()) {
            env.setPluginEnabled(false);

            HotswapConfig config = new HotswapConfig();
            config.setDelayMs(0);

            AtomicInteger dispatches = new AtomicInteger(0);
            ReloadCoordinator coordinator = new ReloadCoordinator(
                    config,
                    (task, delay) -> task.run(),
                    (cl, plugin, task) -> dispatches.incrementAndGet()
            );

            coordinator.enqueueRedefined(env.pluginClassLoader, SampleClassA.class);
            assertEquals(0, dispatches.get(), "Disabled plugins must not receive hot-reload dispatches");
        }
    }

    @Test
    void pluginClassLoaderDetectionMatchesBukkitNaming() throws Exception {
        try (FakeBukkitEnvironment env = new FakeBukkitEnvironment()) {
            assertTrue(PluginClassLoaderSupport.isPluginClassLoader(env.pluginClassLoader));
            assertFalse(PluginClassLoaderSupport.isPluginClassLoader(getClass().getClassLoader()));
            assertFalse(PluginClassLoaderSupport.isPluginClassLoader(null));
            assertSame(env.ownerPlugin, PluginClassLoaderSupport.resolveOwningPlugin(env.pluginClassLoader, SampleClassA.class));
        }
    }

    static final class SampleClassA {}
    static final class SampleClassB {}
}
