package weft.text;

import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import net.kyori.adventure.internal.properties.AdventureProperties;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.Style;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import weft.Switch;
import weft.Verify;
import weft.Weft;

/**
 * The server's two serializers for text with colour codes ({@code legacySection()} and {@code legacyAmpersand()}). Reads
 * and writes the usual text without builders, sets and format objects. Broken colour codes, translations, key names and
 * whatever else is not plain text go to the library's serializer, which also answers {@link #toBuilder()}.
 *
 * <p>The library's writer compares colours by identity: a colour that is the same object as the one before is not
 * written again. So a hex colour that was read must always be a new object, and such a result is not remembered. The
 * others are, for a while: a plugin reads the same lines of a scoreboard for every player, and writes both the old and the
 * new line again to see whether they are the same.</p>
 */
public final class LegacyText implements LegacyComponentSerializer {

    public static final Switch SWITCH = Switch.of("textlegacy", true);
    /** Texts that were read a short time ago are not read again. */
    public static final Switch AGAIN = Switch.of("textlegacy.again", true);

    /** A text that was read, what it became, and what that is as text. */
    private static final class Known {
        final String input;
        final char mark;
        final TextComponent text;
        /** With one mark and with the other, once somebody has asked. */
        String section;
        String ampersand;

        Known(final String input, final char mark, final TextComponent text) {
            this.input = input;
            this.mark = mark;
            this.text = text;
        }
    }

    private static final int PLACES = 8192;
    private static final int LONGEST = 256;
    /** By the text, and by {@link #place(TextComponent)}. A new one takes the place of an old one. Any thread may do so: a lost one is made again. */
    private static final Known[] BY_INPUT = new Known[PLACES];
    private static final Known[] BY_TEXT = new Known[PLACES];

    private static int place(final int hash) {
        return (hash ^ hash >>> 13 ^ hash >>> 26) & PLACES - 1;
    }

    /** Texts keep their hash, so this costs little. */
    private static int place(final TextComponent text) {
        final List<Component> children = text.children();
        int hash = text.content().hashCode();
        for (int i = 0, count = children.size(); i < count; ++i) {
            hash = hash * 31 + (children.get(i) instanceof final TextComponent child ? child.content().hashCode() : 0);
        }
        return place(hash);
    }

    /** Whether there is a code for a colour that has no name. */
    private static boolean hasHex(final String input, final char mark) {
        for (int at = input.indexOf(mark); at >= 0 && at + 1 < input.length(); at = input.indexOf(mark, at + 1)) {
            final char code = input.charAt(at + 1);
            if (code == '#' || code == 'x' || code == 'X') {
                return true;
            }
        }
        return false;
    }

    private static final String COLOUR_CODES = "0123456789abcdef";
    private static final String FORMAT_CODES = "klmnor";
    private static final int NO_COLOUR = 16;
    private static final int MAX_DEPTH = 256;
    private static final Object RESET = new Object();
    private static final NamedTextColor[] COLOURS = new NamedTextColor[16];
    private static final Map<NamedTextColor, Character> CODES = new IdentityHashMap<>();
    private static final TextDecoration[] FORMATS = TextDecoration.values();
    private static final Class<?> PLAIN = Component.text("x").getClass();
    /** By colour and set of formats, without hex colours. Styles cannot be changed, so two threads that fill the same place do no harm. */
    private static final Style[] STYLES = new Style[(NO_COLOUR + 1) * 32];
    private static final boolean KNOWN;

    static {
        boolean known = !Boolean.TRUE.equals(AdventureProperties.TEXT_WARN_WHEN_LEGACY_FORMATTING_DETECTED.value()) && FORMATS.length == 5;
        for (int i = 0; i < COLOURS.length; ++i) {
            COLOURS[i] = LegacyComponentSerializer.parseChar(COLOUR_CODES.charAt(i)).color() instanceof NamedTextColor colour ? colour : null;
            CODES.put(COLOURS[i], COLOUR_CODES.charAt(i));
        }
        for (int i = 0; i < FORMATS.length; ++i) {
            known &= LegacyComponentSerializer.parseChar(FORMAT_CODES.charAt(i)).decoration() == FORMATS[i];
        }
        KNOWN = known && !CODES.containsKey(null);
    }

