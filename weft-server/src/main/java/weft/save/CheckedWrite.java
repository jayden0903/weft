package weft.save;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import weft.Verify;
import weft.Weft;

/** With {@link Weft#VERIFY}: what Paper's own code writes for the same player at the same moment, and after the write the file has to hold exactly these bytes. */
public record CheckedWrite(PlayerFiles.Write inner, String kind, byte[] original) implements PlayerFiles.Write {

    @FunctionalInterface
    public interface Original {
        void writeTo(OutputStream out) throws IOException;
    }

    @Override
    public Path path() {
        return this.inner.path();
    }

    @Override
    public void write() {
        this.inner.write();
        byte[] file;
        try {
            file = Files.readAllBytes(this.path());
        } catch (final IOException e) {
            file = new byte[0];
        }
        final byte[] found = file;
        Verify.check("playerfiles." + this.kind, Arrays.equals(found, this.original), () -> this.path() + ": " + found.length + " bytes instead of " + this.original.length
            + ", first difference at " + Arrays.mismatch(found, this.original));
    }

    static byte[] bytes(final Original original) throws IOException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        original.writeTo(out);
        return out.toByteArray();
    }
}
