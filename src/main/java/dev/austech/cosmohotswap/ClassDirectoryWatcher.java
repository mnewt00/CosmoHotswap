package dev.austech.cosmohotswap;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.instrument.ClassDefinition;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.Method;
import java.net.URL;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Watches compiled class output directories (discovered automatically from each plugin's
 * {@code hotswap-agent.properties} {@code extraClasspath} or configured via {@code -Dcosmohotswap.watchDirs})
 * to dynamically load brand-new {@code .class} files into the matching Bukkit {@code PluginClassLoader}
 * and redefine modified classes even when JDWP did not push them.
 *
 * <p>Uses lightweight periodic filesystem scanning rather than macOS's 10-second {@code PollingWatchService}
 * so newly compiled commands, listeners, and modules are picked up within ~400ms on all OSes and JDKs.</p>
 */
public final class ClassDirectoryWatcher {

    private static final ClassDirectoryWatcher INSTANCE = new ClassDirectoryWatcher();

    private final ReloadCoordinator coordinator;
    private final Object lock = new Object();

    private final Map<ClassLoader, Boolean> registeredLoaders = new WeakHashMap<ClassLoader, Boolean>();
    private final Map<Path, WatchedDirectory> watchedDirectories = new LinkedHashMap<Path, WatchedDirectory>();

    private final AtomicBoolean pollerStarted = new AtomicBoolean(false);
    private final AtomicBoolean defineClassWarningLogged = new AtomicBoolean(false);

    private volatile Instrumentation instrumentation;
    private volatile ScheduledExecutorService poller;

    private static volatile Method findLoadedClassMethod;
    private static volatile Method defineClassMethod;
    private static volatile Method getPackageMethod;
    private static volatile Method definePackageMethod;
    private static volatile boolean reflectionInitAttempted;

    private ClassDirectoryWatcher() {
        this(ReloadCoordinator.getInstance());
    }

    ClassDirectoryWatcher(ReloadCoordinator coordinator) {
        this.coordinator = coordinator;
    }

    public static ClassDirectoryWatcher getInstance() {
        return INSTANCE;
    }

    public void setInstrumentation(Instrumentation instrumentation) {
        this.instrumentation = instrumentation;
    }

    /**
     * Registers a Bukkit {@code PluginClassLoader} on first observation, discovers any
     * {@code extraClasspath} directories from its {@code hotswap-agent.properties} (and any
     * global {@code watchDirs}), and starts the background poller if directories are present.
     */
    public void registerPluginClassLoader(ClassLoader classLoader) {
        if (classLoader == null || !coordinator.getConfig().isWatchEnabled()) {
            return;
        }

        boolean isNew;
        synchronized (lock) {
            isNew = !registeredLoaders.containsKey(classLoader);
            if (isNew) {
                registeredLoaders.put(classLoader, Boolean.TRUE);
            }
        }
        if (!isNew) {
            return;
        }

        // Perform resource lookup and baseline directory scan asynchronously off the classloading thread
        // to avoid blocking ClassLoader locks during ClassFileTransformer#transform.
        getOrCreatePoller().execute(() -> initClassLoaderWatchDirs(classLoader));
    }

    void initClassLoaderWatchDirs(ClassLoader classLoader) {
        // Register any globally configured watchDirs
        for (String dir : coordinator.getConfig().getWatchDirs()) {
            addWatchDirectory(dir, classLoader);
        }

        // Discover extraClasspath directories from all hotswap-agent.properties visible to this plugin
        for (String dir : readExtraClasspathFromClassLoader(classLoader)) {
            addWatchDirectory(dir, classLoader);
        }
    }

