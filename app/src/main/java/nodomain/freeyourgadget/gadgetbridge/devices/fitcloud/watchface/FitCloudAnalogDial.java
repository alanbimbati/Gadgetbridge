/*  Copyright (C) 2026 Alan Bimbati

    This file is part of Gadgetbridge.

    Gadgetbridge is free software: you can redistribute it and/or modify
    it under the terms of the GNU Affero General Public License as published
    by the Free Software Foundation, either version 3 of the License, or
    (at your option) any later version.

    Gadgetbridge is distributed in the hope that it will be useful,
    but WITHOUT ANY WARRANTY; without even the implied warranty of
    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
    GNU Affero General Public License for more details.

    You should have received a copy of the GNU Affero General Public License
    along with this program.  If not, see <https://www.gnu.org/licenses/>. */
package nodomain.freeyourgadget.gadgetbridge.devices.fitcloud.watchface;

import android.content.Context;
import android.graphics.Bitmap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import nodomain.freeyourgadget.gadgetbridge.util.FileUtils;

/**
 * A watch face whose hands the watch turns itself. The custom-dial templates only carry a background
 * and a digital clock, so an analog dial from TopStep's store is used as the frame instead: its
 * header, its background, preview and three pointer controls are kept, and every bitmap is replaced
 * by ours. Only the plain Realtek GUI layout (base 1536, "TBUI") is handled.
 *
 * <p>Bitmap entry: [index u16][bpp][compression][width u16][height u16][address u32]. Each bitmap is a
 * table of height+1 row offsets, then for paletted ones [count u16][0 0][count RGB565 colours], then
 * the rows, each padded to 4 bytes. Compression 3 rows are runs: [n][0xF0 | n>>8][pixel] repeats one
 * pixel, [n][0][n pixels] copies them. A pixel is a palette index, plus a transparency byte (0 = opaque,
 * 63 = clear) at bpp 9. A pointer is 16 frames, 0 to 90 degrees in 6 degree steps.
 */
public final class FitCloudAnalogDial {
    private static final Logger LOG = LoggerFactory.getLogger(FitCloudAnalogDial.class);

    private static final int BASE = 1536;
    private static final int RECORD = 32;
    private static final int ENTRY = 12;
    private static final int HEAD_BYTES = 4096;
    private static final int CONTROL_BACKGROUND = 0;
    private static final int CONTROL_POINTER = 1;
    private static final int CONTROL_PREVIEW = 6;
    private static final int BPP_RGB565 = 1;
    private static final int BPP_PALETTE = 8;
    private static final int BPP_PALETTE_ALPHA = 9;
    private static final int COMPRESSION_NONE = 0;
    private static final int COMPRESSION_RLE = 3;
    private static final int FRAMES = 16;
    private static final double FRAME_STEP = 6.0;
    private static final int CLEAR = 63;
    private static final String CACHE = "fitcloud_analog_base.bin";

    private FitCloudAnalogDial() {
    }

    /** Controls of a dial, by role; -1 when absent. Works on the first few KB of a file too. */
    private static final class Layout {
        int header;
        int controls;
        int count;
        int bitmapTable;
        int background = -1;
        int preview = -1;
        final int[] pointers = {-1, -1, -1};

        static Layout of(final byte[] b) {
            if (b.length < BASE + 64 || !"TBUI".equals(new String(b, BASE, 4, StandardCharsets.US_ASCII))) {
                return null;
            }
            final Layout l = new Layout();
            l.header = BASE + (int) u32(b, BASE + 16);
            if (l.header + 40 > b.length) {
                return null;
            }
            l.controls = BASE + (int) u32(b, l.header);
            l.count = u16(b, l.header + 4);
            l.bitmapTable = BASE + (int) u32(b, l.header + 8);
            if (u16(b, l.header + 6) != RECORD || l.controls + l.count * RECORD > b.length) {
                return null;
            }
            for (int i = 0; i < l.count; i++) {
                final int c = l.controls + i * RECORD;
                final int type = b[c + 1] & 0xFF;
                final int sub = b[c + 3] & 0xFF;
                if (type == CONTROL_BACKGROUND && l.background < 0) {
                    l.background = c;
                } else if (type == CONTROL_PREVIEW && sub == 1 && l.preview < 0) {
                    l.preview = c;
                } else if (type == CONTROL_POINTER && sub < 3 && l.pointers[sub] < 0) {
                    l.pointers[sub] = c;
                }
            }
            return l;
        }

