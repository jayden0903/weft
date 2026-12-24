package weft.skript.code.ch.njol.skript.classes.data;

import weft.Verify;
import weft.Weft;
import weft.compat.ClassTemplate.Replace;
import weft.skript.SkriptPatches;
import weft.skript.code.ch.njol.skript.lang.ParseContext;
import weft.skript.effect.Strings;

public class JavaClasses {

    static class NumberParser {

        private native Number weft$parse(String text, ParseContext context);

        @Replace
        public Number parse(final String text, final ParseContext context) {
            final Number number = SkriptPatches.TEXT.on() ? Strings.number(text) : null;
            if (number == null) {
                return this.weft$parse(text, context);
            }
            if (Weft.VERIFY) {
                final Number expected = this.weft$parse(text, context);
                Verify.check("skript.text.number", number.equals(expected), () -> text + " is " + expected + " but " + number);
            }
            return number;
        }
    }
}