    /**
     * Explicitly adds a compiled classes directory to watch (takes an initial baseline snapshot
     * so pre-existing classes are not needlessly reloaded on startup).
     */
    public void addWatchDirectory(String rawPath, ClassLoader defaultClassLoader) {
        if (rawPath == null || rawPath.trim().isEmpty()) {
            return;
        }
        try {
            File file = new File(rawPath.trim()).getCanonicalFile();
            if (!file.isDirectory()) {
                HotswapLog.debug("Skipping non-directory watch path: " + file.getAbsolutePath());
                return;
            }
            Path root = file.toPath();
            boolean added = false;
            synchronized (lock) {
                WatchedDirectory existing = watchedDirectories.get(root);
                if (existing == null) {
                    WatchedDirectory watched = new WatchedDirectory(root, defaultClassLoader);
                    watched.baseline(scanDirectory(root));
                    watchedDirectories.put(root, watched);
                    added = true;
                } else if (defaultClassLoader != null) {
                    existing.addHintLoader(defaultClassLoader);
                }
            }
            if (added) {
                HotswapLog.info("Watching classes directory for new/updated classes: " + root);
                ensurePollerStarted();
            }
        } catch (Throwable t) {
            HotswapLog.debug("Could not register watch directory '" + rawPath + "': " + t.getMessage());
        }
    }

    /**
     * Performs a single scan pass across all watched directories (package-private for deterministic unit tests).
     */
    void pollOnce() {
        List<WatchedDirectory> dirs;
        List<ClassLoader> loadersSnapshot;
        synchronized (lock) {
            if (watchedDirectories.isEmpty()) {
                return;
            }
            dirs = new ArrayList<WatchedDirectory>(watchedDirectories.values());
            loadersSnapshot = new ArrayList<ClassLoader>(registeredLoaders.keySet());
        }

        for (WatchedDirectory dir : dirs) {
            try {
                pollDirectory(dir, loadersSnapshot);
            } catch (Throwable t) {
                HotswapLog.debug("Error polling watch directory " + dir.root + ": " + t.getMessage());
            }
        }
    }

    private void pollDirectory(WatchedDirectory dir, List<ClassLoader> allLoaders) throws IOException {
        Map<Path, FileStamp> current = scanDirectory(dir.root);
        List<PendingClassFile> newlyCreated = new ArrayList<PendingClassFile>();
        List<PendingClassFile> modified = new ArrayList<PendingClassFile>();

        synchronized (dir) {
            for (Map.Entry<Path, FileStamp> entry : current.entrySet()) {
                Path file = entry.getKey();
                FileStamp stamp = entry.getValue();
                FileStamp previous = dir.knownFiles.get(file);

                if (previous == null) {
                    byte[] bytes = readValidClassBytes(file);
                    if (bytes == null) {
                        // File is still being written by compiler; pick it up on the next poll
                        continue;
                    }
                    dir.knownFiles.put(file, stamp);
                    String className = toClassName(dir.root, file);
                    if (className != null) {
                        newlyCreated.add(new PendingClassFile(className, bytes));
                    }
                } else if (!previous.equals(stamp)) {
                    byte[] bytes = readValidClassBytes(file);
                    if (bytes == null) {
                        continue;
                    }
                    dir.knownFiles.put(file, stamp);
                    String className = toClassName(dir.root, file);
                    if (className != null) {
                        modified.add(new PendingClassFile(className, bytes));
                    }
                }
            }

            // Clean up deleted files from baseline so re-creating them later is detected as new
            Iterator<Path> it = dir.knownFiles.keySet().iterator();
            while (it.hasNext()) {
                if (!current.containsKey(it.next())) {
                    it.remove();
                }
            }
        }

        if (!newlyCreated.isEmpty()) {
            processNewOrUnloadedClasses(dir, newlyCreated, allLoaders);
        }
        if (!modified.isEmpty()) {
            processModifiedClasses(dir, modified, allLoaders);
        }
    }

