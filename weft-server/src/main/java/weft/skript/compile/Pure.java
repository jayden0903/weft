package weft.skript.compile;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

/** Whether a part of a script can be asked twice without anybody noticing. */
final class Pure {

    private static final Set<String> NOT = Set.of("ExprNow", "ExprRandom", "ExprRandomNumber", "ExprRandomUUID", "ExprElement", "CondChance", "ExprInput", "ExprParse", "ExprRandomCharacter", "ExprRotate");

    private Pure() {
    }

    static boolean is(final Object part, final ClassLoader skript) {
        return look(part, skript, Collections.newSetFromMap(new IdentityHashMap<>()), true);
    }

    private static boolean look(final Object at, final ClassLoader skript, final Set<Object> seen, final boolean first) {
        if (at == null || !seen.add(at)) {
            return true;
        }
        final Class<?> type = at.getClass();
        final boolean[] pure = {true};
        // an array has the class loader of what is in it
        if (type.isArray() || type.getClassLoader() != skript) {
            if (at instanceof Object[] || at instanceof java.util.Collection || at instanceof java.util.Map) {
                Tree.children(at, child -> pure[0] &= look(child, skript, seen, false));
            }
            return pure[0] && !Tree.implementsInterface(type, "ch.njol.skript.lang.SyntaxElement");
        }
        final String name = type.getName().substring(type.getName().lastIndexOf('.') + 1);
        if (NOT.contains(name) || name.contains("Random") || name.contains("Sec") && !name.equals("SecLoop") && !name.equals("SecConditional")) {
            return false;
        }
        switch (name) {
            case "Variable" -> {
                return look(Tree.get(at, "name"), skript, seen, false);
            }
            case "ExprLoopValue" -> {
                return true;
            }
            case "FunctionReference" -> {
                final Object function = Tree.get(at, "cachedFunction");
                if (function == null || !arguments(Tree.get(at, "cachedArguments"), skript, seen)) {
                    return false;
                }
                if (!function.getClass().getName().endsWith(".ScriptFunction")) {
                    return !Tree.call(function, "getName").toString().contains("random");
                }
                return lines(Tree.get(Tree.get(function, "trigger"), "first"), skript, seen);
            }
            default -> {
            }
        }
        if (type.isHidden() || at instanceof Enum || !first && !Tree.implementsInterface(type, "ch.njol.skript.lang.Expression")
            && !Tree.implementsInterface(type, "org.skriptlang.skript.lang.condition.Conditional") && !type.getName().contains(".arithmetic.") && !type.isAnonymousClass()) {
            return true;
        }
        Tree.children(at, child -> pure[0] &= look(child, skript, seen, false));
        return pure[0];
    }

    private static boolean arguments(final Object given, final ClassLoader skript, final Set<Object> seen) {
        for (final Object argument : given == null ? java.util.List.of() : ((java.util.Map<?, ?>) given).values()) {
            if (!look(Tree.get(argument, "expression"), skript, seen, false)) {
                return false;
            }
        }
        return given != null;
    }

    /** Whether these lines of a function change nothing but local variables. */
    private static boolean lines(final Object first, final ClassLoader skript, final Set<Object> seen) {
        for (Object line = first; line != null; line = Tree.call(line, "getActualNext")) {
            if (!seen.add(line)) {
                return true;
            }
            final String name = line.getClass().getSimpleName();
            final boolean pure = switch (name) {
                case "EffReturn" -> look(Tree.get(line, "value"), skript, seen, false);
                case "EffExit", "EffContinue" -> true;
                case "SecConditional" -> look(Tree.get(line, "conditional"), skript, seen, false) && lines(Tree.get(line, "first"), skript, seen);
                case "SecLoop" -> look(Tree.get(line, "expression"), skript, seen, false) && lines(Tree.get(line, "first"), skript, seen);
                case "EffChange" -> Tree.get(line, "changed").getClass().getSimpleName().equals("Variable") && Tree.is(Tree.get(line, "changed"), "local")
                    && look(Tree.get(line, "changed"), skript, seen, false) && look(Tree.get(line, "changer"), skript, seen, false);
                default -> false;
            };
            if (!pure) {
                return false;
            }
        }
        return true;
    }
}
