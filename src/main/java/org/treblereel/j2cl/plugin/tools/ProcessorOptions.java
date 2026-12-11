package org.treblereel.j2cl.plugin.tools;

import java.io.File;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;

import javax.annotation.processing.Processor;

/**
 * The options annotation processors read: what they declare in {@link Processor#getSupportedOptions()}. Only those
 * processor arguments can change their output, so only those count toward the cache key of the modules that run
 * them. A processor that reads an option without declaring it isn't covered (javac warns about such options).
 *
 * @param all  the processors couldn't be inspected: every argument counts
 * @param keys the declared option names, when not {@code all}
 */
public record ProcessorOptions(boolean all, Set<String> keys) {

    public static final ProcessorOptions NONE = new ProcessorOptions(false, Set.of());
    public static final ProcessorOptions ALL = new ProcessorOptions(true, Set.of());

    private static final Map<String, ProcessorOptions> CACHE = new ConcurrentHashMap<>();

    public ProcessorOptions {
        keys = all ? Set.of() : Set.copyOf(keys);
    }

    public ProcessorOptions plus(ProcessorOptions other) {
        if (all || other.all) {
            return ALL;
        }
        if (other.keys.isEmpty()) {
            return this;
        }
        if (keys.isEmpty()) {
            return other;
        }
        Set<String> union = new TreeSet<>(keys);
        union.addAll(other.keys);
        return new ProcessorOptions(false, union);
    }

    /** The arguments these options select: every argument when {@code all}. */
    public Map<String, String> select(Map<String, String> arguments) {
        if (all) {
            return new java.util.TreeMap<>(arguments);
        }
        Map<String, String> selected = new java.util.TreeMap<>();
        arguments.forEach((key, value) -> {
            if (keys.contains(key)) {
                selected.put(key, value);
            }
        });
        return selected;
    }

    /** Whether these options can read any of the given keys. */
    public boolean readsAny(Collection<String> names) {
        if (all) {
            return !names.isEmpty();
        }
        return names.stream().anyMatch(keys::contains);
    }

    /**
     * The options the given processors declare.
     *
     * @param names     the processor classes named explicitly
     * @param processorPath the processor path: the jars or directories whose service files declare more processors
     * @param classpath more of the processors' own classpath, used only to load them
     */
    public static ProcessorOptions of(Collection<String> names, List<File> processorPath, List<File> classpath) {
        Set<String> processors = new LinkedHashSet<>(names);
        for (File file : processorPath) {
            processors.addAll(ServiceFileReader.processorsIn(file));
        }
        if (processors.isEmpty()) {
            return NONE;
        }
        List<File> loaderPath = new ArrayList<>(processorPath);
        classpath.stream().filter(file -> !loaderPath.contains(file)).forEach(loaderPath::add);
        String key = new TreeSet<>(processors) + "\n" + loaderPath.stream().map(ProcessorOptions::version).toList();
        return CACHE.computeIfAbsent(key, ignored -> load(processors, loaderPath));
    }

    private static String version(File file) {
        return file.getAbsolutePath() + ':' + file.length() + ':' + file.lastModified();
    }

    private static ProcessorOptions load(Set<String> processors, List<File> loaderPath) {
        List<URL> urls = new ArrayList<>();
        for (File file : loaderPath) {
            if (!file.exists()) {
                continue;
            }
            try {
                urls.add(file.toURI().toURL());
            } catch (MalformedURLException e) {
                return ALL;
            }
        }
        Thread thread = Thread.currentThread();
        ClassLoader previous = thread.getContextClassLoader();
        try (URLClassLoader loader = new URLClassLoader(urls.toArray(URL[]::new),
                ClassLoader.getPlatformClassLoader())) {
            thread.setContextClassLoader(loader);
            Set<String> keys = new TreeSet<>();
            for (String name : processors) {
                Class<?> type = Class.forName(name, true, loader);
                Processor processor = (Processor) type.getDeclaredConstructor().newInstance();
                Set<String> supported = processor.getSupportedOptions();
                if (supported == null) {
                    return ALL;
                }
                keys.addAll(supported);
            }
            return new ProcessorOptions(false, keys);
        } catch (Throwable e) {
            // Not loadable here (not built yet, missing classes, a failing constructor): assume it reads everything.
            return ALL;
        } finally {
            thread.setContextClassLoader(previous);
        }
    }
}