    private void processNewOrUnloadedClasses(
            WatchedDirectory dir,
            List<PendingClassFile> candidates,
            List<ClassLoader> allLoaders
    ) {
        // Multi-pass loading so interdependent new classes (e.g. SubClass extends NewBaseClass) link cleanly
        List<PendingClassFile> remaining = new ArrayList<PendingClassFile>(candidates);
        List<PendingClassFile> toRedefine = new ArrayList<PendingClassFile>();
        Map<PendingClassFile, Throwable> lastErrors = new LinkedHashMap<PendingClassFile, Throwable>();

        boolean madeProgress = true;
        while (!remaining.isEmpty() && madeProgress) {
            madeProgress = false;
            Iterator<PendingClassFile> it = remaining.iterator();
            while (it.hasNext()) {
                PendingClassFile cf = it.next();
                ClassLoader targetLoader = resolveTargetClassLoader(cf.className, dir, allLoaders);
                if (targetLoader == null) {
                    it.remove();
                    continue;
                }

                Class<?> alreadyLoaded = findLoadedClass(targetLoader, cf.className);
                if (alreadyLoaded != null) {
                    toRedefine.add(cf);
                    it.remove();
                    madeProgress = true;
                    continue;
                }

                try {
                    Class<?> defined = defineOrLoadNewClass(targetLoader, cf.className, cf.bytes);
                    if (defined != null) {
                        it.remove();
                        lastErrors.remove(cf);
                        madeProgress = true;
                        coordinator.enqueueCreated(targetLoader, defined);
                    }
                } catch (LinkageError le) {
                    // May depend on another brand-new class in this same batch; retry in next pass
                    lastErrors.put(cf, le);
                } catch (Throwable t) {
                    HotswapLog.warning("Failed to load new class " + cf.className, t);
                    it.remove();
                    lastErrors.remove(cf);
                }
            }
        }

        for (Map.Entry<PendingClassFile, Throwable> failed : lastErrors.entrySet()) {
            HotswapLog.warning("Failed to define new class " + failed.getKey().className, failed.getValue());
        }

        if (!toRedefine.isEmpty()) {
            processModifiedClasses(dir, toRedefine, allLoaders);
        }
    }

    private void processModifiedClasses(
            WatchedDirectory dir,
            List<PendingClassFile> candidates,
            List<ClassLoader> allLoaders
    ) {
        List<PendingClassFile> unloaded = new ArrayList<PendingClassFile>();
        List<ClassDefinition> definitions = new ArrayList<ClassDefinition>();
        long recentWindowMs = Math.max(500L, coordinator.getConfig().getDelayMs() * 3L);

        for (PendingClassFile cf : candidates) {
            ClassLoader targetLoader = resolveTargetClassLoader(cf.className, dir, allLoaders);
            if (targetLoader == null) {
                continue;
            }

            Class<?> loaded = findLoadedClass(targetLoader, cf.className);
            if (loaded == null) {
                // Class existed on disk at startup (outside plugin JAR) and was never loaded yet -> treat as newly created!
                unloaded.add(cf);
                continue;
            }

            // If IntelliJ JDWP or HotswapAgent just redefined this class, don't redefine it a second time
            if (coordinator.wasRecentlyRedefined(loaded, recentWindowMs)) {
                continue;
            }

            if (instrumentation != null) {
                definitions.add(new ClassDefinition(loaded, cf.bytes));
            }
        }

        if (!unloaded.isEmpty()) {
            processNewOrUnloadedClasses(dir, unloaded, allLoaders);
        }

        if (!definitions.isEmpty() && instrumentation != null) {
            try {
                instrumentation.redefineClasses(definitions.toArray(new ClassDefinition[0]));
            } catch (Throwable t) {
                // Fall back to redefining one-by-one so a single incompatible class doesn't block the rest
                for (ClassDefinition def : definitions) {
                    try {
                        instrumentation.redefineClasses(def);
                    } catch (Throwable singleErr) {
                        HotswapLog.warning("Failed to redefine " + def.getDefinitionClass().getName()
                                + " from watch dir: " + singleErr.getMessage());
                    }
                }
            }
        }
    }