    private final LegacyComponentSerializer paper;
    private final char mark;

    private LegacyText(final LegacyComponentSerializer paper, final char mark) {
        this.paper = paper;
        this.mark = mark;
    }

    /** @param paper has to use this mark, '#' for hex colours, the format with repeated marks, the usual codes, no links, and the text of a text component as it is */
    public static LegacyComponentSerializer wrap(final LegacyComponentSerializer paper, final char mark) {
        return SWITCH.enabled() && KNOWN ? new LegacyText(paper, mark) : paper;
    }

    @Override
    public TextComponent deserialize(final String input) {
        if (SWITCH.on() && input != null) {
            final boolean keeps = input.length() <= LONGEST && AGAIN.on();
            final int place = keeps ? place(input.hashCode()) : 0;
            final Known known = keeps ? BY_INPUT[place] : null;
            final boolean again = known != null && known.mark == this.mark && known.input.equals(input);
            final TextComponent text = again ? known.text : read(input, this.mark);
            if (text != null) {
                if (again) {
                    final int textPlace = place(text);
                    if (BY_TEXT[textPlace] != known) {
                        BY_TEXT[textPlace] = known;
                    }
                } else if (keeps && !hasHex(input, this.mark)) {
                    final Known now = new Known(input, this.mark, text);
                    BY_INPUT[place] = now;
                    BY_TEXT[place(text)] = now;
                }
                if (Weft.VERIFY) {
                    final TextComponent expected = this.paper.deserialize(input);
                    Verify.check("textlegacy.read", SameText.same(expected, text) && this.paper.serialize(expected).equals(this.paper.serialize(text)),
                        () -> input + ": " + expected + " but " + text);
                }
                return text;
            }
        }
        return this.paper.deserialize(input);
    }

    @Override
    public String serialize(final Component component) {
        if (SWITCH.on() && component != null) {
            final Known found = component.getClass() == PLAIN && AGAIN.on() ? BY_TEXT[place((TextComponent) component)] : null;
            final Known known = found != null && found.text == component ? found : null;
            final String before = known == null ? null : this.mark == LegacyComponentSerializer.SECTION_CHAR ? known.section : known.ampersand;
            final Writer writer = before == null ? new Writer(this.mark) : null;
            if (before != null || writer.write(component, 0)) {
                final String text = before != null ? before : writer.out.toString();
                if (known != null && before == null) {
                    if (this.mark == LegacyComponentSerializer.SECTION_CHAR) {
                        known.section = text;
                    } else {
                        known.ampersand = text;
                    }
                }
                if (Weft.VERIFY) {
                    final String expected = this.paper.serialize(component);
                    Verify.check("textlegacy.write", expected.equals(text), () -> component + ": " + expected + " but " + text);
                }
                return text;
            }
        }
        return this.paper.serialize(component);
    }

    @Override
    public Builder toBuilder() {
        return this.paper.toBuilder();
    }

    // ---- reading, from the end to the start as the library does: a code ends the piece of text in front of it

