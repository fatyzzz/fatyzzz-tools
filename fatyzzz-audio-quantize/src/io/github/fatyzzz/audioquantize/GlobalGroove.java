package io.github.fatyzzz.audioquantize;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.List;

/**
 * Hands an extracted groove to the global-groove mod (com.cimm.groove, a separate mod with no public API) the way
 * its Groove File tab's Browse does (Ui.java: State.addFiles(files), then setMode(FILE) when the source was Bitwig).
 * A file it has loaded already is removed first, so a re-extracted (overwritten) file is read again. Everything by
 * reflection: without global-groove (or with a version that changed these names) nothing happens.
 */
final class GlobalGroove {
    private GlobalGroove() {}

    private static final bml.api.Bml.Mod LOG = bml.api.Bml.mod(Options.MOD_ID);

    /** Selects file in global-groove's groove list. UI thread. False when global-groove isn't there or it failed. */
    static boolean select(Path file) {
        Class<?> state = stateClass();
        if (state == null) return false;
        try {
            Path abs = file.toAbsolutePath();
            List<?> loaded = (List<?>) call(state, "list");
            for (int i = loaded.size() - 1; i >= 0; i--) if (abs.equals(pathOf(loaded.get(i)))) call(state, "remove", i);
            call(state, "addFiles", List.of(abs));
            Object picked = call(state, "selected");
            if (picked == null || !abs.equals(pathOf(picked))) return false; // couldn't read it (its message says why)
            int bitwig = state.getDeclaredField("BITWIG").getInt(null), fileMode = state.getDeclaredField("FILE").getInt(null);
            Field mode = state.getDeclaredField("mode");
            mode.setAccessible(true);
            if (mode.getInt(null) == bitwig) call(state, "setMode", fileMode);
            return true;
        } catch (ReflectiveOperationException | RuntimeException e) {
            LOG.log("Couldn't select the groove in Global Groove", e);
            return false;
        }
    }

    /** State.Entry.path, absolute. */
    private static Path pathOf(Object entry) throws ReflectiveOperationException {
        Field f = entry.getClass().getDeclaredField("path");
        f.setAccessible(true);
        return ((Path) f.get(entry)).toAbsolutePath();
    }

    private static Class<?> stateClass() {
        for (ClassLoader l : new ClassLoader[] {GlobalGroove.class.getClassLoader(),
                Thread.currentThread().getContextClassLoader(), ClassLoader.getSystemClassLoader()}) {
            if (l == null) continue;
            try {
                return Class.forName("com.cimm.groove.State", true, l);
            } catch (ClassNotFoundException | LinkageError ignored) {
                // next loader
            }
        }
        return null;
    }

    private static Object call(Class<?> c, String name, Object... args) throws ReflectiveOperationException {
        for (Method m : c.getDeclaredMethods()) {
            if (!m.getName().equals(name) || m.getParameterCount() != args.length) continue;
            m.setAccessible(true);
            try {
                return m.invoke(null, args);
            } catch (java.lang.reflect.InvocationTargetException e) {
                if (e.getCause() instanceof RuntimeException r) throw r;
                throw e;
            }
        }
        throw new NoSuchMethodException("com.cimm.groove.State." + name);
    }
}
