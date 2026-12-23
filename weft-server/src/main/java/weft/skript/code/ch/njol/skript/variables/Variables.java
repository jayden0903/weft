package weft.skript.code.ch.njol.skript.variables;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReadWriteLock;
import org.bukkit.event.Event;
import weft.Verify;
import weft.Weft;
import weft.compat.ClassTemplate.Add;
import weft.compat.ClassTemplate.Replace;
import weft.skript.Immutable;
import weft.skript.Name;
import weft.skript.Names;
import weft.skript.PerClass;
import weft.skript.SaveWait;
import weft.skript.SkriptPatches;
import weft.skript.code.ch.njol.skript.classes.ClassInfo;
import weft.skript.code.ch.njol.skript.registrations.Classes;

public class Variables {

    static class VariableChange {
        String name;
        Object value;

        VariableChange(final String name, final Object value) {
        }
    }

    public static boolean caseInsensitiveVariables;
    static List<VariablesStorage> STORAGES;
    static ReadWriteLock variablesLock;
    static VariablesMap variables;
    private static Map<Event, VariablesMap> localVariables;
    static Queue<VariableChange> changeQueue;
    static BlockingQueue<SerializedVariable> saveQueue;
    private static volatile boolean closed;
    private static Thread saveThread;

    /** The last change of each variable in the queue. Written together with the queue, under its own lock. */
    @Add
    private static final ConcurrentHashMap<String, VariableChange> weft$lastChange = new ConcurrentHashMap<>();
    /** true: values of this class never change and Skript saves them as they are, so any thread can do it. */
    @Add
    private static final PerClass weft$saveLater = new PerClass();

    private static native void weft$setVariable(String name, Object value, Event event, boolean local);

    private static native Object weft$getVariable(String name, Event event, boolean local);

    private static native void weft$queueVariableChange(String name, Object value);

    private static native void weft$processChangeQueue();

    private static native void weft$saveVariableChange(String name, Object value);

    private static native void weft$lambda$static$5();

    private static native void weft$close();

    // --- reading, and the queue of changes that have to wait for the lock

    @Replace
    public static Object getVariable(final String name, final Event event, final boolean local) {
        if (local || !SkriptPatches.QUEUE.on()) {
            final Object value = weft$getVariable(name, event, local);
            if (!local && value instanceof Map && SkriptPatches.NAMES.enabled()) {
                variablesLock.readLock().lock();
                try {
                    variables.weft$changed(Names.split(caseInsensitiveVariables ? name.toLowerCase(Locale.ENGLISH) : name));
                } finally {
                    variablesLock.readLock().unlock();
                }
            }
            return value;
        }
        final String n = caseInsensitiveVariables ? name.toLowerCase(Locale.ENGLISH) : name;
        variablesLock.readLock().lock();
        try {
            if (!changeQueue.isEmpty()) {
                final VariableChange change = weft$lastChange(n);
                if (change != null) {
                    return change.value;
                }
            }
            final Object value = variables.getVariable(n);
            if (value instanceof Map) {
                // somebody gets a list who may take something out of it, although nobody should
                variables.weft$changed(Names.split(n));
            }
            return value;
        } finally {
            variablesLock.readLock().unlock();
        }
    }

    /** {@link #getVariable} for a finished name. */
    @Add
    public static Object weft$get(final Name name, final Event event, final boolean local) {
        if (local) {
            final VariablesMap map = localVariables.get(event);
            return map == null ? null : map.weft$get(name);
        }
        if (!SkriptPatches.QUEUE.enabled()) {
            return weft$getVariable(name.shown, event, false);
        }
        variablesLock.readLock().lock();
        try {
            if (!changeQueue.isEmpty()) {
                final VariableChange change = weft$lastChange(name.low);
                if (change != null) {
                    return change.value;
                }
            }
            return variables.weft$getGlobal(name);
        } finally {
            variablesLock.readLock().unlock();
        }
    }

    /** {@link #setVariable(String, Object, Event, boolean)} for a finished name. */
    @Add
    public static void weft$set(final Name name, final Object value, final Event event, final boolean local) {
        if (value != null && !Classes.weft$asIs(value.getClass())) {
            setVariable(name.shown, value, event, local);
        } else if (local) {
            weft$locals(event).weft$put(name.low, name.star, name.exact, name.parts, value);
        } else if (variablesLock.writeLock().tryLock()) {
            try {
                if (!changeQueue.isEmpty()) {
                    processChangeQueue();
                }
                variables.weft$setGlobal(name, value);
                saveVariableChange(name.low, value);
            } finally {
                variablesLock.writeLock().unlock();
            }
        } else {
            queueVariableChange(name.low, value);
        }
    }

