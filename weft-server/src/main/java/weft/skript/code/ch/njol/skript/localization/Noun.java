package weft.skript.code.ch.njol.skript.localization;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import weft.Verify;
import weft.Weft;
import weft.compat.ClassTemplate.Add;
import weft.compat.ClassTemplate.Replace;
import weft.skript.AliasLoad;
import weft.skript.SkriptPatches;

public class Noun extends Message {

    static HashMap<String, Integer> genders;
    static List<String> indefiniteArticles;
    static List<String> definiteArticles;
    static String definitePluralArticle;

    private static native void weft$lambda$static$0();

    /** What runs when a language was read. Empties the articles and fills them again, while the thread of the aliases goes through them. */
    @Replace
    private static void lambda$static$0() {
        if (SkriptPatches.START.enabled() && !genders.isEmpty()) {
            if (weft$same()) {
                if (Weft.VERIFY) {
                    weft$verify();
                }
                return;
            }
            AliasLoad.await();
        }
        weft$lambda$static$0();
    }

    /** Whether the languages say what is in the lists already. If there is something to complain about, they do not. */
    @Add
    private static boolean weft$same() {
        int found = 0;
        for (int i = 0; i < 100 && Language.keyExistsDefault("genders." + i + ".id"); ++i) {
            final String id = Language.get("genders." + i + ".id");
            if (id.equalsIgnoreCase("x") || id.equalsIgnoreCase("-") || found >= indefiniteArticles.size() || found >= definiteArticles.size()) {
                return false;
            }
            final Integer number = genders.get(id);
            if (number == null || number != i || !weft$is(indefiniteArticles.get(found), Language.get_("genders." + i + ".indefinite article"))
                || !weft$is(definiteArticles.get(found), Language.get_("genders." + i + ".definite article"))) {
                return false;
            }
            ++found;
        }
        final String plural = Language.get_("genders.plural.definite article");
        return found == genders.size() && found == indefiniteArticles.size() && found == definiteArticles.size() && plural != null && plural.equals(definitePluralArticle);
    }

    /** Skript's own way has to end with the same words. */
    @Add
    private static void weft$verify() {
        AliasLoad.await();
        final List<Object> before = List.of(Map.copyOf(genders), List.copyOf(indefiniteArticles), List.copyOf(definiteArticles), definitePluralArticle);
        weft$lambda$static$0();
        final List<Object> after = List.of(genders, indefiniteArticles, definiteArticles, definitePluralArticle);
        Verify.check("skript.start", before.equals(after), () -> before + " and " + after);
    }

    @Add
    private static boolean weft$is(final String article, final String said) {
        return article.equals(said == null ? "" : said);
    }
}
