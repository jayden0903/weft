package weft.skript;

/** Made by {@link PatchCheck} from the releases of Skript. See {@link weft.compat.ClassSum}. */
public final class Sums {

    /** The changed classes. */
    public static final String[] CHANGED = {
        "ch/njol/skript/SkriptEventHandler",
        "ch/njol/skript/entity/SimpleEntityData",
        "ch/njol/skript/lang/Variable",
        "ch/njol/skript/lang/VariableString",
        "ch/njol/skript/lang/function/ScriptFunction",
        "ch/njol/skript/registrations/Classes",
        "ch/njol/skript/variables/SerializedVariable",
        "ch/njol/skript/variables/Variables",
        "ch/njol/skript/variables/VariablesMap",
        "ch/njol/yggdrasil/Yggdrasil",
        "org/skriptlang/skript/lang/arithmetic/Arithmetics",
        "org/skriptlang/skript/lang/comparator/Comparators",
        "org/skriptlang/skript/lang/converter/Converters",
        "org/skriptlang/skript/lang/properties/PropertyBaseExpression",
    };

    private Sums() {
    }

    /** Every class that is changed or relied on, null for a version nobody has looked at. */
    public static String table(final String version) {
        return switch (version) {
            case "2.14.3" -> """
                8c57caeeeb677104 ch/njol/skript/SkriptEventHandler
                7b04937673bdc003 ch/njol/skript/classes/ClassInfo
                bbcdec09161e10a3 ch/njol/skript/classes/Parser
                14fec6193aab036b ch/njol/skript/classes/Serializer
                469dea1d8d35f4dd ch/njol/skript/entity/SimpleEntityData
                c93d692fa4ab1594 ch/njol/skript/entity/SimpleEntityData$SimpleEntityDataInfo
                b46b1673ff814eef ch/njol/skript/lang/Expression
                828e690378b7d9b4 ch/njol/skript/lang/Trigger
                39c113566fb32ead ch/njol/skript/lang/Variable
                dcfe04108b4bb6f1 ch/njol/skript/lang/VariableString
                771813f01ab91ea7 ch/njol/skript/lang/function/ScriptFunction
                a4affed8ecab67a0 ch/njol/skript/registrations/Classes
                c0c375b4ece24aef ch/njol/skript/structures/StructVariables
                1bbc85e258692449 ch/njol/skript/structures/StructVariables$DefaultVariables
                3150573c25d1896e ch/njol/skript/util/StringMode
                79276ec1c59da1c4 ch/njol/skript/variables/SerializedVariable
                aaa22a7cf3064773 ch/njol/skript/variables/SerializedVariable$Value
                3ef84f850d8a4ba7 ch/njol/skript/variables/Variables
                19cf228a02da035a ch/njol/skript/variables/Variables$VariableChange
                f1dd1d518d3a9890 ch/njol/skript/variables/VariablesMap
                92ee087f80763f56 ch/njol/skript/variables/VariablesStorage
                e20dee202e6a7b54 ch/njol/yggdrasil/ClassResolver
                2033e47c3041fb27 ch/njol/yggdrasil/Yggdrasil
                05d98dd8beeaf2b3 org/skriptlang/skript/lang/arithmetic/Arithmetics
                5401e3e56306ce49 org/skriptlang/skript/lang/arithmetic/Operation
                8eba2437d878e270 org/skriptlang/skript/lang/arithmetic/OperationInfo
                7e4a21518fa83ef1 org/skriptlang/skript/lang/arithmetic/Operator
                5a579a0959b860eb org/skriptlang/skript/lang/comparator/ComparatorInfo
                05608350a02bb738 org/skriptlang/skript/lang/comparator/Comparators
                7a4275f9170a8f7d org/skriptlang/skript/lang/converter/ConverterInfo
                9bf0424fda131f8d org/skriptlang/skript/lang/converter/Converters
                dea31b9c783888ab org/skriptlang/skript/lang/properties/PropertyBaseExpression
                bdbbe8a827448a0e org/skriptlang/skript/lang/properties/PropertyMap
                9443320de408429d org/skriptlang/skript/lang/properties/handlers/base/ExpressionPropertyHandler
                a28606b296fbf58c org/skriptlang/skript/lang/properties/handlers/base/PropertyHandler
                eb2608ae2c40b386 org/skriptlang/skript/lang/script/Script
                3d9f7fa0dc00cabf org/skriptlang/skript/lang/script/ScriptData
                """;
            case "2.16.2" -> """
                f5a3e6377f79e47a ch/njol/skript/SkriptEventHandler
                2cd70c24e6761b3d ch/njol/skript/classes/ClassInfo
                bbcdec09161e10a3 ch/njol/skript/classes/Parser
                14fec6193aab036b ch/njol/skript/classes/Serializer
                d79bb9f403895637 ch/njol/skript/entity/SimpleEntityData
                27ae4d4d50ac6eea ch/njol/skript/entity/SimpleEntityData$SimpleEntityDataInfo
                b46b1673ff814eef ch/njol/skript/lang/Expression
                828e690378b7d9b4 ch/njol/skript/lang/Trigger
                030256ddf0e2cee9 ch/njol/skript/lang/Variable
                6eff82fc7d9dce7b ch/njol/skript/lang/VariableString
                30160657b42161ae ch/njol/skript/lang/function/ScriptFunction
                bac8f80de12d2329 ch/njol/skript/registrations/Classes
                0f6255f07acd98c9 ch/njol/skript/structures/StructVariables
                1bbc85e258692449 ch/njol/skript/structures/StructVariables$DefaultVariables
                3150573c25d1896e ch/njol/skript/util/StringMode
                79276ec1c59da1c4 ch/njol/skript/variables/SerializedVariable
                aaa22a7cf3064773 ch/njol/skript/variables/SerializedVariable$Value
                85b6282fd34f42df ch/njol/skript/variables/Variables
                19cf228a02da035a ch/njol/skript/variables/Variables$VariableChange
                3a7f9c1038ad9b8d ch/njol/skript/variables/VariablesMap
                92ee087f80763f56 ch/njol/skript/variables/VariablesStorage
                e20dee202e6a7b54 ch/njol/yggdrasil/ClassResolver
                785bff3bdd63df08 ch/njol/yggdrasil/Yggdrasil
                817219f76840df7d org/skriptlang/skript/lang/arithmetic/Arithmetics
                5401e3e56306ce49 org/skriptlang/skript/lang/arithmetic/Operation
                8eba2437d878e270 org/skriptlang/skript/lang/arithmetic/OperationInfo
                7e4a21518fa83ef1 org/skriptlang/skript/lang/arithmetic/Operator
                5a579a0959b860eb org/skriptlang/skript/lang/comparator/ComparatorInfo
                05608350a02bb738 org/skriptlang/skript/lang/comparator/Comparators
                7a4275f9170a8f7d org/skriptlang/skript/lang/converter/ConverterInfo
                9bf0424fda131f8d org/skriptlang/skript/lang/converter/Converters
                af2dfc4d79d8e6e7 org/skriptlang/skript/lang/properties/PropertyBaseExpression
                bdbbe8a827448a0e org/skriptlang/skript/lang/properties/PropertyMap
                9443320de408429d org/skriptlang/skript/lang/properties/handlers/base/ExpressionPropertyHandler
                a28606b296fbf58c org/skriptlang/skript/lang/properties/handlers/base/PropertyHandler
                eb2608ae2c40b386 org/skriptlang/skript/lang/script/Script
                3d9f7fa0dc00cabf org/skriptlang/skript/lang/script/ScriptData
                """;
            default -> null;
        };
    }
}
