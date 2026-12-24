package weft.skript.compile;

import java.util.Set;

/** The classes of Skript whose work the code does itself. Their sums are in the table, like those of the changed classes. */
public final class Known {

    /** The only version of Skript for which this was written. */
    public static final String VERSION = "2.14.3";

    private static final Set<String> CLASSES = Set.of(
        "ch.njol.skript.sections.SecConditional", "ch.njol.skript.sections.SecLoop", "ch.njol.skript.effects.EffExit", "ch.njol.skript.effects.EffContinue",
        "ch.njol.skript.effects.EffReturn", "ch.njol.skript.effects.EffChange", "ch.njol.skript.lang.function.EffFunctionCall",
        "ch.njol.skript.lang.Variable", "ch.njol.skript.lang.VariableString", "ch.njol.skript.lang.LiteralString",
        "ch.njol.skript.lang.util.SimpleLiteral", "ch.njol.skript.lang.util.ConvertedLiteral", "ch.njol.skript.lang.simplification.SimplifiedLiteral",
        "ch.njol.skript.lang.util.ConvertedExpression", "ch.njol.skript.lang.util.ConvertedKeyProviderExpression",
        "org.skriptlang.skript.common.properties.expressions.PropExprWXYZ", "org.skriptlang.skript.common.properties.expressions.PropExprName",
        "ch.njol.skript.expressions.ExprLocationOf", "ch.njol.skript.expressions.ExprEventExpression", "ch.njol.skript.expressions.base.EventValueExpression",
        "ch.njol.skript.expressions.ExprEntity", "ch.njol.skript.expressions.ExprLoopValue", "ch.njol.skript.expressions.ExprDefaultValue",
        "ch.njol.skript.expressions.ExprTernary", "ch.njol.skript.expressions.ExprTimes", "ch.njol.skript.expressions.arithmetic.ExprArithmetic", "ch.njol.skript.expressions.ExprNow",
        "ch.njol.skript.lang.function.ExprFunctionCall", "ch.njol.skript.lang.function.ScriptFunction",
        "org.skriptlang.skript.lang.condition.CompoundConditional", "ch.njol.skript.conditions.CondCompare", "ch.njol.skript.conditions.CondIsSet",
        "ch.njol.skript.expressions.ExprAttacker", "ch.njol.skript.expressions.ExprAttacked", "ch.njol.skript.expressions.ExprFinalDamage", "ch.njol.skript.expressions.ExprDamage",
        "ch.njol.skript.expressions.ExprHealth", "ch.njol.skript.expressions.ExprWorld", "ch.njol.skript.expressions.ExprBlock", "ch.njol.skript.expressions.ExprDistance",
        "ch.njol.skript.expressions.ExprDifference", "ch.njol.skript.conditions.CondCancelled", "ch.njol.skript.conditions.CondChance", "ch.njol.skript.conditions.CondPermission");

    /** What those are made of. */
    private static final Set<String> BEHIND = Set.of(
        "ch.njol.skript.lang.TriggerItem", "ch.njol.skript.lang.TriggerSection", "ch.njol.skript.lang.Trigger", "ch.njol.skript.lang.ReturnableTrigger", "ch.njol.skript.lang.Effect",
        "ch.njol.skript.lang.Condition", "ch.njol.skript.lang.LoopSection", "ch.njol.skript.lang.util.SimpleExpression", "ch.njol.skript.expressions.base.PropertyExpression",
        "ch.njol.skript.expressions.base.SimplePropertyExpression", "ch.njol.skript.expressions.base.WrapperExpression", "ch.njol.skript.conditions.base.PropertyCondition",
        "ch.njol.skript.expressions.arithmetic.ArithmeticChain", "ch.njol.skript.expressions.arithmetic.ArithmeticExpressionInfo",
        "ch.njol.skript.lang.function.Function", "org.skriptlang.skript.common.function.FunctionReference", "ch.njol.skript.lang.function.JavaFunction", "ch.njol.skript.lang.function.SimpleJavaFunction", "ch.njol.skript.lang.function.Parameter",
        "org.skriptlang.skript.common.function.Parameter", "org.skriptlang.skript.common.function.ScriptParameter", "org.skriptlang.skript.common.function.DefaultFunctionImpl",
        "ch.njol.skript.classes.data.DefaultFunctions", "ch.njol.skript.classes.data.DefaultComparators$1", "ch.njol.skript.classes.data.DefaultComparators$21", "org.skriptlang.skript.lang.condition.Conditional", "ch.njol.skript.lang.KeyProviderExpression",
        // what a look at a part of a script relies on
        "ch.njol.skript.expressions.ExprYawPitch", "ch.njol.skript.expressions.ExprUUID", "ch.njol.skript.expressions.ExprWorld", "ch.njol.skript.expressions.ExprDistance", "ch.njol.skript.expressions.ExprBlock",
        "ch.njol.skript.expressions.ExprTimes", "ch.njol.skript.expressions.ExprDirection", "ch.njol.skript.util.Direction", "ch.njol.skript.util.Direction$1", "ch.njol.skript.literals.LitAt",
        "ch.njol.skript.conditions.CondIsOnGround", "ch.njol.skript.conditions.CondIsSneaking", "ch.njol.skript.conditions.CondIsSprinting", "ch.njol.skript.classes.data.DefaultOperations",
        "ch.njol.skript.entity.SimpleEntityData", "ch.njol.skript.events.EvtMove", "ch.njol.skript.expressions.ExprEntities", "ch.njol.skript.expressions.ExprInventory", "ch.njol.skript.expressions.ExprItemsIn",
        "ch.njol.skript.expressions.ExprArmorSlot", "ch.njol.skript.expressions.ExprTool", "ch.njol.skript.expressions.ExprLore", "org.skriptlang.skript.common.properties.conditions.PropCondContains", "ch.njol.skript.aliases.ItemType",
        "ch.njol.skript.aliases.ItemData", "ch.njol.skript.util.slot.InventorySlot", "ch.njol.skript.util.slot.EquipmentSlot", "ch.njol.skript.classes.data.DefaultComparators",
        // what the parts that are code themselves rely on
        "ch.njol.skript.bukkitutil.HealthUtils", "org.skriptlang.skript.lang.arithmetic.DifferenceInfo");


    private Known() {
    }

    static boolean is(final String name) {
        return CLASSES.contains(name);
    }

    /** All names, as paths. */
    public static Set<String> paths() {
        final Set<String> out = new java.util.TreeSet<>();
        CLASSES.forEach(name -> out.add(name.replace('.', '/')));
        BEHIND.forEach(name -> out.add(name.replace('.', '/')));
        return out;
    }
}