    private ClassLoader resolveTargetClassLoader(
            String className,
            WatchedDirectory dir,
            List<ClassLoader> allLoaders
    ) {
        String pkg = packageOf(className);
        ClassLoader bestMatch = null;
        int bestLength = -1;

        for (ClassLoader cl : allLoaders) {
            Object plugin = PluginClassLoaderSupport.resolveOwningPlugin(cl, null);
            if (plugin == null || !PluginClassLoaderSupport.isPluginEnabled(plugin)) {
                continue;
            }
            Package pluginPkg = plugin.getClass().getPackage();
            if (pluginPkg == null) {
                continue;
            }
            String pluginPkgName = pluginPkg.getName();
            if (isInPackage(pkg, pluginPkgName) && pluginPkgName.length() > bestLength) {
                bestLength = pluginPkgName.length();
                bestMatch = cl;
            }
        }

        if (bestMatch != null) {
            return bestMatch;
        }

        // Fall back to a hint classloader that registered this watch directory (if enabled)
        for (ClassLoader hint : dir.getHintLoaders()) {
            Object plugin = PluginClassLoaderSupport.resolveOwningPlugin(hint, null);
            if (plugin != null && PluginClassLoaderSupport.isPluginEnabled(plugin)) {
                return hint;
            }
        }
        return null;
    }

    private Class<?> defineOrLoadNewClass(ClassLoader targetLoader, String className, byte[] bytes) throws Exception {
        ensureReflectionInitialized();
        if (defineClassMethod == null) {
            if (defineClassWarningLogged.compareAndSet(false, true)) {
                HotswapLog.warning("Cannot define new classes dynamically: ClassLoader#defineClass is inaccessible. "
                        + "On Java 17+, add --add-opens java.base/java.lang=ALL-UNNAMED to server VM options.");
            }
            return null;
        }

        Object ownerPlugin = PluginClassLoaderSupport.resolveOwningPlugin(targetLoader, null);
        ProtectionDomain pd = ownerPlugin != null ? ownerPlugin.getClass().getProtectionDomain() : null;

        ensurePackageDefined(targetLoader, className);

        Class<?> defined = (Class<?>) defineClassMethod.invoke(
                targetLoader,
                className,
                bytes,
                Integer.valueOf(0),
                Integer.valueOf(bytes.length),
                pd
        );

        // Register into Spigot PluginClassLoader#classes (and JavaPluginLoader#classes if present)
        // so other classes in the plugin and dependent plugins can resolve this new class immediately.
        registerInSpigotPluginClassCaches(targetLoader, className, defined);
        return defined;
    }

    @SuppressWarnings("unchecked")
    private static void registerInSpigotPluginClassCaches(
            ClassLoader targetLoader,
            String className,
            Class<?> definedClass
    ) {
        try {
            Object localClasses = PluginClassLoaderSupport.readFieldValue(targetLoader, "classes");
            if (localClasses instanceof Map) {
                ((Map<String, Class<?>>) localClasses).put(className, definedClass);
            }
        } catch (Throwable ignored) {
            // Optional cache
        }

        try {
            Object pluginLoader = PluginClassLoaderSupport.readFieldValue(targetLoader, "loader");
            if (pluginLoader != null) {
                Object globalClasses = PluginClassLoaderSupport.readFieldValue(pluginLoader, "classes");
                if (globalClasses instanceof Map) {
                    ((Map<String, Class<?>>) globalClasses).put(className, definedClass);
                }
            }
        } catch (Throwable ignored) {
            // Optional cache
        }
    }

