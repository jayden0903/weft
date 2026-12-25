package weft.skript;

/** Made by {@link PatchCheck} from the releases of Skript. See {@link weft.compat.ClassSum}. */
public final class Sums {

    /** The changed classes. */
    public static final String[] CHANGED = {
        "ch/njol/skript/SkriptEventHandler",
        "ch/njol/skript/aliases/Aliases",
        "ch/njol/skript/aliases/ItemType",
        "ch/njol/skript/classes/data/JavaClasses$NumberParser",
        "ch/njol/skript/effects/EffActionBar",
        "ch/njol/skript/effects/EffBroadcast",
        "ch/njol/skript/effects/EffMessage",
        "ch/njol/skript/effects/EffSendTitle",
        "ch/njol/skript/entity/EntityData$EntityDataInfo",
        "ch/njol/skript/entity/SimpleEntityData",
        "ch/njol/skript/expressions/ExprEntities",
        "ch/njol/skript/expressions/ExprLore",
        "ch/njol/skript/expressions/arithmetic/ArithmeticChain",
        "ch/njol/skript/expressions/base/EventValueExpression",
        "ch/njol/skript/lang/LoopSection",
        "ch/njol/skript/lang/Trigger",
        "ch/njol/skript/lang/Variable",
        "ch/njol/skript/lang/VariableString",
        "ch/njol/skript/lang/function/ScriptFunction",
        "ch/njol/skript/localization/Noun",
        "ch/njol/skript/registrations/Classes",
        "ch/njol/skript/sections/SecLoop",
        "ch/njol/skript/util/chat/ChatMessages",
        "ch/njol/skript/variables/FlatFileStorage",
        "ch/njol/skript/variables/SerializedVariable",
        "ch/njol/skript/variables/Variables",
        "ch/njol/skript/variables/VariablesMap",
        "ch/njol/util/StringUtils",
        "ch/njol/util/coll/CollectionUtils",
        "ch/njol/yggdrasil/Yggdrasil",
        "org/skriptlang/skript/bukkit/base/types/SlotClassInfo$SlotNameHandler",
        "org/skriptlang/skript/bukkit/misc/expressions/ExprTextOf",
        "org/skriptlang/skript/common/function/FunctionReference",
        "org/skriptlang/skript/common/properties/conditions/PropCondContains",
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
                d20b6a3bbedc4dae ch/njol/skript/Skript
                bbff09498e7de1b4 ch/njol/skript/SkriptConfig
                8c57caeeeb677104 ch/njol/skript/SkriptEventHandler
                cf10e274240e8ce0 ch/njol/skript/aliases/Aliases
                6596c032fca8d182 ch/njol/skript/aliases/ItemData
                4d746e4a2ab2701f ch/njol/skript/aliases/ItemType
                abee1d71083ad9f6 ch/njol/skript/bukkitutil/HealthUtils
                7f362482b6a26945 ch/njol/skript/classes/Changer
                c588b5a6857805ab ch/njol/skript/classes/Changer$ChangeMode
                7b04937673bdc003 ch/njol/skript/classes/ClassInfo
                5a7ab38e46f27f97 ch/njol/skript/classes/Cloner
                bbcdec09161e10a3 ch/njol/skript/classes/Parser
                14fec6193aab036b ch/njol/skript/classes/Serializer
                acc0829eba3f6216 ch/njol/skript/classes/data/DefaultComparators
                a99dc99447577214 ch/njol/skript/classes/data/DefaultComparators$1
                8efba6920e6cb30f ch/njol/skript/classes/data/DefaultComparators$21
                4eb8856255ed0696 ch/njol/skript/classes/data/DefaultFunctions
                998545db3a1bd9a1 ch/njol/skript/classes/data/DefaultOperations
                eec2ba231bb01993 ch/njol/skript/classes/data/JavaClasses
                5038df46fca888ea ch/njol/skript/classes/data/JavaClasses$NumberParser
                39ce68d77677b7a0 ch/njol/skript/conditions/CondCancelled
                89567e0ce8164815 ch/njol/skript/conditions/CondChance
                40e9200d44e54127 ch/njol/skript/conditions/CondCompare
                f2e9af92ce87f572 ch/njol/skript/conditions/CondIsOnGround
                96fac876f7563165 ch/njol/skript/conditions/CondIsSet
                00b3573aac394742 ch/njol/skript/conditions/CondIsSneaking
                1d7617ef3f7e0200 ch/njol/skript/conditions/CondIsSprinting
                bc437de4b3654c1b ch/njol/skript/conditions/CondPermission
                6dfefbd63d5621a1 ch/njol/skript/conditions/base/PropertyCondition
                0e9c221456602968 ch/njol/skript/config/Config
                4a26ed03bcdd988e ch/njol/skript/config/Option
                735b1a87eb6b8ad2 ch/njol/skript/effects/EffActionBar
                3e4826f3733f50f6 ch/njol/skript/effects/EffBroadcast
                f567971d0e807bef ch/njol/skript/effects/EffChange
                dcdd979e1db53bbb ch/njol/skript/effects/EffContinue
                d98a73ada0bbfcca ch/njol/skript/effects/EffExit
                cfd14341e25e8e15 ch/njol/skript/effects/EffMessage
                529f8083b8a7db72 ch/njol/skript/effects/EffReturn
                e1031d4e4e554d85 ch/njol/skript/effects/EffSendTitle
                80beb2dbb27fd700 ch/njol/skript/entity/EntityData
                efb5d18a0a1860c2 ch/njol/skript/entity/EntityData$EntityDataInfo
                469dea1d8d35f4dd ch/njol/skript/entity/SimpleEntityData
                c93d692fa4ab1594 ch/njol/skript/entity/SimpleEntityData$SimpleEntityDataInfo
                c236861ed216f8ca ch/njol/skript/events/EvtMove
                fe7f58eb5cfcc59e ch/njol/skript/expressions/ExprArmorSlot
                0b5e8335781bc5dd ch/njol/skript/expressions/ExprAttacked
                4e4b0062bcfd4136 ch/njol/skript/expressions/ExprAttacker
                847eb8f393adb2f9 ch/njol/skript/expressions/ExprBlock
                fcc2f3924ad4b57e ch/njol/skript/expressions/ExprColoured
                84432132ef3fa437 ch/njol/skript/expressions/ExprDamage
                0c6a1f15088e4dc0 ch/njol/skript/expressions/ExprDefaultValue
                0324225a6c4d2181 ch/njol/skript/expressions/ExprDifference
                5de44e10249e3d69 ch/njol/skript/expressions/ExprDirection
                b88e4d0b466cbdd9 ch/njol/skript/expressions/ExprDistance
                af175cca99da1fc7 ch/njol/skript/expressions/ExprEntities
                62727cba179314b1 ch/njol/skript/expressions/ExprEntity
                e81a39cc6a545a58 ch/njol/skript/expressions/ExprEventExpression
                b07f5724d3e13670 ch/njol/skript/expressions/ExprFinalDamage
                2ef94f75375445e8 ch/njol/skript/expressions/ExprHealth
                8e69c7085ed58c13 ch/njol/skript/expressions/ExprInventory
                442e445412148421 ch/njol/skript/expressions/ExprItemsIn
                83bd98781e7e328c ch/njol/skript/expressions/ExprLocationOf
                70875aedaa263348 ch/njol/skript/expressions/ExprLoopValue
                284ed965371dc381 ch/njol/skript/expressions/ExprLore
                4f50478b76d102ec ch/njol/skript/expressions/ExprNow
                a80574c639fdd388 ch/njol/skript/expressions/ExprTernary
                99e6e349228901d2 ch/njol/skript/expressions/ExprTimes
                c3055bf227b360d3 ch/njol/skript/expressions/ExprTool
                c88849aefcd5ad03 ch/njol/skript/expressions/ExprUUID
                7a14ec061cb0796f ch/njol/skript/expressions/ExprWorld
                3398a438d38b3cb2 ch/njol/skript/expressions/ExprYawPitch
                18e325092cdf5e5b ch/njol/skript/expressions/arithmetic/ArithmeticChain
                74d720a5be1f2093 ch/njol/skript/expressions/arithmetic/ArithmeticExpressionInfo
                9fb4191f95ab146f ch/njol/skript/expressions/arithmetic/ArithmeticGettable
                c457ab2511396691 ch/njol/skript/expressions/arithmetic/ExprArithmetic
                316d9c56a58a47ea ch/njol/skript/expressions/base/EventValueExpression
                b710a4a3dac62618 ch/njol/skript/expressions/base/PropertyExpression
                a82050efe260156d ch/njol/skript/expressions/base/SimplePropertyExpression
                fef67c8cdfa970f7 ch/njol/skript/expressions/base/WrapperExpression
                85a0c24b3550d11f ch/njol/skript/lang/Condition
                76f9975b71055988 ch/njol/skript/lang/Effect
                b46b1673ff814eef ch/njol/skript/lang/Expression
                81d2eb3348944e53 ch/njol/skript/lang/KeyProviderExpression
                621c976a1448bd5e ch/njol/skript/lang/KeyedIterableExpression
                dc23d41003d1c76a ch/njol/skript/lang/KeyedValue
                9dad66afbc6a9773 ch/njol/skript/lang/Literal
                036e972f87673aa8 ch/njol/skript/lang/LiteralString
                66d89f17e26537bf ch/njol/skript/lang/LoopSection
                d9b9eeb5fadc8171 ch/njol/skript/lang/ParseContext
                d6fb16172cccf80c ch/njol/skript/lang/ReturnableTrigger
                162258ea05d9bec2 ch/njol/skript/lang/SkriptEvent
                b666350300304dd0 ch/njol/skript/lang/SkriptEvent$ListeningBehavior
                828e690378b7d9b4 ch/njol/skript/lang/Trigger
                7a9013c555468b55 ch/njol/skript/lang/TriggerItem
                6281632339847934 ch/njol/skript/lang/TriggerSection
                39c113566fb32ead ch/njol/skript/lang/Variable
                dcfe04108b4bb6f1 ch/njol/skript/lang/VariableString
                4af0da0f5bbcbbe1 ch/njol/skript/lang/function/EffFunctionCall
                69412fce15280e3a ch/njol/skript/lang/function/ExprFunctionCall
                f688e21339dc37e4 ch/njol/skript/lang/function/Function
                34451999c4596ee5 ch/njol/skript/lang/function/FunctionEvent
                b477414f66e486be ch/njol/skript/lang/function/Functions
                3e595c0c9efa124b ch/njol/skript/lang/function/JavaFunction
                ba7c35af16d639fa ch/njol/skript/lang/function/Parameter
                771813f01ab91ea7 ch/njol/skript/lang/function/ScriptFunction
                9c0692d12f2089c9 ch/njol/skript/lang/function/SimpleJavaFunction
                aee843b3ba05c420 ch/njol/skript/lang/simplification/SimplifiedLiteral
                b55c41ea91465c83 ch/njol/skript/lang/util/ConvertedExpression
                26fdc32b227fdb57 ch/njol/skript/lang/util/ConvertedKeyProviderExpression
                4f32da6dd7f34ad9 ch/njol/skript/lang/util/ConvertedLiteral
                a74d102d9ecbc5b5 ch/njol/skript/lang/util/SimpleExpression
                f3f98e08dad217c1 ch/njol/skript/lang/util/SimpleLiteral
                8951e9f307fb8432 ch/njol/skript/literals/LitAt
                f429d773f04fd36c ch/njol/skript/localization/Language
                1b7ddf94bbf5dacd ch/njol/skript/localization/Message
                98d0af2d56aeeec8 ch/njol/skript/localization/Noun
                a4affed8ecab67a0 ch/njol/skript/registrations/Classes
                6a4a0bb4db9518c1 ch/njol/skript/sections/SecConditional
                a644b495368351eb ch/njol/skript/sections/SecLoop
                c0c375b4ece24aef ch/njol/skript/structures/StructVariables
                1bbc85e258692449 ch/njol/skript/structures/StructVariables$DefaultVariables
                aa9c1acce97cbe35 ch/njol/skript/timings/SkriptTimings
                d44b367894f16818 ch/njol/skript/util/Date
                134161b903feb378 ch/njol/skript/util/Direction
                e24c085097676f4c ch/njol/skript/util/Direction$1
                bf25ef972edfac36 ch/njol/skript/util/EmptyStacktraceException
                3150573c25d1896e ch/njol/skript/util/StringMode
                d9d28f4a97f45911 ch/njol/skript/util/Timespan
                4aadeba9e88070d6 ch/njol/skript/util/Timespan$TimePeriod
                cce8248d06641878 ch/njol/skript/util/Utils
                53b6e4203caf708c ch/njol/skript/util/chat/BungeeConverter
                1a9fa4e6afbe80eb ch/njol/skript/util/chat/ChatCode
                3f3ffe713c6bb1f4 ch/njol/skript/util/chat/ChatMessages
                fb5c03e670365b76 ch/njol/skript/util/chat/LinkParseMode
                6c41c0711472da17 ch/njol/skript/util/chat/MessageComponent
                cf966728b36db4d9 ch/njol/skript/util/chat/SkriptChatCode
                7540c802aa507fdb ch/njol/skript/util/slot/EquipmentSlot
                5839ad5f6fa6d6a1 ch/njol/skript/util/slot/InventorySlot
                d0bebdf4e071e008 ch/njol/skript/util/slot/Slot
                24bdaee579041306 ch/njol/skript/variables/FlatFileStorage
                79276ec1c59da1c4 ch/njol/skript/variables/SerializedVariable
                aaa22a7cf3064773 ch/njol/skript/variables/SerializedVariable$Value
                3ef84f850d8a4ba7 ch/njol/skript/variables/Variables
                19cf228a02da035a ch/njol/skript/variables/Variables$VariableChange
                f1dd1d518d3a9890 ch/njol/skript/variables/VariablesMap
                92ee087f80763f56 ch/njol/skript/variables/VariablesStorage
                74770b3eaa829c9e ch/njol/util/Math2
                dc738669b45488c0 ch/njol/util/NotifyingReference
                02d7feb935799591 ch/njol/util/StringUtils
                4ddb3662960eba66 ch/njol/util/coll/CollectionUtils
                e20dee202e6a7b54 ch/njol/yggdrasil/ClassResolver
                2033e47c3041fb27 ch/njol/yggdrasil/Yggdrasil
                57d6e69101811f8e net/kyori/adventure/text/serializer/bungeecord/BungeeComponentSerializer
                771a00f0f80e02f0 org/skriptlang/skript/bukkit/base/types/SlotClassInfo
                7689de264baffdd1 org/skriptlang/skript/bukkit/base/types/SlotClassInfo$SlotNameHandler
                daa55586fdbd68a1 org/skriptlang/skript/bukkit/misc/expressions/ExprTextOf
                7122ecdbe0cf625e org/skriptlang/skript/common/function/DefaultFunctionImpl
                045d347dc458a556 org/skriptlang/skript/common/function/Function
                3890a30f57545c53 org/skriptlang/skript/common/function/FunctionReference
                47381ce820b288dd org/skriptlang/skript/common/function/Parameter
                f8fa40913b2daee4 org/skriptlang/skript/common/function/ScriptParameter
                6751d1cff9c04e50 org/skriptlang/skript/common/properties/conditions/PropCondContains
                66f5260c5ed19340 org/skriptlang/skript/common/properties/expressions/PropExprName
                42240483fb41e854 org/skriptlang/skript/common/properties/expressions/PropExprWXYZ
                05d98dd8beeaf2b3 org/skriptlang/skript/lang/arithmetic/Arithmetics
                6fa04df19552e67d org/skriptlang/skript/lang/arithmetic/DifferenceInfo
                5401e3e56306ce49 org/skriptlang/skript/lang/arithmetic/Operation
                8eba2437d878e270 org/skriptlang/skript/lang/arithmetic/OperationInfo
                7e4a21518fa83ef1 org/skriptlang/skript/lang/arithmetic/Operator
                d3c4687abf4327f7 org/skriptlang/skript/lang/comparator/Comparator
                5a579a0959b860eb org/skriptlang/skript/lang/comparator/ComparatorInfo
                05608350a02bb738 org/skriptlang/skript/lang/comparator/Comparators
                90d2eb6c17feb6e4 org/skriptlang/skript/lang/comparator/Relation
                265426ea54191cfd org/skriptlang/skript/lang/condition/CompoundConditional
                34bd6d5b30080216 org/skriptlang/skript/lang/condition/Conditional
                c72286ca327ea8d2 org/skriptlang/skript/lang/converter/Converter
                7a4275f9170a8f7d org/skriptlang/skript/lang/converter/ConverterInfo
                9bf0424fda131f8d org/skriptlang/skript/lang/converter/Converters
                dea31b9c783888ab org/skriptlang/skript/lang/properties/PropertyBaseExpression
                bdbbe8a827448a0e org/skriptlang/skript/lang/properties/PropertyMap
                d5164ff2f7be43a9 org/skriptlang/skript/lang/properties/handlers/ContainsHandler
                9443320de408429d org/skriptlang/skript/lang/properties/handlers/base/ExpressionPropertyHandler
                a28606b296fbf58c org/skriptlang/skript/lang/properties/handlers/base/PropertyHandler
                eb2608ae2c40b386 org/skriptlang/skript/lang/script/Script
                3d9f7fa0dc00cabf org/skriptlang/skript/lang/script/ScriptData
                e1e87c8599773a41 org/skriptlang/skript/lang/util/Cyclical
                """;
            case "2.16.2" -> """
                9b264856867d955e ch/njol/skript/Skript
                d8cd02858a7282d4 ch/njol/skript/SkriptConfig
                f5a3e6377f79e47a ch/njol/skript/SkriptEventHandler
                0fe75c591efa8a06 ch/njol/skript/classes/Changer
                c588b5a6857805ab ch/njol/skript/classes/Changer$ChangeMode
                2cd70c24e6761b3d ch/njol/skript/classes/ClassInfo
                5a7ab38e46f27f97 ch/njol/skript/classes/Cloner
                bbcdec09161e10a3 ch/njol/skript/classes/Parser
                14fec6193aab036b ch/njol/skript/classes/Serializer
                6dfefbd63d5621a1 ch/njol/skript/conditions/base/PropertyCondition
                0e9c221456602968 ch/njol/skript/config/Config
                4a26ed03bcdd988e ch/njol/skript/config/Option
                b85f80e7f2a0371e ch/njol/skript/entity/EntityData
                efb5d18a0a1860c2 ch/njol/skript/entity/EntityData$EntityDataInfo
                d79bb9f403895637 ch/njol/skript/entity/SimpleEntityData
                27ae4d4d50ac6eea ch/njol/skript/entity/SimpleEntityData$SimpleEntityDataInfo
                af175cca99da1fc7 ch/njol/skript/expressions/ExprEntities
                85a0c24b3550d11f ch/njol/skript/lang/Condition
                b46b1673ff814eef ch/njol/skript/lang/Expression
                dc23d41003d1c76a ch/njol/skript/lang/KeyedValue
                9dad66afbc6a9773 ch/njol/skript/lang/Literal
                162258ea05d9bec2 ch/njol/skript/lang/SkriptEvent
                b666350300304dd0 ch/njol/skript/lang/SkriptEvent$ListeningBehavior
                828e690378b7d9b4 ch/njol/skript/lang/Trigger
                2f7e9277b14363ab ch/njol/skript/lang/TriggerItem
                6281632339847934 ch/njol/skript/lang/TriggerSection
                030256ddf0e2cee9 ch/njol/skript/lang/Variable
                6eff82fc7d9dce7b ch/njol/skript/lang/VariableString
                f688e21339dc37e4 ch/njol/skript/lang/function/Function
                34451999c4596ee5 ch/njol/skript/lang/function/FunctionEvent
                03d4dbb33bad11a4 ch/njol/skript/lang/function/Functions
                30160657b42161ae ch/njol/skript/lang/function/ScriptFunction
                9c0692d12f2089c9 ch/njol/skript/lang/function/SimpleJavaFunction
                f29c888883ed831d ch/njol/skript/localization/Language
                fa10215b799c4654 ch/njol/skript/localization/Message
                bac8f80de12d2329 ch/njol/skript/registrations/Classes
                0f6255f07acd98c9 ch/njol/skript/structures/StructVariables
                1bbc85e258692449 ch/njol/skript/structures/StructVariables$DefaultVariables
                aa9c1acce97cbe35 ch/njol/skript/timings/SkriptTimings
                d44b367894f16818 ch/njol/skript/util/Date
                bf25ef972edfac36 ch/njol/skript/util/EmptyStacktraceException
                3150573c25d1896e ch/njol/skript/util/StringMode
                70aa1d20e6507a29 ch/njol/skript/util/chat/MessageComponent
                15b9093d25aa333b ch/njol/skript/util/slot/Slot
                51a67df19321c4a3 ch/njol/skript/variables/FlatFileStorage
                79276ec1c59da1c4 ch/njol/skript/variables/SerializedVariable
                aaa22a7cf3064773 ch/njol/skript/variables/SerializedVariable$Value
                85b6282fd34f42df ch/njol/skript/variables/Variables
                19cf228a02da035a ch/njol/skript/variables/Variables$VariableChange
                3a7f9c1038ad9b8d ch/njol/skript/variables/VariablesMap
                92ee087f80763f56 ch/njol/skript/variables/VariablesStorage
                5d645ff93cecc877 ch/njol/util/Math2
                dc738669b45488c0 ch/njol/util/NotifyingReference
                4ddb3662960eba66 ch/njol/util/coll/CollectionUtils
                e20dee202e6a7b54 ch/njol/yggdrasil/ClassResolver
                785bff3bdd63df08 ch/njol/yggdrasil/Yggdrasil
                045d347dc458a556 org/skriptlang/skript/common/function/Function
                7534a75258647572 org/skriptlang/skript/common/function/FunctionReference
                817219f76840df7d org/skriptlang/skript/lang/arithmetic/Arithmetics
                5401e3e56306ce49 org/skriptlang/skript/lang/arithmetic/Operation
                8eba2437d878e270 org/skriptlang/skript/lang/arithmetic/OperationInfo
                7e4a21518fa83ef1 org/skriptlang/skript/lang/arithmetic/Operator
                d3c4687abf4327f7 org/skriptlang/skript/lang/comparator/Comparator
                5a579a0959b860eb org/skriptlang/skript/lang/comparator/ComparatorInfo
                05608350a02bb738 org/skriptlang/skript/lang/comparator/Comparators
                90d2eb6c17feb6e4 org/skriptlang/skript/lang/comparator/Relation
                c72286ca327ea8d2 org/skriptlang/skript/lang/converter/Converter
                7a4275f9170a8f7d org/skriptlang/skript/lang/converter/ConverterInfo
                9bf0424fda131f8d org/skriptlang/skript/lang/converter/Converters
                af2dfc4d79d8e6e7 org/skriptlang/skript/lang/properties/PropertyBaseExpression
                bdbbe8a827448a0e org/skriptlang/skript/lang/properties/PropertyMap
                9443320de408429d org/skriptlang/skript/lang/properties/handlers/base/ExpressionPropertyHandler
                a28606b296fbf58c org/skriptlang/skript/lang/properties/handlers/base/PropertyHandler
                eb2608ae2c40b386 org/skriptlang/skript/lang/script/Script
                3d9f7fa0dc00cabf org/skriptlang/skript/lang/script/ScriptData
                e1e87c8599773a41 org/skriptlang/skript/lang/util/Cyclical
                """;
            default -> null;
        };
    }
}