        boolean analog() {
            return background >= 0 && preview >= 0 && pointers[0] >= 0 && pointers[1] >= 0 && pointers[2] >= 0;
        }

        FitCloudDialPatcher.Size size(final byte[] b, final int control) {
            final int e = bitmapTable + u16(b, control + 12) * ENTRY;
            return new FitCloudDialPatcher.Size(u16(b, e + 4), u16(b, e + 6));
        }
    }

    static boolean isAnalog(final byte[] b) {
        final Layout l = Layout.of(b);
        return l != null && l.analog();
    }

    public static FitCloudDialPatcher.Size backgroundSize(final byte[] base) {
        final Layout l = Layout.of(base);
        return l.size(base, l.background);
    }

    public static FitCloudDialPatcher.Size previewSize(final byte[] base) {
        final Layout l = Layout.of(base);
        return l.size(base, l.preview);
    }

    /**
     * The smallest analog dial the store offers for this watch, cached after the first download.
     * Only the first 4 KB of each candidate are fetched to read its controls.
     */
    public static byte[] base(final Context context, final String hardwareInfo, final int lcd, final String toolVersion)
            throws IOException {
        final File cached = new File(context.getFilesDir(), CACHE);
        if (cached.isFile()) {
            final byte[] b = FileUtils.readAll(cached);
            if (isAnalog(b)) {
                return b;
            }
        }
        final List<FitCloudDialTemplates.Template> dials = FitCloudDialTemplates.listMarket(hardwareInfo, lcd, toolVersion);
        dials.sort((a, b) -> Integer.compare(a.binSize, b.binSize));
        for (final FitCloudDialTemplates.Template dial : dials) {
            if (!isAnalog(FitCloudDialTemplates.head(dial.binUrl, HEAD_BYTES))) {
                continue;
            }
            final byte[] b = FitCloudDialTemplates.download(dial.binUrl);
            if (!isAnalog(b)) {
                continue;
            }
            LOG.info("Analog base dial {} ({} bytes)", dial.name, b.length);
            try (FileOutputStream out = new FileOutputStream(cached)) {
                out.write(b);
            }
            return b;
        }
        throw new IOException("no analog dial among " + dials.size() + " for lcd " + lcd);
    }

    /** The base dial with our background, preview and hands; the watch turns the hands. */
    public static byte[] build(final byte[] base, final Bitmap background, final Bitmap preview) throws IOException {
        final Layout l = Layout.of(base);
        if (l == null || !l.analog()) {
            throw new IOException("not an analog dial");
        }
        final int dataStart = BASE + (int) u32(base, l.header + 28);
        final int charTable = BASE + (int) u32(base, l.header + 16);
        final int screen = Math.min(u16(base, BASE + 32), u16(base, BASE + 34));
        final byte[] head = Arrays.copyOf(base, dataStart);
        final int oldBitmaps = u16(base, l.header + 12);
        Arrays.fill(head, l.controls, l.controls + l.count * RECORD, (byte) 0);
        Arrays.fill(head, l.bitmapTable, l.bitmapTable + oldBitmaps * ENTRY, (byte) 0);

        final Bitmaps bitmaps = new Bitmaps(head, l.bitmapTable, dataStart - BASE, (charTable - l.bitmapTable) / ENTRY);
        final List<byte[]> records = new ArrayList<>();
        records.add(record(base, l.background, bitmaps.add(background, BPP_RGB565)));
        records.add(record(base, l.preview, bitmaps.add(preview, BPP_PALETTE)));
        for (int hand = AstroHands.HOUR; hand <= AstroHands.SECOND; hand++) {
            final AstroHands.Frames frames = AstroHands.frames(hand, screen / 2f, FRAMES, FRAME_STEP);
            int first = -1;
            for (final Bitmap frame : frames.frames) {
                final int index = bitmaps.add(frame, BPP_PALETTE_ALPHA);
                first = first < 0 ? index : first;
            }
            final byte[] r = record(base, l.pointers[hand], first);
            put16(r, 4, u16(r, 8) - frames.pivotX);
            put16(r, 6, u16(r, 10) - frames.pivotY);
            records.add(r);
        }
        for (int i = 0; i < records.size(); i++) {
            final byte[] r = records.get(i);
            r[0] = (byte) i;
            System.arraycopy(r, 0, head, l.controls + i * RECORD, RECORD);
        }
        put16(head, l.header + 4, records.size());
        put16(head, l.header + 12, bitmaps.count);
        put16(head, l.header + 32, 1);

        final byte[] data = bitmaps.data.toByteArray();
        final byte[] out = Arrays.copyOf(head, head.length + data.length);
        System.arraycopy(data, 0, out, head.length, data.length);
        put32(out, 50, out.length - 512);
        put32(out, 66, out.length - 512);
        put32(out, 520, out.length - BASE);
        put32(out, BASE + 12, out.length - BASE - 4);
        FitCloudDialPatcher.writeCrc(out);
        LOG.info("Analog dial: {} bitmaps, {} bytes", bitmaps.count, out.length);
        return out;
    }