    private static Class<?> findLoadedClass(ClassLoader loader, String className) {
        ensureReflectionInitialized();
        if (findLoadedClassMethod == null) {
            return null;
        }
        try {
            return (Class<?>) findLoadedClassMethod.invoke(loader, className);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void ensureReflectionInitialized() {
        if (reflectionInitAttempted) {
            return;
        }
        synchronized (ClassDirectoryWatcher.class) {
            if (reflectionInitAttempted) {
                return;
            }
            reflectionInitAttempted = true;
            try {
                Method find = ClassLoader.class.getDeclaredMethod("findLoadedClass", String.class);
                find.setAccessible(true);
                findLoadedClassMethod = find;
            } catch (Throwable t) {
                HotswapLog.debug("ClassLoader#findLoadedClass inaccessible: " + t.getMessage());
            }
            try {
                Method define = ClassLoader.class.getDeclaredMethod(
                        "defineClass", String.class, byte[].class, int.class, int.class, ProtectionDomain.class
                );
                define.setAccessible(true);
                defineClassMethod = define;
            } catch (Throwable t) {
                HotswapLog.debug("ClassLoader#defineClass inaccessible: " + t.getMessage());
            }
            try {
                Method getPkg = ClassLoader.class.getDeclaredMethod("getPackage", String.class);
                getPkg.setAccessible(true);
                getPackageMethod = getPkg;
                Method defPkg = ClassLoader.class.getDeclaredMethod(
                        "definePackage",
                        String.class, String.class, String.class, String.class,
                        String.class, String.class, String.class, URL.class
                );
                defPkg.setAccessible(true);
                definePackageMethod = defPkg;
            } catch (Throwable t) {
                HotswapLog.debug("ClassLoader#definePackage inaccessible: " + t.getMessage());
            }
        }
    }

    private static void ensurePackageDefined(ClassLoader loader, String className) {
        String pkgName = packageOf(className);
        if (pkgName.isEmpty() || getPackageMethod == null || definePackageMethod == null) {
            return;
        }
        try {
            Object existing = getPackageMethod.invoke(loader, pkgName);
            if (existing == null) {
                definePackageMethod.invoke(loader, pkgName, null, null, null, null, null, null, null);
            }
        } catch (Throwable ignored) {
            // Package may already be defined by a concurrent load or parent classloader
        }
    }

    private void ensurePollerStarted() {
        if (!pollerStarted.compareAndSet(false, true)) {
            return;
        }
        int interval = coordinator.getConfig().getWatchPollMs();
        getOrCreatePoller().scheduleWithFixedDelay(this::pollOnce, interval, interval, TimeUnit.MILLISECONDS);
    }

    private ScheduledExecutorService getOrCreatePoller() {
        ScheduledExecutorService existing = this.poller;
        if (existing != null) {
            return existing;
        }
        synchronized (this) {
            if (this.poller == null) {
                this.poller = Executors.newSingleThreadScheduledExecutor(new ThreadFactory() {
                    @Override
                    public Thread newThread(Runnable r) {
                        Thread t = new Thread(r, "CosmoHotswap-ClassWatcher");
                        t.setDaemon(true);
                        return t;
                    }
                });
            }
            return this.poller;
        }
    }

    private static List<String> readExtraClasspathFromClassLoader(ClassLoader classLoader) {
        Set<String> dirs = new LinkedHashSet<String>();
        // Inspect ALL hotswap-agent.properties URLs (parent classloader may hold CosmoHotswap's own
        // hotswap-agent.properties without extraClasspath, while the plugin JAR holds the plugin's copy).
        try {
            Enumeration<URL> resources = classLoader.getResources("hotswap-agent.properties");
            while (resources != null && resources.hasMoreElements()) {
                URL url = resources.nextElement();
                try (InputStream stream = url.openStream()) {
                    extractExtraClasspath(stream, dirs);
                } catch (Throwable ignored) {
                    // Ignore unreadable entry
                }
            }
        } catch (Throwable t) {
            HotswapLog.debug("Could not enumerate hotswap-agent.properties from " + classLoader + ": " + t.getMessage());
        }

        // Also check HotswapAgent external propertiesFilePath if configured
        try {
            Class<?> haClass = Class.forName("org.hotswap.agent.HotswapAgent");
            Object extPath = haClass.getMethod("getExternalPropertiesFile").invoke(null);
            if (extPath instanceof String && !((String) extPath).trim().isEmpty()) {
                File extFile = new File(((String) extPath).trim());
                if (extFile.isFile()) {
                    try (InputStream stream = new FileInputStream(extFile)) {
                        extractExtraClasspath(stream, dirs);
                    }
                }
            }
        } catch (Throwable ignored) {
            // HotswapAgent absent or no external properties file
        }

        return new ArrayList<String>(dirs);
    }

    private static void extractExtraClasspath(InputStream stream, Set<String> out) throws IOException {
        if (stream == null) {
            return;
        }
        Properties props = new Properties();
        props.load(stream);
        String extra = props.getProperty("extraClasspath");
        if (extra != null && !extra.trim().isEmpty()) {
            for (String part : extra.split("[;,]")) {
                String trimmed = part.trim();
                if (!trimmed.isEmpty()) {
                    out.add(trimmed);
                }
            }
        }
    }

    private static Map<Path, FileStamp> scanDirectory(Path root) throws IOException {
        if (!Files.isDirectory(root)) {
            return Collections.emptyMap();
        }
        final Map<Path, FileStamp> found = new HashMap<Path, FileStamp>();
        Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (attrs.isRegularFile()) {
                    String name = file.getFileName().toString();
                    if (name.endsWith(".class")
                            && !name.equals("package-info.class")
                            && !name.equals("module-info.class")) {
                        found.put(file, new FileStamp(attrs.lastModifiedTime().toMillis(), attrs.size()));
                    }
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException exc) {
                return FileVisitResult.CONTINUE;
            }
        });
        return found;
    }

