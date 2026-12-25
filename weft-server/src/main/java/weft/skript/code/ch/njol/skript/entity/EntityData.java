package weft.skript.code.ch.njol.skript.entity;

import java.util.List;
import java.util.Map;
import org.bukkit.entity.Entity;
import weft.Verify;
import weft.Weft;
import weft.compat.ClassTemplate.Add;
import weft.compat.ClassTemplate.Replace;
import weft.skript.AliasLoad;
import weft.skript.SkriptPatches;
import weft.skript.code.ch.njol.skript.localization.Language;
import weft.skript.code.ch.njol.skript.localization.Message;

public abstract class EntityData<E extends Entity> {

    public static Message m_age_pattern;

    public final native boolean isInstance(Entity entity);

    private static final class EntityDataInfo {
        String[] codeNames;
        private String[] patterns;
        private Map<Integer, String> matchedPatternToCodeName;
        private Map<Integer, Integer> matchedPatternToCodeNamePattern;

        private native void weft$onLanguageChange();

        /** Empties what the pattern numbers mean and fills it again, while the thread of the aliases looks numbers up. */
        @Replace
        public void onLanguageChange() {
            // no patterns yet: it is just being made, nobody else has it
            if (SkriptPatches.START.enabled() && this.patterns != null) {
                if (this.weft$same()) {
                    if (Weft.VERIFY) {
                        this.weft$verify();
                    }
                    return;
                }
                AliasLoad.await();
            }
            this.weft$onLanguageChange();
        }

        /** Whether the languages say what is known already. If a part is missing, they do not, and Skript's own method complains. */
        @Add
        private boolean weft$same() {
            final String age = m_age_pattern.toString();
            int found = 0;
            for (final String codeName : this.codeNames) {
                final String node = "entities." + codeName + ".pattern";
                if (Language.keyExistsDefault(node)) {
                    if (!this.weft$is(found, codeName, 0, Language.get(node).replace("<age>", age))) {
                        return false;
                    }
                    ++found;
                } else if (!Language.keyExistsDefault(node + "s.0")) {
                    return false;
                } else {
                    for (int i = 0; Language.keyExistsDefault(node + "s." + i); ++i) {
                        if (!this.weft$is(found, codeName, i, Language.get(node + "s." + i).replace("<age>", age))) {
                            return false;
                        }
                        ++found;
                    }
                }
            }
            return found == this.patterns.length;
        }

        /** Skript's own way has to end with the same patterns. */
        @Add
        private void weft$verify() {
            AliasLoad.await();
            final List<Object> before = List.of(List.of(this.patterns), Map.copyOf(this.matchedPatternToCodeName), Map.copyOf(this.matchedPatternToCodeNamePattern));
            this.weft$onLanguageChange();
            final List<Object> after = List.of(List.of(this.patterns), this.matchedPatternToCodeName, this.matchedPatternToCodeNamePattern);
            Verify.check("skript.start", before.equals(after), () -> before + " and " + after);
        }

        @Add
        private boolean weft$is(final int number, final String codeName, final int inCodeName, final String pattern) {
            if (number >= this.patterns.length || !pattern.equals(this.patterns[number]) || !codeName.equals(this.matchedPatternToCodeName.get(number))) {
                return false;
            }
            final Integer known = this.matchedPatternToCodeNamePattern.get(number);
            return known != null && known == inCodeName;
        }
    }
}