    /** null: not a case for the short way. */
    private static TextComponent read(final String input, final char mark) {
        int at = input.lastIndexOf(mark, input.length() - 2);
        if (at == -1) {
            return Component.text(input);
        }
        Component[] parts = null; // finished parts, the last one of the text first
        int count = 0;
        boolean open = false; // whether there is an unfinished part; the next five belong to it
        String content = "";
        int colour = NO_COLOUR;
        TextColor hex = null;
        int formats = 0;
        Component inner = null;
        boolean closed = false; // the unfinished part has got its colour, what comes in front of it is a part of its own
        int end = input.length();
        do {
            char code = input.charAt(at + 1);
            if (code >= 'A' && code <= 'Z') {
                code += 'a' - 'A';
            }
            final int after = at + 2;
            int length = 2;
            int start = at;
            int number = -1; // of a colour
            int format = -1;
            int rgb = -1;
            if (after >= 14 && input.charAt(after - 14) == mark && input.charAt(after - 13) == 'x') {
                if ((rgb = hex(input, after - 11, 2)) < 0) {
                    return null;
                }
                start -= 12;
            } else if (code == '#' && input.length() - after >= 6) {
                if ((rgb = hex(input, after, 1)) < 0) {
                    return null;
                }
                length = 8;
            } else if ((number = COLOUR_CODES.indexOf(code)) < 0) {
                format = FORMAT_CODES.indexOf(code);
            }
            if (rgb >= 0 || number >= 0 || format >= 0) {
                final int from = at + length;
                if (from != end) {
                    if (open) {
                        final Component part = part(content, colour, hex, formats, inner);
                        colour = NO_COLOUR;
                        hex = null;
                        formats = 0;
                        inner = null;
                        if (closed) {
                            if (parts == null) {
                                parts = new Component[8];
                            } else if (count == parts.length) {
                                parts = Arrays.copyOf(parts, 2 * count);
                            }
                            parts[count++] = part;
                            closed = false;
                        } else {
                            inner = part;
                        }
                    }
                    content = input.substring(from, end);
                }
                open = true;
                if (!closed) {
                    if (number >= 0) {
                        colour = number;
                        closed = true;
                    } else if (rgb >= 0) {
                        final TextColor made = TextColor.color(rgb); // a new object, or one of the 16 with a name
                        if (made instanceof NamedTextColor) {
                            colour = COLOUR_CODES.indexOf(CODES.get(made));
                        } else {
                            hex = made;
                        }
                        closed = true;
                    } else if (format < FORMATS.length) {
                        formats |= 1 << format;
                    } else {
                        closed = true;
                    }
                }
                at = start;
                end = at;
            }
            at = input.lastIndexOf(mark, at - 1);
        } while (at != -1);

        final TextComponent first = open ? part(content, colour, hex, formats, inner) : null;
        final int all = count + (open ? 1 : 0);
        if (all == 1 && end == 0) {
            return first;
        }
        final Component[] children = new Component[all];
        int i = 0;
        if (open) {
            children[i++] = first;
        }
        while (count > 0) {
            children[i++] = parts[--count];
        }
        return Component.text(end > 0 ? input.substring(0, end) : "").children(Arrays.asList(children));
    }

    /** Six plain digits, every {@code step}-th character; otherwise -1, {@code Integer.parseInt} may still know what it means. */
    private static int hex(final String input, final int from, final int step) {
        int value = 0;
        for (int i = 0; i < 6; ++i) {
            final char c = input.charAt(from + i * step);
            final int digit = c > 'f' ? -1 : Character.digit(c, 16);
            if (digit < 0) {
                return -1;
            }
            value = value << 4 | digit;
        }
        return value;
    }

    private static TextComponent part(final String content, final int colour, final TextColor hex, final int formats, final Component inner) {
        Style style = style(colour, formats);
        if (hex != null) {
            style = style.color(hex);
        }
        final TextComponent part = Component.text(content, style);
        return inner == null || inner == Component.empty() ? part : part.children(List.of(inner));
    }

    private static Style style(final int colour, final int formats) {
        final int place = colour * 32 + formats;
        Style style = STYLES[place];
        if (style == null) {
            final Style.Builder builder = Style.style();
            if (colour != NO_COLOUR) {
                builder.color(COLOURS[colour]);
            }
            for (int i = 0; i < FORMATS.length; ++i) {
                if ((formats >> i & 1) != 0) {
                    builder.decoration(FORMATS[i], TextDecoration.State.TRUE);
                }
            }
            STYLES[place] = style = builder.build();
        }
        return style;
    }

