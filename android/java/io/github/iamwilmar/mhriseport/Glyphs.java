package io.github.iamwilmar.mhriseport;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;

// The touch controls, drawn with paths (no images): Neon Biohazard (frame 11, approved 2026-12-05). Each control is a
// see-through near-black well with a thin violet -> cyan gradient edge; the letters white, bold, with a shadow.
// Pressed, the well lights up violet and the halo brightens. alpha (0..255) is the whole control's opacity.
final class Glyphs {
    // The layout editor's bar: PANEL its background, EDGE / ACCENT its outline and highlights, TEXT, DARK_TEXT
    static final int WINE = 0xFF0E1826, DEEP = 0xFF07101A, BRONZE = 0xFF4A9BEA, GOLD = 0xFF7CC4FF, CREAM = 0xFFEAF4FF;
    // Neon Biohazard (the task's exact palette): bg #07070D, panel #0C0C18, row #14141F, violet #A855F7,
    // cyan #22D3EE, text #EAF2FC, dim #9A93B8.
    // INK the letters, RING the bright edge, RIM the halo, WELL the glass, LIT a pressed well, GLOW the pressed light,
    // ARM the d-pad's keys, ARM_LIT a key pressed, DIM the faint key edges
    static final int VIOLET = 0xFFA855F7, CYAN = 0xFF22D3EE, DIM = 0xFF9A93B8;
    static final int INK = 0xFFEAF2FC, RING = 0xFF22D3EE, RIM = 0xFFA855F7, WELL = 0xFF0C0C18, LIT = 0xFF5B21B6,
            GLOW = 0xFF22D3EE, ARM = 0xFF14141F, ARM_LIT = 0xFFA855F7;

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint edge = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final Paint imagePaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final RectF box = new RectF();

    Glyphs() {
        fill.setStyle(Paint.Style.FILL);
        edge.setStyle(Paint.Style.STROKE);
        ink.setStyle(Paint.Style.FILL);
        ink.setStrokeCap(Paint.Cap.ROUND);
        ink.setStrokeJoin(Paint.Join.ROUND);
        text.setTextAlign(Paint.Align.CENTER);
        text.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
    }