    @Add
    private static VariablesMap weft$locals(final Event event) {
        VariablesMap map = localVariables.get(event);
        if (map == null) {
            map = localVariables.computeIfAbsent(event, e -> {
                final VariablesMap made = new VariablesMap();
                made.weft$treeLater = true;
                return made;
            });
        }
        return map;
    }

    @Replace
    public static void setVariable(final String name, final Object value, final Event event, final boolean local) {
        if (!local || event == null || !SkriptPatches.NAMES.on() || value != null && !Classes.weft$asIs(value.getClass())) {
            weft$setVariable(name, value, event, local);
            return;
        }
        weft$locals(event).setVariable(caseInsensitiveVariables ? name.toLowerCase(Locale.ENGLISH) : name, value);
    }

    private static native String[] weft$splitVariableName(String name);

    @Replace
    public static String[] splitVariableName(final String name) {
        if (!SkriptPatches.CACHES.on()) {
            return weft$splitVariableName(name);
        }
        final String[] parts = Names.split(name);
        if (Weft.VERIFY) {
            Verify.check("skript.cache", java.util.Arrays.equals(parts, weft$splitVariableName(name)), () -> "parts of " + name);
        }
        return parts;
    }

    @Add
    private static VariableChange weft$lastChange(final String name) {
        if (Weft.VERIFY) {
            synchronized (weft$lastChange) {
                VariableChange last = null;
                for (final VariableChange change : changeQueue) {
                    if (change.name.equals(name)) {
                        last = change;
                    }
                }
                Verify.check("skript.queue", last == weft$lastChange.get(name), () -> name);
            }
        }
        return weft$lastChange.get(name);
    }

    @Replace
    private static void queueVariableChange(final String name, final Object value) {
        if (!SkriptPatches.QUEUE.enabled()) {
            weft$queueVariableChange(name, value);
            return;
        }
        final VariableChange change = new VariableChange(name, value);
        // both at once, or two threads leave them with a different last value
        synchronized (weft$lastChange) {
            changeQueue.add(change);
            weft$lastChange.put(name, change);
        }
    }

    /** Only under the write lock, like Skript's own. */
    @Replace
    static void processChangeQueue() {
        if (!SkriptPatches.QUEUE.enabled()) {
            weft$processChangeQueue();
            return;
        }
        while (true) {
            final VariableChange change;
            synchronized (weft$lastChange) {
                change = changeQueue.poll();
                if (change != null) {
                    // stays if there is a later one
                    weft$lastChange.remove(change.name, change);
                }
            }
            if (change == null) {
                break;
            }
            variables.setVariable(change.name, change.value);
            saveVariableChange(change.name, change.value);
        }
    }

    // --- saving

    @Replace
    private static void saveVariableChange(final String name, final Object value) {
        if (value == null || !SkriptPatches.SAVE.on() || !weft$saveLater(value.getClass())) {
            weft$saveVariableChange(name, value);
            return;
        }
        if (name.startsWith("-")) {
            return;
        }
        final SerializedVariable variable = new SerializedVariable(name, null);
        variable.weft$raw = value;
        saveQueue.add(variable);
    }

    @Add
    private static boolean weft$saveLater(final Class<?> type) {
        final PerClass.Slot slot = weft$saveLater.get(type);
        final Object known = slot.value;
        if (known != null) {
            return known == Boolean.TRUE;
        }
        boolean later = false;
        if (Immutable.is(type)) {
            final ClassInfo<?> info = Classes.getExactClassInfo(type);
            later = info != null && info.getSerializeAs() == null && info.getSerializer() != null;
        }
        slot.value = later;
        return later;
    }

    /** What the save thread runs. */
    @Replace
    private static void lambda$static$5() {
        if (!SkriptPatches.SAVE.enabled()) {
            weft$lambda$static$5();
            return;
        }
        long lastChange = System.nanoTime();
        while (!closed) {
            final SerializedVariable next = saveQueue.peek();
            if (next != null) {
                try {
                    weft$save(next);
                } finally {
                    // only now, because close() takes an empty queue for saved
                    saveQueue.poll();
                }
            } else if (SaveWait.pause(lastChange)) {
                continue;
            } else {
                try {
                    weft$save(saveQueue.take());
                } catch (final InterruptedException e) {
                    continue;
                }
            }
            lastChange = System.nanoTime();
        }
    }

    @Add
    private static void weft$save(SerializedVariable variable) {
        for (final VariablesStorage storage : STORAGES) {
            if (storage.accept(variable.name)) {
                if (variable.weft$raw != null) {
                    variable = new SerializedVariable(variable.name, Classes.serialize(variable.weft$raw));
                }
                storage.save(variable);
                break;
            }
        }
    }

    @Replace
    public static void close() {
        weft$close();
        if (SkriptPatches.SAVE.enabled()) {
            // the change that the thread has just taken takes a little longer than before
            try {
                saveThread.join(1000L);
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