    private static byte[] record(final byte[] base, final int control, final int bitmap) {
        final byte[] r = Arrays.copyOfRange(base, control, control + RECORD);
        put16(r, 12, bitmap);
        return r;
    }

    /** Appends encoded bitmaps after the header and fills in the bitmap table. */
    private static final class Bitmaps {
        final byte[] head;
        final int table;
        final int capacity;
        final ByteArrayOutputStream data = new ByteArrayOutputStream();
        int next;
        int count;

        Bitmaps(final byte[] head, final int table, final int start, final int capacity) {
            this.head = head;
            this.table = table;
            this.next = start;
            this.capacity = capacity;
        }

        int add(final Bitmap bitmap, final int bpp) throws IOException {
            if (count >= capacity) {
                throw new IOException("too many bitmaps for the dial table");
            }
            final int w = bitmap.getWidth();
            final int h = bitmap.getHeight();
            final int[] pixels = new int[w * h];
            bitmap.getPixels(pixels, 0, w, 0, 0, w, h);
            final byte[] blob = bpp == BPP_RGB565 ? rgb565(pixels, w, h, next) : paletted(pixels, w, h, next, bpp == BPP_PALETTE_ALPHA);
            final int e = table + count * ENTRY;
            put16(head, e, count);
            head[e + 2] = (byte) bpp;
            head[e + 3] = (byte) (bpp == BPP_RGB565 ? COMPRESSION_NONE : COMPRESSION_RLE);
            put16(head, e + 4, w);
            put16(head, e + 6, h);
            put32(head, e + 8, next);
            data.write(blob, 0, blob.length);
            next += blob.length;
            return count++;
        }
    }