    private static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | ((((color >>> 24) * alpha) / 255) << 24);
    }
    private static int fade(int color, int alpha, float k) {
        return withAlpha(color, Math.max(0, Math.min(255, Math.round(alpha * k))));
    }

    // The MOD pill's biohazard (res/drawable/ic_rail_biohazard.xml), set by TouchPad, tinted cyan there
    android.graphics.drawable.Drawable biohazard;

    // A violet -> cyan gradient, with the control's alpha baked in (a shader ignores the paint's alpha on its own)
    private android.graphics.LinearGradient fillGradient(float x0, float y0, float x1, float y1, int alpha) {
        return new android.graphics.LinearGradient(x0, y0, x1, y1, withAlpha(VIOLET, alpha), withAlpha(CYAN, alpha),
                android.graphics.Shader.TileMode.CLAMP);
    }
    // The same gradient round a circle: cyan on the right, violet on the left (a sweep starts at 3 o'clock)
    private android.graphics.SweepGradient ringGradient(float cx, float cy, int alpha) {
        return new android.graphics.SweepGradient(cx, cy,
                new int[] {withAlpha(CYAN, alpha), withAlpha(VIOLET, alpha), withAlpha(CYAN, alpha)}, null);
    }

    // (the old plate, for what still draws flat: the colours of the new well and rim)
    private void plate(int alpha, boolean pressed, float stroke) {
        fill.setColor(pressed ? fade(LIT, alpha, 0.92f) : fade(WELL, alpha, 0.72f));
        edge.setColor(withAlpha(RING, alpha));
        edge.setStrokeWidth(stroke);
    }
    private int inkColor(int alpha, boolean pressed) { return withAlpha(pressed ? GLOW : INK, alpha); }

    // A letter with its shadow
    private void label(Canvas c, String s, float cx, float cy, float size, int color) {
        text.setTextSize(size);
        Paint.FontMetrics m = text.getFontMetrics();
        float y = cy - (m.ascent + m.descent) / 2;
        text.setColor((0xCC000000 >>> 24) * (color >>> 24) / 255 << 24);
        c.drawText(s, cx + size * 0.04f, y + size * 0.05f, text);
        text.setColor(color);
        c.drawText(s, cx, y, text);
    }

    // The round body: a soft shadow, the glass well, the gradient edge and the violet halo round it; pressed,
    // the well lit violet and the halo stronger. well: a colour of the player's for the well (0: the glass); outline: the
    // edge's width (0: none)
    void disc(Canvas c, float cx, float cy, float r, boolean pressed, int alpha, int well, float outline) {
        fill.setColor(fade(0xFF000000, alpha, 0.35f));
        c.drawCircle(cx, cy + r * 0.06f, r * 1.02f, fill);
        fill.setColor(pressed ? fade(LIT, alpha, 0.9f) : fade(well != 0 ? well : WELL, alpha, well != 0 ? 0.9f : 0.66f));
        c.drawCircle(cx, cy, r, fill);
        if (outline > 0) {
            edge.setColor(fade(RIM, alpha, pressed ? 0.55f : 0.28f));
            edge.setStrokeWidth(r * 0.09f * outline);
            c.drawCircle(cx, cy, r * 1.04f, edge);
            edge.setShader(ringGradient(cx, cy, alpha));
            edge.setStrokeWidth(r * 0.045f * outline);
            c.drawCircle(cx, cy, r * 0.98f, edge);
            edge.setShader(null);
        }
        if (pressed) glow(c, cx, cy, r, alpha);
    }

    private void glow(Canvas c, float cx, float cy, float r, int alpha) {
        edge.setColor(fade(GLOW, alpha, 0.6f));
        edge.setStrokeWidth(r * 0.07f);
        c.drawCircle(cx, cy, r * 1.1f, edge);
        edge.setColor(fade(GLOW, alpha, 0.2f));
        edge.setStrokeWidth(r * 0.08f);
        c.drawCircle(cx, cy, r * 1.2f, edge);
    }

    // The same body for any outline (a rounded rectangle, a trigger): path is the shape, k its "radius" for the widths
    private void body(Canvas c, Path shape, float k, boolean pressed, int alpha, int well, float outline) {
        c.save();
        c.translate(0, k * 0.07f);
        fill.setColor(fade(0xFF000000, alpha, 0.35f));
        c.drawPath(shape, fill);
        c.restore();
        fill.setColor(pressed ? fade(LIT, alpha, 0.9f) : fade(well != 0 ? well : WELL, alpha, well != 0 ? 0.9f : 0.66f));
        c.drawPath(shape, fill);
        if (outline > 0) {
            android.graphics.RectF b = new android.graphics.RectF();
            shape.computeBounds(b, true);
            edge.setColor(fade(RIM, alpha, pressed ? 0.55f : 0.28f));
            edge.setStrokeWidth(k * 0.12f * outline);
            c.drawPath(shape, edge);
            edge.setShader(fillGradient(b.left, b.top, b.right, b.top, alpha));
            edge.setStrokeWidth(k * 0.05f * outline);
            c.drawPath(shape, edge);
            edge.setShader(null);
        }
    }

    // The function icon (Controls.ICONS, 0: none) the next face / shoulder / combo draws. TouchPad sets it before
    // each of those and clears it after.
    int hint;

    // A, B, X, Y: the round body with its letter, a small function icon under it; A (grad) filled with the
    // violet -> cyan gradient, the others dark glass with the gradient ring (frame 11)
    void face(Canvas c, float cx, float cy, float r, String letter, boolean pressed, int alpha, boolean grad) {
        if (grad) {
            fill.setColor(fade(0xFF000000, alpha, 0.35f));
            c.drawCircle(cx, cy + r * 0.06f, r * 1.02f, fill);
            fill.setShader(fillGradient(cx - r, cy - r, cx + r, cy + r, alpha));
            c.drawCircle(cx, cy, r, fill);
            fill.setShader(null);
            edge.setShader(ringGradient(cx, cy, alpha));
            edge.setStrokeWidth(r * 0.045f);
            c.drawCircle(cx, cy, r * 0.98f, edge);
            edge.setShader(null);
            if (pressed) glow(c, cx, cy, r, alpha);
        } else {
            disc(c, cx, cy, r, pressed, alpha, 0, 1);
        }
        int ink = inkColor(alpha, pressed);
        if (hint > 0) {  // (the letter, the icon small under it)
            label(c, letter, cx, cy, r * 0.95f, ink);
            icon(c, cx, cy + r * 0.62f, r * 0.15f, hint, ink);
            return;
        }
        label(c, letter, cx, cy, r * 0.95f, ink);
    }

    // Where dragging aims: a faint crosshair with four arrows out of it, and what it does under it
    void aimHint(Canvas c, float cx, float cy, float r, int alpha, String text) {
        int color = withAlpha(INK, alpha);
        icon(c, cx, cy, r * 0.45f, 9, color);
        ink.setColor(color);
        for (int i = 0; i < 4; i++) {  // (the arrows: right, down, left, up)
            float dx = i == 0 ? 1 : i == 2 ? -1 : 0, dy = i == 1 ? 1 : i == 3 ? -1 : 0;
            float tx = cx + dx * r * 0.95f, ty = cy + dy * r * 0.95f, b = r * 0.72f, w = r * 0.13f;
            path.reset();
            path.moveTo(tx, ty);
            path.lineTo(cx + dx * b - dy * w, cy + dy * b + dx * w);
            path.lineTo(cx + dx * b + dy * w, cy + dy * b - dx * w);
            path.close();
            c.drawPath(path, ink);
        }
        if (text != null) label(c, text, cx, cy + r * 1.35f, r * 0.30f, color);
    }

    // L, R: a tab with an arrow to its outer side; ZL, ZR: a trigger, its outer end higher and round
    void shoulder(Canvas c, float cx, float cy, float w, float h, String name, boolean trigger, boolean left, boolean pressed,
                  int alpha) {
        Path shape = new Path();
        float l = cx - w / 2, r = cx + w / 2, t = cy - h / 2, b = cy + h / 2;
        if (trigger) {  // (a rounded slab, its outer top corner cut on a slope)
            float rad = h * 0.28f, cut = h * 0.42f;
            if (left) {
                shape.moveTo(l + cut, t);
                shape.lineTo(r - rad, t);
                shape.quadTo(r, t, r, t + rad);
                shape.lineTo(r, b - rad);
                shape.quadTo(r, b, r - rad, b);
                shape.lineTo(l + rad, b);
                shape.quadTo(l, b, l, b - rad);
                shape.lineTo(l, t + cut);
            } else {
                shape.moveTo(r - cut, t);
                shape.lineTo(r, t + cut);
                shape.lineTo(r, b - rad);
                shape.quadTo(r, b, r - rad, b);
                shape.lineTo(l + rad, b);
                shape.quadTo(l, b, l, b - rad);
                shape.lineTo(l, t + rad);
                shape.quadTo(l, t, l + rad, t);
            }
            shape.close();
        } else {
            box.set(l, t, r, b);
            shape.addRoundRect(box, h * 0.5f, h * 0.5f, Path.Direction.CW);
        }
        body(c, shape, h / 2, pressed, alpha, 0, 1);
        int inkC = inkColor(alpha, pressed);
        float tx = cx;
        if (!trigger) {  // (the arrow, toward the screen's edge it sits by)
            float d = left ? -1 : 1, ax = cx + d * w * 0.34f, ch = h * 0.17f;
            path.reset();
            path.moveTo(ax + d * ch * 0.8f, cy);
            path.lineTo(ax - d * ch * 0.3f, cy - ch);
            path.lineTo(ax - d * ch * 0.3f, cy + ch);
            path.close();
            ink.setColor(withAlpha(pressed ? GLOW : RING, alpha));
            c.drawPath(path, ink);
            tx = cx - d * w * 0.07f;
        }
        float ty = cy;
        if (hint > 0) {  // (the icon on the left, its name beside it — frame 11, the same on both sides)
            float ix = cx - h * (trigger ? 0.48f : 0.38f);
            if (hint == 11) {  // (fire: a dot, not the bullet — frame 11)
                ink.setColor(withAlpha(CYAN, alpha));
                c.drawCircle(ix, ty, h * 0.10f, ink);
            } else {
                icon(c, ix, ty, h * (trigger ? 0.18f : 0.19f), hint, withAlpha(CYAN, alpha));
            }
            label(c, name, cx + h * (trigger ? 0.05f : 0.16f), ty, h * (trigger ? 0.36f : 0.55f), inkC);
            return;
        }
        label(c, name, tx, ty, h * 0.55f, inkC);
    }

    // Small round buttons: − and + (their bars), the menu (a gear), L3 and R3 (just their name — frame 11)
    enum Small { MINUS, PLUS, MENU, L3, R3 }

    void small(Canvas c, float cx, float cy, float r, Small kind, boolean pressed, int alpha) {
        disc(c, cx, cy, r, pressed, alpha, 0, 1);
        int color = inkColor(alpha, pressed);
        ink.setColor(color);
        float bar = r * 0.46f, thick = r * 0.15f;
        switch (kind) {
            case MINUS:
                box.set(cx - bar, cy - thick / 2, cx + bar, cy + thick / 2);
                c.drawRoundRect(box, thick / 2, thick / 2, ink);
                break;
            case PLUS:
                box.set(cx - bar, cy - thick / 2, cx + bar, cy + thick / 2);
                c.drawRoundRect(box, thick / 2, thick / 2, ink);
                box.set(cx - thick / 2, cy - bar, cx + thick / 2, cy + bar);
                c.drawRoundRect(box, thick / 2, thick / 2, ink);
                break;
            case MENU:
                gear(c, cx, cy, r * 0.56f, color, pressed ? LIT : WELL, alpha);
                break;
            case L3:
            case R3:
                label(c, kind == Small.L3 ? "L3" : "R3", cx, cy, r * 0.55f, color);
                break;
        }
    }

    // The top bar's pills (MOD / − / gear / +): a dark pill with a gradient border, its icon in cyan (frame 11).
    // MINUS and PLUS keep the bars of small(); the gear is cyan; MOD is the biohazard drawable (or its letters).
    static final int TOP_MOD = 0, TOP_MINUS = 1, TOP_MENU = 2, TOP_PLUS = 3;

    void topPill(Canvas c, float cx, float cy, float r, int kind, boolean pressed, int alpha) {
        float w = r * 1.42f, h = r * 1.07f;
        box.set(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2);
        path.reset();
        path.addRoundRect(box, h * 0.30f, h * 0.30f, Path.Direction.CW);
        body(c, path, h / 2, pressed, alpha, 0, 1);
        int color = inkColor(alpha, pressed);
        float bar = r * 0.46f, thick = r * 0.15f;
        switch (kind) {
            case TOP_MINUS:
                ink.setColor(color);
                box.set(cx - bar, cy - thick / 2, cx + bar, cy + thick / 2);
                c.drawRoundRect(box, thick / 2, thick / 2, ink);
                break;
            case TOP_PLUS:
                ink.setColor(color);
                box.set(cx - bar, cy - thick / 2, cx + bar, cy + thick / 2);
                c.drawRoundRect(box, thick / 2, thick / 2, ink);
                box.set(cx - thick / 2, cy - bar, cx + thick / 2, cy + bar);
                c.drawRoundRect(box, thick / 2, thick / 2, ink);
                break;
            case TOP_MENU:
                gear(c, cx, cy, r * 0.34f, withAlpha(CYAN, alpha), pressed ? LIT : WELL, alpha);
                break;
            default:  // TOP_MOD
                if (biohazard != null) {
                    float s = r * 0.31f;
                    biohazard.setAlpha(alpha);
                    biohazard.setBounds(Math.round(cx - s), Math.round(cy - s), Math.round(cx + s), Math.round(cy + s));
                    biohazard.draw(c);
                } else {
                    label(c, "MOD", cx, cy, r * 0.42f, color);
                }
                break;
        }
    }

    // The aim assist's switch: a pill with a crosshair and ON / OFF; on, the pill lit violet (frame 11's MIRA pill)
    void aimToggle(Canvas c, float cx, float cy, float r, boolean on, boolean pressed, int alpha) {
        float w = r * 2.4f, h = r * 1.4f;
        box.set(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2);
        path.reset();
        path.addRoundRect(box, h / 2, h / 2, Path.Direction.CW);
        body(c, path, h / 2, on || pressed, alpha, 0, 1);
        int color = on ? withAlpha(INK, alpha) : fade(INK, alpha, 0.55f);
        icon(c, cx - r * 0.55f, cy, r * 0.28f, 9, color);
        label(c, on ? "ON" : "OFF", cx + r * 0.42f, cy, r * 0.32f, color);
    }

    // Un engranaje de ocho dientes con su agujero (el botón del menú)
    void gear(Canvas c, float cx, float cy, float r, int color, int hole, int alpha) {
        path.reset();
        int teeth = 8;
        for (int i = 0; i < teeth * 2; i++) {
            double a0 = Math.PI * 2 * i / (teeth * 2) - Math.PI / (teeth * 2);
            double a1 = a0 + Math.PI / teeth;
            float rr = i % 2 == 0 ? r : r * 0.76f;
            float x0 = cx + (float) Math.cos(a0) * rr, y0 = cy + (float) Math.sin(a0) * rr;
            if (i == 0) path.moveTo(x0, y0);
            else path.lineTo(x0, y0);
            path.lineTo(cx + (float) Math.cos(a1) * rr, cy + (float) Math.sin(a1) * rr);
        }
        path.close();
        ink.setColor(color);
        c.drawPath(path, ink);
        ink.setColor(withAlpha(hole, alpha));
        c.drawCircle(cx, cy, r * 0.34f, ink);
    }

    // The d-pad: a chamfered plate with four rounded keys, cyan triangles; dirs, the keys pressed (bit 0 up, 1 down,
    // 2 left, 3 right). plateColor, outline, picture and ownShape as in custom (a picture is cut to the plate, or
    // alone in its own shape; it darkens while a key is pressed)
    void dpad(Canvas c, float cx, float cy, float half, int dirs, int alpha, int plateColor, float outline,
              android.graphics.Bitmap picture, boolean ownShape) {
        if (picture != null && ownShape) {
            fitted(picture, cx, cy, half);
            drawPicture(c, picture, alpha, dirs != 0);
            return;
        }
        // (the plate: dark glass with a violet -> cyan edge)
        float round = half * 0.18f;
        box.set(cx - half, cy - half, cx + half, cy + half);
        path.reset();
        path.addRoundRect(box, round, round, Path.Direction.CW);
        fill.setColor(fade(plateColor != 0 ? plateColor : WELL, alpha, plateColor != 0 ? 0.9f : 0.66f));
        c.drawPath(path, fill);
        if (outline > 0) {
            edge.setShader(fillGradient(cx - half, cy, cx + half, cy, alpha));
            edge.setStrokeWidth(half * 0.03f * outline);
            c.drawPath(path, edge);
            edge.setShader(null);
        }
        float kh = half * 0.28f, at = half * 0.64f;
        if (picture != null) {  // (the picture has its own arrows, or none: only the pressed keys over it)
            c.save();
            c.clipPath(path);
            imagePaint.setAlpha(alpha);
            c.drawBitmap(picture, null, box, imagePaint);
            c.restore();
            for (int d = 0; d < 4; d++) {
                if ((dirs & (1 << d)) == 0) continue;
                float kx = cx + (d == 2 ? -at : d == 3 ? at : 0), ky = cy + (d == 0 ? -at : d == 1 ? at : 0);
                box.set(kx - kh, ky - kh, kx + kh, ky + kh);
                fill.setColor(fade(ARM_LIT, alpha, 0.45f));
                c.drawRoundRect(box, kh * 0.3f, kh * 0.3f, fill);
            }
            if (dirs != 0) glow(c, cx, cy, half, alpha / 2);
            return;
        }
        for (int d = 0; d < 4; d++) {
            boolean lit = (dirs & (1 << d)) != 0;
            float kx = cx + (d == 2 ? -at : d == 3 ? at : 0), ky = cy + (d == 0 ? -at : d == 1 ? at : 0);
            box.set(kx - kh, ky - kh, kx + kh, ky + kh);
            fill.setColor(fade(lit ? ARM_LIT : ARM, alpha, lit ? 0.85f : 0.9f));
            c.drawRoundRect(box, kh * 0.3f, kh * 0.3f, fill);
            edge.setColor(fade(DIM, alpha, 0.5f));
            edge.setStrokeWidth(half * 0.02f);
            c.drawRoundRect(box, kh * 0.3f, kh * 0.3f, edge);
            float sx = d == 2 ? -1 : d == 3 ? 1 : 0, sy = d == 0 ? -1 : d == 1 ? 1 : 0;
            float s2 = half * 0.13f, tip = at + half * 0.14f, bs = at - half * 0.10f;
            path.reset();
            path.moveTo(cx + sx * tip, cy + sy * tip);
            path.lineTo(cx + sx * bs + sy * s2, cy + sy * bs + sx * s2);
            path.lineTo(cx + sx * bs - sy * s2, cy + sy * bs - sx * s2);
            path.close();
            ink.setColor(withAlpha(CYAN, alpha));
            c.drawPath(path, ink);
        }
        if (dirs != 0) glow(c, cx, cy, half, alpha / 2);
    }

    // Un stick: la base con un aro en gradiente violeta -> ciano, y la seta en gradiente con un punto blanco donde va
    // el dedo (kx, ky de -1 a 1, y hacia abajo positivo); con un dedo encima la seta lleva un aro ciano, y mientras
    // es L3 / R3 también. shape (Controls.SHAPES, 0 or 1 a circle) and plateColor are the base's, outline the width
    // of its edges; picture is the knob, cut round or (ownShape) alone in its own shape
    void stick(Canvas c, float cx, float cy, float r, float kx, float ky, boolean held, boolean pressed, int alpha,
               int shape, int plateColor, float outline, android.graphics.Bitmap picture, boolean ownShape) {
        float round = shape <= 1 ? r : shape == 2 ? r * 0.38f : r * 0.08f;
        box.set(cx - r, cy - r, cx + r, cy + r);
        // (the base: faint dark glass, a gradient ring)
        fill.setColor(plateColor != 0 ? fade(plateColor, alpha, 0.7f) : fade(WELL, alpha, held ? 0.5f : 0.32f));
        c.drawRoundRect(box, round, round, fill);
        if (outline > 0) {
            edge.setShader(ringGradient(cx, cy, alpha));
            edge.setStrokeWidth(r * 0.035f * outline);
            float in = r * 0.02f;
            box.set(cx - r + in, cy - r + in, cx + r - in, cy + r - in);
            c.drawRoundRect(box, Math.max(0, round - in), Math.max(0, round - in), edge);
            edge.setShader(null);
        }
        float knob = r * 0.48f, x = cx + kx * (r - knob * 0.6f), y = cy + ky * (r - knob * 0.6f);
        if (picture != null) {
            if (ownShape) {
                fitted(picture, x, y, knob);
                drawPicture(c, picture, alpha, pressed);
            } else {
                path.reset();
                path.addCircle(x, y, knob, Path.Direction.CW);
                c.save();
                c.clipPath(path);
                box.set(x - knob, y - knob, x + knob, y + knob);
                imagePaint.setAlpha(pressed ? alpha * 6 / 10 : held ? alpha : alpha * 9 / 10);
                c.drawBitmap(picture, null, box, imagePaint);
                c.restore();
                if (outline > 0) {
                    edge.setColor(withAlpha(pressed ? GLOW : RING, alpha));
                    edge.setStrokeWidth(knob * 0.1f * outline);
                    c.drawCircle(x, y, knob, edge);
                }
            }
            return;
        }
        fill.setShader(fillGradient(x - knob, y - knob, x + knob, y + knob, alpha));
        c.drawCircle(x, y, knob, fill);
        fill.setShader(null);
        ink.setColor(withAlpha(INK, alpha));
        c.drawCircle(x, y, knob * 0.17f, ink);
        if (held || pressed) {  // (a finger on it: a cyan ring round the knob)
            edge.setColor(fade(GLOW, alpha, 0.8f));
            edge.setStrokeWidth(knob * 0.06f * Math.max(outline, 0.5f));
            c.drawCircle(x, y, knob * 0.98f, edge);
        }
    }

    // A button with the look chosen in the layout editor: shape 1 a circle, 2 a rounded square, 3 a square; an icon
    // (Controls.ICONS, 0 none) or its text; hold (tap to hold) a small diamond at the top right
    // plateColor: a fill instead of the wine (0: the wine); picture: the player's image, filling the shape (with it the
    // letters and icon aren't drawn; pressed, it darkens)
    void custom(Canvas c, float cx, float cy, float r, int shape, int icon, String text, boolean hold, boolean pressed,
                int alpha, int plateColor, android.graphics.Bitmap picture, float outline, boolean ownShape) {
        float round = shape == 1 ? r : shape == 2 ? r * 0.38f : r * 0.08f;
        box.set(cx - r, cy - r, cx + r, cy + r);
        if (picture == null) {  // (the glass body: round, or the same layers in the chosen square)
            if (shape == 1) {
                disc(c, cx, cy, r, pressed, alpha, plateColor, outline);
            } else {
                Path shapePath = new Path();
                shapePath.addRoundRect(new RectF(cx - r, cy - r, cx + r, cy + r), round, round, Path.Direction.CW);
                body(c, shapePath, r, pressed, alpha, plateColor, outline);
            }
        }
        plate(alpha, pressed, r * 0.07f * outline);
        if (plateColor != 0 && !pressed) fill.setColor(withAlpha(plateColor, alpha * 9 / 10));
        box.set(cx - r, cy - r, cx + r, cy + r);
        if (picture == null) {
            // (drawn above)
        } else if (ownShape) {
            // (the picture alone, in its own shape and proportions inside the button's square: no plate, no edge; pressed
            // it darkens)
            fitted(picture, cx, cy, r);
            drawPicture(c, picture, alpha, pressed);
        } else {
            if (plateColor != 0 || pressed) c.drawRoundRect(box, round, round, fill);
            {  // (clipped to the shape)
                path.reset();
                path.addRoundRect(box, round, round, Path.Direction.CW);
                c.save();
                c.clipPath(path);
                imagePaint.setAlpha(pressed ? alpha * 6 / 10 : alpha);
                c.drawBitmap(picture, null, box, imagePaint);
                c.restore();
            }
            if (outline > 0) c.drawRoundRect(box, round, round, edge);
        }
        int color = inkColor(alpha, pressed);
        if (picture != null) {
            // (the picture is the label)
        } else if (icon > 0) {
            icon(c, cx, cy, r * 0.55f, icon, color);
        } else if (text == null) {  // (the menu: its gear)
            gear(c, cx, cy, r * 0.56f, color, pressed ? LIT : plateColor != 0 ? plateColor : WELL, alpha);
        } else {
            float size = r * (text.length() <= 2 ? 0.95f : text.length() <= 4 ? 0.62f : text.length() <= 7 ? 0.44f : 0.32f);
            label(c, text, cx, cy, size, color);
        }
        if (hold) {  // (tap to hold: a small dot at the top right)
            ink.setColor(color);
            c.drawCircle(cx + r * 0.62f, cy - r * 0.62f, r * 0.1f, ink);
        }
    }

    // A picture in its own shape, in box (fitted): no plate, no edge; pressed, it darkens
    private void drawPicture(Canvas c, android.graphics.Bitmap picture, int alpha, boolean pressed) {
        imagePaint.setAlpha(alpha);
        imagePaint.setColorFilter(pressed ? new android.graphics.PorterDuffColorFilter(0x90081828,
                android.graphics.PorterDuff.Mode.SRC_ATOP) : null);
        c.drawBitmap(picture, null, box, imagePaint);
        imagePaint.setColorFilter(null);
    }

    // Where a picture in its own shape goes: as large as fits a 2r square, its proportions kept, centred (in box)
    void fitted(android.graphics.Bitmap picture, float cx, float cy, float r) {
        float w = picture.getWidth(), h = picture.getHeight(), k = 2 * r / Math.max(w, h);
        box.set(cx - w * k / 2, cy - h * k / 2, cx + w * k / 2, cy + h * k / 2);
    }
    RectF fittedBox() { return box; }

    // The icons: plain shapes drawn with paths, s half their size
    private void icon(Canvas c, float cx, float cy, float s, int icon, int color) {
        ink.setColor(color);
        edge.setColor(color);
        edge.setStrokeWidth(s * 0.16f);
        path.reset();
        switch (icon) {
            case 1: case 2: case 3: case 4: {  // arrows: up, down, left, right
                float sx = icon == 3 ? -1 : icon == 4 ? 1 : 0, sy = icon == 1 ? -1 : icon == 2 ? 1 : 0;
                // (the head from the tip back to the middle, the shaft from there to the far end)
                path.moveTo(cx + sx * s, cy + sy * s);
                path.lineTo(cx + sy * s * 0.8f, cy + sx * s * 0.8f);
                path.lineTo(cx - sy * s * 0.8f, cy - sx * s * 0.8f);
                path.close();
                c.drawPath(path, ink);
                float half = s * 0.22f;
                float ax = cx - sx * s * 0.9f, ay = cy - sy * s * 0.9f;  // (the shaft's far end)
                box.set(Math.min(ax, cx) - (sx == 0 ? half : 0), Math.min(ay, cy) - (sy == 0 ? half : 0),
                        Math.max(ax, cx) + (sx == 0 ? half : 0), Math.max(ay, cy) + (sy == 0 ? half : 0));
                c.drawRect(box, ink);
                break;
            }
            case 5:  // a five-pointed star
                for (int i = 0; i < 10; i++) {
                    double a = -Math.PI / 2 + Math.PI * i / 5;
                    float rr = i % 2 == 0 ? s : s * 0.42f;
                    float x = cx + (float) Math.cos(a) * rr, y = cy + (float) Math.sin(a) * rr;
                    if (i == 0) path.moveTo(x, y);
                    else path.lineTo(x, y);
                }
                path.close();
                c.drawPath(path, ink);
                break;
            case 6:  // a diamond
                path.moveTo(cx, cy - s);
                path.lineTo(cx + s * 0.75f, cy);
                path.lineTo(cx, cy + s);
                path.lineTo(cx - s * 0.75f, cy);
                path.close();
                c.drawPath(path, ink);
                break;
            case 7:  // a shield: flat top, pointed bottom
                path.moveTo(cx - s * 0.8f, cy - s * 0.8f);
                path.lineTo(cx + s * 0.8f, cy - s * 0.8f);
                path.lineTo(cx + s * 0.8f, cy);
                path.quadTo(cx + s * 0.7f, cy + s * 0.65f, cx, cy + s);
                path.quadTo(cx - s * 0.7f, cy + s * 0.65f, cx - s * 0.8f, cy);
                path.close();
                c.drawPath(path, edge);
                break;
            case 8:  // a blade pointing up, with its guard and grip
                path.moveTo(cx, cy - s);
                path.lineTo(cx + s * 0.2f, cy - s * 0.7f);
                path.lineTo(cx + s * 0.2f, cy + s * 0.35f);
                path.lineTo(cx - s * 0.2f, cy + s * 0.35f);
                path.lineTo(cx - s * 0.2f, cy - s * 0.7f);
                path.close();
                c.drawPath(path, ink);
                box.set(cx - s * 0.6f, cy + s * 0.35f, cx + s * 0.6f, cy + s * 0.5f);
                c.drawRect(box, ink);
                box.set(cx - s * 0.12f, cy + s * 0.5f, cx + s * 0.12f, cy + s);
                c.drawRect(box, ink);
                break;
            case 9:  // a crosshair
                c.drawCircle(cx, cy, s * 0.62f, edge);
                box.set(cx - s, cy - s * 0.07f, cx - s * 0.3f, cy + s * 0.07f);
                c.drawRect(box, ink);
                box.set(cx + s * 0.3f, cy - s * 0.07f, cx + s, cy + s * 0.07f);
                c.drawRect(box, ink);
                box.set(cx - s * 0.07f, cy - s, cx + s * 0.07f, cy - s * 0.3f);
                c.drawRect(box, ink);
                box.set(cx - s * 0.07f, cy + s * 0.3f, cx + s * 0.07f, cy + s);
                c.drawRect(box, ink);
                break;
            case 11: {  // a bullet, point up: the round nose, the case, its rim
                path.moveTo(cx - s * 0.3f, cy - s * 0.25f);
                path.quadTo(cx - s * 0.3f, cy - s, cx, cy - s);
                path.quadTo(cx + s * 0.3f, cy - s, cx + s * 0.3f, cy - s * 0.25f);
                path.close();
                c.drawPath(path, ink);
                box.set(cx - s * 0.3f, cy - s * 0.15f, cx + s * 0.3f, cy + s * 0.75f);
                c.drawRect(box, ink);
                box.set(cx - s * 0.38f, cy + s * 0.82f, cx + s * 0.38f, cy + s);
                c.drawRect(box, ink);
                break;
            }
            case 12:  // a burst: an eight-pointed spiky star (a blow)
                for (int i = 0; i < 16; i++) {
                    double a = -Math.PI / 2 + Math.PI * i / 8;
                    float rr = i % 2 == 0 ? s : s * 0.45f;
                    float x = cx + (float) Math.cos(a) * rr, y = cy + (float) Math.sin(a) * rr;
                    if (i == 0) path.moveTo(x, y);
                    else path.lineTo(x, y);
                }
                path.close();
                c.drawPath(path, ink);
                break;
            case 13: {  // reload: a circle's arrow, most of the way round, its head at the top
                edge.setStyle(Paint.Style.STROKE);
                box.set(cx - s * 0.72f, cy - s * 0.72f, cx + s * 0.72f, cy + s * 0.72f);
                path.addArc(box, -60, 290);
                c.drawPath(path, edge);
                path.reset();
                float hx = cx + s * 0.36f, hy = cy - s * 0.62f;  // (where the arc ends, -60°)
                path.moveTo(hx + s * 0.42f, hy - s * 0.12f);
                path.lineTo(hx - s * 0.08f, hy - s * 0.42f);
                path.lineTo(hx + s * 0.02f, hy + s * 0.28f);
                path.close();
                c.drawPath(path, ink);
                break;
            }
            case 14: {  // a tablet: a capsule on a slant, its two halves
                c.save();
                c.rotate(-40, cx, cy);
                box.set(cx - s, cy - s * 0.42f, cx + s, cy + s * 0.42f);
                c.drawRoundRect(box, s * 0.42f, s * 0.42f, edge);
                box.set(cx - s, cy - s * 0.42f, cx, cy + s * 0.42f);
                path.addRoundRect(box, new float[] {s * 0.42f, s * 0.42f, 0, 0, 0, 0, s * 0.42f, s * 0.42f}, Path.Direction.CW);
                c.drawPath(path, ink);
                c.restore();
                break;
            }
            case 15: {  // a bag: its body and handle
                box.set(cx - s * 0.85f, cy - s * 0.35f, cx + s * 0.85f, cy + s * 0.85f);
                c.drawRoundRect(box, s * 0.2f, s * 0.2f, ink);
                box.set(cx - s * 0.42f, cy - s * 0.9f, cx + s * 0.42f, cy - s * 0.05f);
                path.addArc(box, 180, 180);
                c.drawPath(path, edge);
                break;
            }
            case 16:  // a partner: two heads and shoulders, one behind the other
                for (int k = 0; k < 2; k++) {
                    float ox = cx + (k == 0 ? s * 0.32f : -s * 0.32f), oy = cy + (k == 0 ? -s * 0.08f : s * 0.08f);
                    c.drawCircle(ox, oy - s * 0.42f, s * 0.3f, ink);
                    box.set(ox - s * 0.55f, oy - s * 0.02f, ox + s * 0.55f, oy + s * 1.05f);
                    c.drawArc(box, 180, 180, true, ink);
                }
                break;
            case 17: {  // the route: a map pin
                path.moveTo(cx, cy + s);
                path.cubicTo(cx - s * 0.35f, cy + s * 0.35f, cx - s * 0.75f, cy, cx - s * 0.75f, cy - s * 0.3f);
                path.cubicTo(cx - s * 0.75f, cy - s * 1.05f, cx + s * 0.75f, cy - s * 1.05f, cx + s * 0.75f, cy - s * 0.3f);
                path.cubicTo(cx + s * 0.75f, cy, cx + s * 0.35f, cy + s * 0.35f, cx, cy + s);
                path.close();
                path.addCircle(cx, cy - s * 0.32f, s * 0.28f, Path.Direction.CCW);  // (its hole)
                path.setFillType(Path.FillType.EVEN_ODD);
                c.drawPath(path, ink);
                path.setFillType(Path.FillType.WINDING);
                break;
            }
            case 18:  // swap sides: an arrow to the right above, one to the left below
                for (int k = 0; k < 2; k++) {
                    float d = k == 0 ? 1 : -1, y = cy + (k == 0 ? -s * 0.38f : s * 0.38f);
                    box.set(cx - s * 0.75f, y - s * 0.09f, cx + s * 0.75f, y + s * 0.09f);
                    c.drawRect(box, ink);
                    path.reset();
                    path.moveTo(cx + d * s, y);
                    path.lineTo(cx + d * s * 0.5f, y - s * 0.32f);
                    path.lineTo(cx + d * s * 0.5f, y + s * 0.32f);
                    path.close();
                    c.drawPath(path, ink);
                }
                break;
            case 19:  // pause: two bars
                box.set(cx - s * 0.6f, cy - s * 0.8f, cx - s * 0.18f, cy + s * 0.8f);
                c.drawRect(box, ink);
                box.set(cx + s * 0.18f, cy - s * 0.8f, cx + s * 0.6f, cy + s * 0.8f);
                c.drawRect(box, ink);
                break;
            case 20:  // a menu of items: four squares
                for (int k = 0; k < 4; k++) {
                    float ox = cx + (k % 2 == 0 ? -s * 0.45f : s * 0.45f), oy = cy + (k < 2 ? -s * 0.45f : s * 0.45f);
                    box.set(ox - s * 0.35f, oy - s * 0.35f, ox + s * 0.35f, oy + s * 0.35f);
                    c.drawRect(box, ink);
                }
                break;
            case 21:  // a bolt: quick
                path.moveTo(cx + s * 0.25f, cy - s);
                path.lineTo(cx - s * 0.55f, cy + s * 0.12f);
                path.lineTo(cx - s * 0.02f, cy + s * 0.12f);
                path.lineTo(cx - s * 0.25f, cy + s);
                path.lineTo(cx + s * 0.55f, cy - s * 0.15f);
                path.lineTo(cx + s * 0.02f, cy - s * 0.15f);
                path.close();
                c.drawPath(path, ink);
                break;
            default:  // a dash: two chevrons to the right
                for (int k = 0; k < 2; k++) {
                    float ox = cx - s * 0.45f + k * s * 0.7f;
                    path.reset();
                    path.moveTo(ox - s * 0.3f, cy - s * 0.75f);
                    path.lineTo(ox + s * 0.35f, cy);
                    path.lineTo(ox - s * 0.3f, cy + s * 0.75f);
                    c.drawPath(path, edge);
                }
                break;
        }
    }

    // Un combo: a pill with its function icon (or two rings) on the left and the buttons it presses on the right
    void combo(Canvas c, float cx, float cy, float r, String buttons, boolean pressed, int alpha) {
        float w = r * 1.9f, h = r * 1.05f;
        box.set(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2);
        Path shapePath = new Path();
        shapePath.addRoundRect(box, h / 2, h / 2, Path.Direction.CW);
        body(c, shapePath, h / 2, pressed, alpha, 0, 1);
        int color = inkColor(alpha, pressed);
        if (hint > 0) {
            icon(c, cx - r * 0.55f, cy, r * 0.22f, hint, color);
        } else {
            edge.setColor(color);
            edge.setStrokeWidth(r * 0.05f);
            c.drawCircle(cx - r * 0.72f, cy, r * 0.17f, edge);
            c.drawCircle(cx - r * 0.38f, cy, r * 0.17f, edge);
        }
        float size = r * (buttons.length() <= 3 ? 0.36f : buttons.length() <= 6 ? 0.30f : 0.24f);
        label(c, buttons, cx + r * 0.28f, cy, size, color);
    }
}
