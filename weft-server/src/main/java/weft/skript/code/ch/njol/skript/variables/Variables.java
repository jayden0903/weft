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
import weft.skript.Changes;
import weft.skript.Immutable;
import weft.skript.Name;
import weft.skript.Names;
import weft.skript.PerClass;
import weft.skript.Place;
import weft.skript.SaveWait;
import weft.skript.SkriptPatches;
import weft.skript.compile.Code;
import weft.skript.compile.Still;
import weft.skript.code.ch.njol.skript.classes.ClassInfo;
import weft.skript.code.ch.njol.skript.registrations.Classes;
import weft.skript.code.ch.njol.skript.util.Date;
import weft.skript.code.org.skriptlang.skript.lang.converter.Converters;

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

    /** The same for a date, null: not known yet. */
    @Add
    private static Boolean weft$datesLater;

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
        final Object now = weft$now(name);
        if (now != Place.GONE && (!Weft.VERIFY || weft$isNow(name, now))) {
            return now;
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

    /** The value of a global variable that was found before, without a lock; {@link Place#GONE} if it has to be looked for. */
    @Add
    private static Object weft$now(final Name name) {
        final Place place = name.place;
        // Skript's own way takes a change out of the queue before it is made
        return place != null && name.single && SkriptPatches.READS.on() && SkriptPatches.QUEUE.enabled() && changeQueue.isEmpty() ? place.now() : Place.GONE;
    }

    @Add
    private static boolean weft$isNow(final Name name, final Object now) {
        if (weft$getVariable(name.shown, null, false) == now) {
            Verify.check("skript.reads", true, () -> name.shown);
            return true;
        }
        // another thread may have written in between, and more than once: nobody can while this lock is held
        variablesLock.readLock().lock();
        try {
            final Object own = weft$getVariable(name.shown, null, false);
            final Object again = weft$now(name);
            // changes that came to wait meanwhile, or an entry that went, end what was known
            Verify.check("skript.reads", own == again || again == Place.GONE, () -> name.shown + ": " + now + ", then " + again + ", Skript has " + own);
        } finally {
            variablesLock.readLock().unlock();
        }
        return true;
    }

    /** Where changes of this variable or list are counted, null if there are too many already. */
    @Add
    public static Changes weft$changes(final Name name) {
        variablesLock.readLock().lock();
        try {
            return variables.weft$changes(name);
        } finally {
            variablesLock.readLock().unlock();
        }
    }

    /** How many storages there were when {@link #weft$files} was worked out. */
    @Add
    private static int weft$storages = -1;
    @Add
    private static boolean weft$files;

    /**
     * Whether giving a variable the value that it has already does nothing. Skript would write the same line into its file
     * once more. That is all with the files that it writes by itself, but a database can have readers of its own.
     */
    @Add
    public static boolean weft$sameIsNothing() {
        final int storages = STORAGES.size();
        if (storages != weft$storages) {
            boolean files = true;
            for (final VariablesStorage storage : STORAGES) {
                files &= storage.getClass().getName().equals("ch.njol.skript.variables.FlatFileStorage");
            }
            weft$files = files;
            weft$storages = storages;
        }
        return weft$files;
    }

    /** Whether the tree has this value as well for a name whose value in the map it is. */
    @Add
    public static boolean weft$inTree(final Name name, final Object value) {
        if (!variables.weft$apart) {
            return true;
        }
        variablesLock.readLock().lock();
        try {
            return java.util.Objects.equals(variables.weft$inTree(name.parts), value);
        } finally {
            variablesLock.readLock().unlock();
        }
    }

    /** Whether the variable has this value already, or none if it is to be deleted. */
    @Add
    private static boolean weft$isSame(final Name name, final Object value) {
        if (!name.single || !SkriptPatches.SAME.on() || value != null && !Immutable.is(value.getClass())) {
            return false;
        }
        Object now = weft$now(name);
        if (now == Place.GONE) {
            if (!SkriptPatches.QUEUE.enabled()) {
                return false;
            }
            now = weft$get(name, null, false);
        }
        return (now == null ? value == null : now.equals(value)) && weft$sameIsNothing() && weft$inTree(name, value) && (!Weft.VERIFY || weft$isNow(name, now));
    }

    /** {@link #setVariable(String, Object, Event, boolean)} for a finished name. */
    @Add
    public static void weft$set(final Name name, final Object value, final Event event, final boolean local) {
        if (value != null && !Classes.weft$asIs(value.getClass())) {
            setVariable(name.shown, value, event, local);
        } else if (local) {
            weft$locals(event).weft$put(name.low, name.star, name.exact, name.parts, value);
        } else if (!Changes.waiting && weft$isSame(name, value)) {
            // else Skript would make those that wait
            return;
        } else if (weft$happens(name.shown, value) && variablesLock.writeLock().tryLock()) {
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

    /** Always true. */
    @Add
    private static boolean weft$happens(final String name, final Object value) {
        if (Weft.VERIFY && Code.isMain() && Still.isAsked()) {
            final Object now = weft$getVariable(name, null, false);
            if (!weft$sameIsNothing() || !java.util.Objects.equals(now, value) || value != null && !Immutable.is(value.getClass())) {
                Still.happens(name + ", " + value + " in place of " + now);
            }
        }
        return true;
    }

    /** Whether this event has local variables. */
    @Add
    public static boolean weft$hasLocals(final Event event) {
        return !localVariables.isEmpty() && localVariables.get(event) != null;
    }

    public static native VariablesMap removeLocals(Event event);

    /** Puts the value of a local variable that was kept elsewhere, null for none, where Skript looks for it. */
    @Add
    public static void weft$flush(final Event event, final Name name, final Object value) {
        final VariablesMap map = value == null ? localVariables.get(event) : weft$locals(event);
        if (map != null) {
            map.weft$put(name.low, name.star, name.exact, name.parts, value);
        }
    }

    /** What a variable has after it was given this value. */
    @Add
    public static Object weft$kept(final Object value) {
        return value == null || Classes.weft$asIs(value.getClass()) ? value : Converters.convert(value, Classes.getSuperClassInfo(value.getClass()).getSerializeAs());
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
        if (!local) {
            weft$happens(name, value);
        }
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
        final VariableChange change = SkriptPatches.QUEUE.enabled() ? new VariableChange(name, value) : null;
        // all at once, or two threads leave them with a different last value
        synchronized (weft$lastChange) {
            if (change == null) {
                weft$queueVariableChange(name, value);
            } else {
                changeQueue.add(change);
                weft$lastChange.put(name, change);
            }
            Changes.waiting = true;
        }
        if (change == null) {
            return;
        }
        // who has remembered a value asks again, and finds the queue
        variables.weft$wrote(Names.split(name));
    }

    /** Only under the write lock, like Skript's own. */
    @Replace
    static void processChangeQueue() {
        try {
            if (!SkriptPatches.QUEUE.enabled()) {
                weft$processChangeQueue();
            } else {
                weft$makeWaiting();
            }
        } finally {
            // also if a value cannot be saved
            synchronized (weft$lastChange) {
                Changes.waiting = !changeQueue.isEmpty();
            }
        }
    }

    @Add
    private static void weft$makeWaiting() {
        for (VariableChange change; (change = changeQueue.peek()) != null;) {
            try {
                variables.setVariable(change.name, change.value);
            } finally {
                // only now: who finds the queue empty reads values without a lock
                synchronized (weft$lastChange) {
                    changeQueue.poll();
                    // stays if there is a later one
                    weft$lastChange.remove(change.name, change);
                }
            }
            saveVariableChange(change.name, change.value);
        }
    }

    // --- saving

    @Replace
    private static void saveVariableChange(final String name, final Object value) {
        final Object later = value == null || !SkriptPatches.SAVE.on() ? null : weft$later(value);
        if (later == null) {
            weft$saveVariableChange(name, value);
            return;
        }
        if (name.startsWith("-")) {
            return;
        }
        final SerializedVariable variable = new SerializedVariable(name, null);
        variable.weft$raw = later;
        saveQueue.add(variable);
    }

    /** What another thread can turn into bytes at any time, null if there is nothing like that. */
    @Add
    private static Object weft$later(final Object value) {
        if (value.getClass() == Date.class) {
            if (weft$datesLater == null) {
                weft$datesLater = weft$saveLater(Date.class);
            }
            return weft$datesLater ? new Date(((Date) value).getTime()) : null;
        }
        return weft$saveLater(value.getClass()) ? value : null;
    }

    @Add
    private static boolean weft$saveLater(final Class<?> type) {
        final PerClass.Slot slot = weft$saveLater.get(type);
        final Object known = slot.value;
        if (known != null) {
            return known == Boolean.TRUE;
        }
        boolean later = false;
        if (Immutable.is(type) || type == Date.class) {
            final ClassInfo<?> info = Classes.getExactClassInfo(type);
            later = info != null && info.getSerializeAs() == null && info.getSerializer() != null
                && (type != Date.class || info.getSerializer().getClass().getClassLoader() == Classes.class.getClassLoader());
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
                if ((variable.weft$raw != null || variable.value == null) && storage instanceof final FlatFileStorage file && file.weft$counts(variable.weft$raw != null)) {
                    break;
                }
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