    // Uncompressed rows, RGB565 high byte first.
    static byte[] rgb565(final int[] pixels, final int w, final int h, final int start) {
        final int table = (h + 1) * 4;
        final int stride = align4(w * 2);
        final byte[] out = new byte[table + stride * h];
        for (int y = 0; y <= h; y++) {
            put32(out, y * 4, start + table + y * stride);
        }
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                final int p = pixels[y * w + x];
                out[table + y * stride + x * 2] = (byte) hi565(p);
                out[table + y * stride + x * 2 + 1] = (byte) lo565(p);
            }
        }
        return out;
    }

    static byte[] paletted(final int[] pixels, final int w, final int h, final int start, final boolean alpha) {
        // With alpha, index 0 is kept for clear pixels and the colours come from the visible ones only.
        final int[] visible = alpha ? opaque(pixels) : pixels;
        final int[] found = Palette.of(visible.length == 0 ? new int[]{0xFF000000} : visible, alpha ? 255 : 256);
        final int[] palette = alpha ? new int[found.length + 1] : found;
        if (alpha) {
            palette[0] = 0xFF000000;
            System.arraycopy(found, 0, palette, 1, found.length);
        }
        final int px = alpha ? 2 : 1;
        final int[] codes = new int[pixels.length];
        final Map<Integer, Integer> nearest = new HashMap<>();
        for (int i = 0; i < pixels.length; i++) {
            final int p = pixels[i];
            final int a = p >>> 24;
            if (alpha && a == 0) {
                codes[i] = CLEAR << 8;
                continue;
            }
            final int rgb = p | 0xFF000000;
            Integer index = nearest.get(rgb);
            if (index == null) {
                index = alpha ? 1 + Palette.nearest(found, rgb) : Palette.nearest(palette, rgb);
                nearest.put(rgb, index);
            }
            codes[i] = alpha ? index | (CLEAR - Math.round(a * CLEAR / 255f)) << 8 : index;
        }

        final ByteArrayOutputStream rows = new ByteArrayOutputStream();
        final int table = (h + 1) * 4;
        final int paletteBytes = align4(4 + palette.length * 2);
        final int[] offsets = new int[h + 1];
        for (int y = 0; y < h; y++) {
            offsets[y] = start + table + paletteBytes + rows.size();
            encodeRow(rows, codes, y * w, w, px);
        }
        offsets[h] = start + table + paletteBytes + rows.size();

        final byte[] out = new byte[table + paletteBytes + rows.size()];
        for (int y = 0; y <= h; y++) {
            put32(out, y * 4, offsets[y]);
        }
        put16(out, table, palette.length);
        for (int i = 0; i < palette.length; i++) {
            out[table + 4 + i * 2] = (byte) hi565(palette[i]);
            out[table + 5 + i * 2] = (byte) lo565(palette[i]);
        }
        final byte[] encoded = rows.toByteArray();
        System.arraycopy(encoded, 0, out, table + paletteBytes, encoded.length);
        return out;
    }

    private static void encodeRow(final ByteArrayOutputStream out, final int[] codes, final int from, final int w, final int px) {
        final int start = out.size();
        int x = 0;
        int literal = -1;
        while (x < w) {
            int run = 1;
            while (x + run < w && run < 0xFFF && codes[from + x + run] == codes[from + x]) {
                run++;
            }
            if (run >= 3) {
                if (literal >= 0) {
                    literal(out, codes, from, literal, x, px);
                    literal = -1;
                }
                out.write(run & 0xFF);
                out.write(0xF0 | run >> 8);
                writePixel(out, codes[from + x], px);
            } else {
                literal = literal < 0 ? x : literal;
                while (x + run - literal >= 255) {
                    literal(out, codes, from, literal, literal + 255, px);
                    literal += 255;
                }
                literal = literal < x + run ? literal : -1;
            }
            x += run;
        }
        if (literal >= 0) {
            literal(out, codes, from, literal, w, px);
        }
        while ((out.size() - start) % 4 != 0) {
            out.write(0);
        }
    }

    /** Pixels [from, to) of a row as one copy token; at most 255. */
    private static void literal(final ByteArrayOutputStream out, final int[] codes, final int row, final int from,
                                final int to, final int px) {
        out.write(to - from);
        out.write(0);
        for (int i = from; i < to; i++) {
            writePixel(out, codes[row + i], px);
        }
    }

    private static void writePixel(final ByteArrayOutputStream out, final int code, final int px) {
        out.write(code & 0xFF);
        if (px == 2) {
            out.write(code >> 8);
        }
    }

    private static int[] opaque(final int[] pixels) {
        int n = 0;
        for (final int p : pixels) {
            if (p >>> 24 != 0) {
                n++;
            }
        }
        final int[] out = new int[n];
        n = 0;
        for (final int p : pixels) {
            if (p >>> 24 != 0) {
                out[n++] = p | 0xFF000000;
            }
        }
        return out;
    }

    private static int hi565(final int p) {
        return ((p >> 16) & 0xF8) | ((p >> 13) & 0x07);
    }

    private static int lo565(final int p) {
        return ((p >> 5) & 0xE0) | ((p & 0xFF) >> 3);
    }

    private static int align4(final int n) {
        return (n + 3) & ~3;
    }

    private static void put16(final byte[] b, final int o, final int v) {
        b[o] = (byte) v;
        b[o + 1] = (byte) (v >> 8);
    }

    private static void put32(final byte[] b, final int o, final int v) {
        b[o] = (byte) v;
        b[o + 1] = (byte) (v >> 8);
        b[o + 2] = (byte) (v >> 16);
        b[o + 3] = (byte) (v >> 24);
    }

    private static int u16(final byte[] b, final int o) {
        return (b[o] & 0xFF) | (b[o + 1] & 0xFF) << 8;
    }

    private static long u32(final byte[] b, final int o) {
        return (u16(b, o) | (long) u16(b, o + 2) << 16) & 0xFFFFFFFFL;
    }
}