    // ---- writing: the library's Cereal with bits in place of sets

    private static final class Writer {

        final StringBuilder out = new StringBuilder(64);
        private final char mark;
        /** One place per depth: colour and formats that hold there, and whether a format was taken away and nothing written since. */
        private TextColor[] colours = new TextColor[8];
        private int[] formats = new int[8];
        private boolean[] needsReset = new boolean[8];
        /** What holds at the end of the text written so far. */
        private TextColor colour;
        private int format;
        private Object last;

        Writer(final char mark) {
            this.mark = mark;
        }

        /** false: not a case for the short way. */
        boolean write(final Component from, final int depth) {
            if (from == Component.empty()) {
                return true;
            }
            if (from.getClass() != PLAIN || depth > MAX_DEPTH) {
                return false;
            }
            if (depth >= this.colours.length) {
                this.colours = Arrays.copyOf(this.colours, depth * 2);
                this.formats = Arrays.copyOf(this.formats, depth * 2);
                this.needsReset = Arrays.copyOf(this.needsReset, depth * 2);
            }
            TextColor colour = depth > 0 ? this.colours[depth - 1] : null;
            int format = depth > 0 ? this.formats[depth - 1] : 0;
            final Style style = from.style();
            if (!style.isEmpty()) {
                final TextColor own = style.color();
                if (own != null) {
                    if (!(own instanceof NamedTextColor) && own.value() >>> 24 != 0) {
                        return false; // not a colour of the library
                    }
                    colour = own;
                }
                for (int i = 0; i < FORMATS.length; ++i) {
                    final TextDecoration.State state = style.decoration(FORMATS[i]);
                    if (state == TextDecoration.State.TRUE) {
                        format |= 1 << i;
                    } else if (state == TextDecoration.State.FALSE && (format >> i & 1) != 0) {
                        format &= ~(1 << i);
                        this.needsReset[depth] = true;
                    }
                }
            }
            this.colours[depth] = colour;
            this.formats[depth] = format;
            final String text = ((TextComponent) from).content();
            if (!text.isEmpty()) {
                final boolean changed = colour != this.colour;
                if (this.needsReset[depth]) {
                    if (!changed) {
                        this.code(RESET);
                    }
                    this.needsReset[depth] = false;
                }
                if (changed || this.last == RESET || (this.format & ~format) != 0) {
                    this.code(colour != null ? colour : RESET);
                    this.colour = colour;
                    this.formats(format);
                } else if (format != this.format) {
                    this.formats(format & ~this.format);
                }
                this.format = format;
                this.out.append(text);
            }
            final List<Component> children = from.children();
            for (int i = 0, count = children.size(); i < count; ++i) {
                if (!this.write(children.get(i), depth + 1)) {
                    return false;
                }
            }
            return true;
        }

        private void formats(final int set) {
            for (int i = 0; i < FORMATS.length; ++i) {
                if ((set >> i & 1) != 0) {
                    this.code(FORMATS[i]);
                }
            }
        }

        private void code(final Object what) {
            if (this.last == what) {
                return;
            }
            this.last = what;
            this.out.append(this.mark);
            if (what == RESET) {
                this.out.append('r');
            } else if (what instanceof final TextDecoration format) {
                this.out.append(FORMAT_CODES.charAt(format.ordinal()));
            } else {
                final Character named = what instanceof NamedTextColor ? CODES.get(what) : null;
                if (named != null) {
                    this.out.append(named.charValue());
                    return;
                }
                final int rgb = ((TextColor) what).value();
                this.out.append('x');
                for (int shift = 20; shift >= 0; shift -= 4) {
                    this.out.append(this.mark).append(Character.forDigit(rgb >> shift & 15, 16));
                }
            }
        }
    }
}
