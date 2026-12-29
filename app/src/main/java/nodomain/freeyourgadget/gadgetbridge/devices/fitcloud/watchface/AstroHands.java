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

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;

import java.util.Calendar;

/**
 * The gold hour, minute and second hands. On the watch they are firmware pointers: one quadrant of
 * pre-rotated frames per hand, which the watch mirrors and turns with its own clock. The same shapes
 * are drawn on the phone previews at the current time.
 */
final class AstroHands {
    static final int HOUR = 0;
    static final int MINUTE = 1;
    static final int SECOND = 2;

    private static final int GOLD = 0xFFE8C36A;
    private static final int DARK = 0xFF1C1408;
    private static final int RED = 0xFFD8452F;

    /** Quadrant frames of one hand; the pivot is where the hand turns, in frame pixels. */
    static final class Frames {
        final Bitmap[] frames;
        final int pivotX;
        final int pivotY;

        Frames(final Bitmap[] frames, final int pivotX, final int pivotY) {
            this.frames = frames;
            this.pivotX = pivotX;
            this.pivotY = pivotY;
        }
    }

    private AstroHands() {
    }

    /** {@code count} frames from 12 o'clock towards 3 o'clock, {@code step} degrees apart. */
    static Frames frames(final int hand, final float radius, final int count, final double step) {
        final float length = length(hand, radius);
        final int margin = (int) Math.ceil(reach(hand, radius)) + 3;
        final int size = (int) Math.ceil(length) + margin + 3;
        final Bitmap[] frames = new Bitmap[count];
        for (int i = 0; i < count; i++) {
            final Bitmap bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            bitmap.eraseColor(Color.TRANSPARENT);
            final Canvas canvas = new Canvas(bitmap);
            canvas.translate(margin, size - margin);
            canvas.rotate((float) (i * step));
            draw(canvas, hand, radius);
            frames[i] = bitmap;
        }
        return new Frames(frames, margin, size - margin);
    }

    /** All three hands at the phone's local time of {@code millis}. */
    static void drawAt(final Canvas canvas, final float cx, final float cy, final float radius, final long millis) {
        final Calendar cal = Calendar.getInstance();
        cal.setTimeInMillis(millis);
        final double seconds = cal.get(Calendar.SECOND);
        final double minutes = cal.get(Calendar.MINUTE) + seconds / 60;
        final double hours = cal.get(Calendar.HOUR) + minutes / 60;
        final double[] angles = {hours * 30, minutes * 6, seconds * 6};
        for (int hand = HOUR; hand <= SECOND; hand++) {
            canvas.save();
            canvas.translate(cx, cy);
            canvas.rotate((float) angles[hand]);
            draw(canvas, hand, radius);
            canvas.restore();
        }
    }

    private static float length(final int hand, final float r) {
        switch (hand) {
            case HOUR:
                return r * 0.50f;
            case MINUTE:
                return r * 0.76f;
            default:
                return r * 0.84f;
        }
    }

    /** How far the hand reaches behind or beside the pivot: tail, width or the centre cap. */
    private static float reach(final int hand, final float r) {
        return hand == SECOND ? r * 0.17f : r * 0.07f;
    }

    // Pivot at the origin, pointing up (negative y). Symmetric about the y axis, so mirrored frames stay right.
    private static void draw(final Canvas c, final int hand, final float r) {
        final float len = length(hand, r);
        final Paint outline = new Paint(Paint.ANTI_ALIAS_FLAG);
        outline.setStyle(Paint.Style.STROKE);
        outline.setStrokeJoin(Paint.Join.ROUND);
        outline.setColor(DARK);
        outline.setStrokeWidth(Math.max(1.5f, r * 0.008f));
        final Paint gold = new Paint(Paint.ANTI_ALIAS_FLAG);
        gold.setColor(GOLD);
        if (hand == SECOND) {
            final Paint red = new Paint(Paint.ANTI_ALIAS_FLAG);
            red.setColor(RED);
            red.setStrokeWidth(Math.max(2f, r * 0.012f));
            red.setStrokeCap(Paint.Cap.ROUND);
            c.drawLine(0, r * 0.15f, 0, -len, red);
            c.drawCircle(0, r * 0.11f, r * 0.028f, red);
            c.drawCircle(0, 0, r * 0.045f, gold);
            c.drawCircle(0, 0, r * 0.045f, outline);
            final Paint pin = new Paint(Paint.ANTI_ALIAS_FLAG);
            pin.setColor(DARK);
            c.drawCircle(0, 0, r * 0.015f, pin);
            return;
        }
        final float half = hand == HOUR ? r * 0.045f : r * 0.03f;
        final float tail = r * 0.06f;
        final Path path = new Path();
        path.moveTo(0, -len);
        path.lineTo(half, -len * 0.78f);
        path.lineTo(half * 0.55f, 0);
        path.lineTo(half * 0.8f, tail);
        path.lineTo(-half * 0.8f, tail);
        path.lineTo(-half * 0.55f, 0);
        path.lineTo(-half, -len * 0.78f);
        path.close();
        c.drawPath(path, gold);
        c.drawPath(path, outline);
        // A darker spine, as on the orloj's gilded hands.
        final Paint spine = new Paint(Paint.ANTI_ALIAS_FLAG);
        spine.setColor(0xFFB08A3A);
        spine.setStrokeWidth(Math.max(1f, r * 0.006f));
        c.drawLine(0, -len * 0.92f, 0, -len * 0.1f, spine);
    }
}
