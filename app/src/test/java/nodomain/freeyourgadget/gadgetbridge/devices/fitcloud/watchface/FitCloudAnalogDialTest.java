package nodomain.freeyourgadget.gadgetbridge.devices.fitcloud.watchface;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import android.graphics.Bitmap;

import org.junit.Test;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.file.Files;

import nodomain.freeyourgadget.gadgetbridge.test.TestBase;

@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = 35)
public class FitCloudAnalogDialTest extends TestBase {
    @Test
    public void runLengthRoundTrip() {
        final int w = 300;
        final int h = 3;
        final int[] pixels = new int[w * h];
        for (int i = 0; i < pixels.length; i++) {
            // Long clear runs, short runs and a stretch of all-different pixels longer than one copy token.
            pixels[i] = i % w < 40 ? 0 : i % w < 290 ? 0xFF000000 | (i * 2654435761L % 0xFFFFFF > 0x7FFFFF ? 0xE8C36A : 0x1C1408) : 0x80E8C36A;
        }
        final byte[] blob = FitCloudAnalogDial.paletted(pixels, w, h, 1000, true);
        final int[] codes = decode(blob, w, h, 1000);
        for (int i = 0; i < pixels.length; i++) {
            final int a = pixels[i] >>> 24;
            assertEquals("transparency at " + i, a == 0 ? 63 : 63 - Math.round(a * 63 / 255f), codes[i] >> 8);
        }
    }

    // Real dials are TopStep's, so they are not checked in: point ASTRO_ANALOG_BASE at a downloaded analog one.
    @Test
    public void buildFromRealDial() throws Exception {
        final String path = System.getenv("ASTRO_ANALOG_BASE");
        assumeTrue(path != null);
        final byte[] base = Files.readAllBytes(new File(path).toPath());
        assertTrue(FitCloudAnalogDial.isAnalog(base));
        final byte[] copy = base.clone();
        FitCloudDialPatcher.writeCrc(copy);
        assertArrayEquals(base, copy);

        final FitCloudDialPatcher.Size bg = FitCloudAnalogDial.backgroundSize(base);
        final FitCloudDialPatcher.Size pv = FitCloudAnalogDial.previewSize(base);
        final Sky sky = Sky.at(1798075680000L, 45.44, 10.99);
        for (final AstroFaceRenderer.Face face : AstroFaceRenderer.Face.values()) {
            final Bitmap background = AstroFaceRenderer.render(face, bg.width, bg.height, true, sky);
            final Bitmap preview = AstroFaceRenderer.renderWithHands(face, pv.width, pv.height, true, sky);
            final byte[] dial = FitCloudAnalogDial.build(base, background, preview);
            assertTrue(FitCloudAnalogDial.isAnalog(dial));
            try (FileOutputStream out = new FileOutputStream(path + "." + face.name().toLowerCase() + ".bin")) {
                out.write(dial);
            }
        }
    }

    /** Index | transparency << 8 per pixel, following the row table. */
    private static int[] decode(final byte[] b, final int w, final int h, final int start) {
        final int[] out = new int[w * h];
        for (int y = 0; y < h; y++) {
            int r = u32(b, y * 4) - start;
            final int end = u32(b, y * 4 + 4) - start;
            int x = 0;
            while (x < w) {
                final int n = (b[r] & 0xFF) | (b[r + 1] & 0x0F) << 8;
                final boolean run = (b[r + 1] & 0xF0) != 0;
                r += 2;
                for (int k = 0; k < n; k++) {
                    out[y * w + x + k] = (b[r] & 0xFF) | (b[r + 1] & 0xFF) << 8;
                    if (!run) {
                        r += 2;
                    }
                }
                if (run) {
                    r += 2;
                }
                x += n;
            }
            assertEquals(w, x);
            assertTrue(end - r < 4 && (end - (u32(b, y * 4) - start)) % 4 == 0);
        }
        return out;
    }

    private static int u32(final byte[] b, final int o) {
        return (b[o] & 0xFF) | (b[o + 1] & 0xFF) << 8 | (b[o + 2] & 0xFF) << 16 | (b[o + 3] & 0xFF) << 24;
    }
}