    private static byte[] readValidClassBytes(Path file) {
        try {
            byte[] bytes = Files.readAllBytes(file);
            // Verify standard JVM classfile magic 0xCAFEBABE so we never read a partially written file
            if (bytes.length < 10
                    || (bytes[0] & 0xFF) != 0xCA
                    || (bytes[1] & 0xFF) != 0xFE
                    || (bytes[2] & 0xFF) != 0xBA
                    || (bytes[3] & 0xFF) != 0xBE) {
                return null;
            }
            return bytes;
        } catch (IOException ignored) {
            return null;
        }
    }

    private static String toClassName(Path root, Path classFile) {
        Path rel = root.relativize(classFile);
        String raw = rel.toString().replace(File.separatorChar, '/');
        if (!raw.endsWith(".class")) {
            return null;
        }
        return raw.substring(0, raw.length() - 6).replace('/', '.');
    }

    private static String packageOf(String className) {
        int lastDot = className.lastIndexOf('.');
        return lastDot >= 0 ? className.substring(0, lastDot) : "";
    }

    private static boolean isInPackage(String pkg, String basePackage) {
        return pkg.equals(basePackage) || pkg.startsWith(basePackage + ".");
    }

    private static final class WatchedDirectory {
        final Path root;
        final Map<Path, FileStamp> knownFiles = new HashMap<Path, FileStamp>();
        private final Map<ClassLoader, Boolean> hintLoaders = new WeakHashMap<ClassLoader, Boolean>();

        WatchedDirectory(Path root, ClassLoader initialHint) {
            this.root = root;
            if (initialHint != null) {
                hintLoaders.put(initialHint, Boolean.TRUE);
            }
        }

        synchronized void baseline(Map<Path, FileStamp> initial) {
            knownFiles.clear();
            knownFiles.putAll(initial);
        }

        synchronized void addHintLoader(ClassLoader loader) {
            hintLoaders.put(loader, Boolean.TRUE);
        }

        synchronized Set<ClassLoader> getHintLoaders() {
            return new LinkedHashSet<ClassLoader>(hintLoaders.keySet());
        }
    }

    private static final class FileStamp {
        final long lastModifiedMillis;
        final long size;

        FileStamp(long lastModifiedMillis, long size) {
            this.lastModifiedMillis = lastModifiedMillis;
            this.size = size;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof FileStamp)) return false;
            FileStamp that = (FileStamp) other;
            return this.lastModifiedMillis == that.lastModifiedMillis && this.size == that.size;
        }

        @Override
        public int hashCode() {
            return Long.hashCode(lastModifiedMillis) * 31 + Long.hashCode(size);
        }
    }

    private static final class PendingClassFile {
        final String className;
        final byte[] bytes;

        PendingClassFile(String className, byte[] bytes) {
            this.className = className;
            this.bytes = bytes;
        }
    }
}
