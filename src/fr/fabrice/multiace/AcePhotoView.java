package fr.fabrice.multiace;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.view.MotionEvent;
import android.view.View;

import java.util.List;

/**
 * Photo de l'ACE Pro avec bobines redessinées OPAQUES par-dessus :
 * chaque compartiment est d'abord recouvert d'un fond sombre plein
 * (reflets des bobines d'exemple compris), puis la bobine réelle
 * est dessinée en couleur pleine et fidèle, flasques sombres et
 * stries de filament. Aucun mélange avec les couleurs d'exemple de
 * la photo (défaut v7.4 : voile semi-transparent). Étiquette
 * T/matériau ; halo emeraude + « En action » uniquement sur la
 * bobine de la tête active pendant une impression. Les autres
 * bobines chargées gardent leur badge T, sans cadre emeraude.
 * Toucher une bobine -> Listener.onSpoolTap.
 */
final class AcePhotoView extends View {

    interface Listener {
        void onSpoolTap(int slotIndex);
    }

    private static final int COLOR_EMERALD = Color.rgb(16, 185, 129); // vert emeraude

    private static Bitmap photoBitmap;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private List<AceStateParser.Slot> slots;
    private int[] headFedBySlot = {-1, -1, -1, -1};
    private int displayBase = 1;
    private boolean printActive;
    private int activeHead = -1;
    private Listener listener;
    private final AcePhotoLogic.TouchTracker touchTracker =
            new AcePhotoLogic.TouchTracker();

    AcePhotoView(Context context) {
        super(context);
        setContentDescription(I18n.t("Photo de l'ACE, toucher une bobine"));
        // Cliquable : sans cela, et sans consommer ACTION_DOWN,
        // Android ne livre pas ACTION_UP (bug v7.4, aucun panneau).
        setClickable(true);
        setFocusable(true);
        if (photoBitmap == null) {
            photoBitmap = BitmapFactory.decodeResource(
                    context.getResources(), R.drawable.ace_photo);
        }
    }

    void setListener(Listener listener) {
        this.listener = listener;
    }

    void setData(List<AceStateParser.Slot> slots, int[] headFedBySlot,
                 int displayBase, boolean printActive, int activeHead) {
        this.slots = slots;
        this.headFedBySlot = headFedBySlot;
        this.displayBase = displayBase;
        this.printActive = printActive;
        this.activeHead = activeHead;
        invalidate();
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec);
        int height = Math.round(width * AcePhotoLogic.PHOTO_ASPECT);
        setMeasuredDimension(width, height);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        paint.setShader(null);
        paint.setStyle(Paint.Style.FILL);
        if (photoBitmap != null) {
            paint.setAlpha(255);
            canvas.drawBitmap(photoBitmap, null, new RectF(0, 0, w, h),
                    paint);
        } else {
            paint.setColor(Color.rgb(23, 27, 33));
            canvas.drawRect(0, 0, w, h, paint);
        }
        float density = getResources().getDisplayMetrics().density;

        // 1) Fond opaque de chaque compartiment, même si un
        // emplacement n'est pas signalé : aucune bobine d'exemple
        // (blanc/noir/rouge/bleu) ne doit rester visible.
        for (int i = 0; i < 4; i++) {
            drawBayBackground(canvas, w, h, i, density);
        }
        if (slots == null) {
            return;
        }
        // 2) Bobines réelles, S1..S4 de gauche à droite.
        for (AceStateParser.Slot slot : slots) {
            int i = slot.slotIndex;
            if (i < 0 || i > 3) {
                continue;
            }
            drawSpool(canvas, w, h, i, slot, density);
        }
        int pressed = touchTracker.pressedSlot();
        if (pressed >= 0) {
            RectF bay = new RectF(AcePhotoLogic.BAY_LEFT[pressed] * w,
                    AcePhotoLogic.BAY_TOP * h,
                    AcePhotoLogic.BAY_RIGHT[pressed] * w,
                    AcePhotoLogic.BAY_BOTTOM * h);
            paint.setShader(null);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Color.argb(64, 16, 185, 129));
            canvas.drawRoundRect(bay, 8 * density, 8 * density, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(3 * density);
            paint.setColor(COLOR_EMERALD);
            canvas.drawRoundRect(bay, 8 * density, 8 * density, paint);
            paint.setStyle(Paint.Style.FILL);
        }
        // 3) Étiquettes et halo « En action » par-dessus.
        for (AceStateParser.Slot slot : slots) {
            int i = slot.slotIndex;
            if (i < 0 || i > 3) {
                continue;
            }
            drawLabel(canvas, w, h, i, slot, density);
        }
    }

    private void drawBayBackground(Canvas canvas, float w, float h,
                                   int i, float density) {
        RectF bay = new RectF(AcePhotoLogic.BAY_LEFT[i] * w,
                AcePhotoLogic.BAY_TOP * h,
                AcePhotoLogic.BAY_RIGHT[i] * w,
                AcePhotoLogic.BAY_BOTTOM * h);
        paint.setShader(new LinearGradient(0, bay.top, 0, bay.bottom,
                Color.rgb(13, 18, 25), Color.rgb(35, 44, 58),
                Shader.TileMode.CLAMP));
        paint.setAlpha(AcePhotoLogic.RENDER_ALPHA);
        canvas.drawRoundRect(bay, 8 * density, 8 * density, paint);
        paint.setShader(null);
        // Séparateurs du capot, redessinés après le fond opaque.
        paint.setColor(Color.argb(255, 52, 60, 72));
        paint.setStrokeWidth(Math.max(1f, density));
        paint.setStyle(Paint.Style.STROKE);
        canvas.drawLine(bay.left, bay.top + 4 * density, bay.left,
                bay.bottom, paint);
        canvas.drawLine(bay.right, bay.top + 4 * density, bay.right,
                bay.bottom, paint);
        paint.setStyle(Paint.Style.FILL);
        // Reflet discret du capot en haut du compartiment seulement,
        // jamais sur le corps de la bobine (couleur fidèle).
        paint.setColor(Color.argb(46, 190, 215, 235));
        canvas.drawRect(bay.left + 3 * density, bay.top + 2 * density,
                bay.right - 3 * density, bay.top + 7 * density, paint);
    }

    private void drawSpool(Canvas canvas, float w, float h, int i,
                           AceStateParser.Slot slot, float density) {
        int kind = AcePhotoLogic.renderKind(slot.isEmpty(), slot.color);
        float left = AcePhotoLogic.SPOOL_LEFT[i] * w;
        float right = AcePhotoLogic.SPOOL_RIGHT[i] * w;
        float top = AcePhotoLogic.SPOOL_TOP * h;
        float bottom = AcePhotoLogic.SPOOL_BOTTOM * h;
        if (kind == AcePhotoLogic.RENDER_EMPTY) {
            // Intérieur vide net : rails latéraux et fond, pas de bobine.
            paint.setColor(Color.rgb(38, 44, 54));
            float railW = 5 * density;
            canvas.drawRoundRect(new RectF(left, top + 10 * density,
                            left + railW, bottom), railW / 2f, railW / 2f,
                    paint);
            canvas.drawRoundRect(new RectF(right - railW,
                            top + 10 * density, right, bottom),
                    railW / 2f, railW / 2f, paint);
            paint.setColor(Color.rgb(28, 34, 44));
            canvas.drawRect(left, bottom - 5 * density, right, bottom,
                    paint);
            return;
        }

        int rgb = AcePhotoLogic.renderRgb(slot.isEmpty(), slot.color);
        int base = Color.rgb(Color.red(rgb), Color.green(rgb),
                Color.blue(rgb));
        float inset = AcePhotoLogic.FILAMENT_INSET * w;
        RectF body = new RectF(left + inset, top + 3 * density,
                right - inset, bottom);

        // Flasques latéraux sombres, plus hauts que le filament.
        float flangeW = inset + 4 * density;
        paint.setColor(Color.rgb(18, 21, 26));
        canvas.drawRoundRect(new RectF(left, top - 5 * density,
                        left + flangeW, bottom), 6 * density, 6 * density,
                paint);
        canvas.drawRoundRect(new RectF(right - flangeW, top - 5 * density,
                        right, bottom), 6 * density, 6 * density, paint);
        paint.setColor(Color.rgb(58, 66, 78));
        canvas.drawRect(left + flangeW - Math.max(1f, density),
                top - 3 * density, left + flangeW, bottom, paint);
        canvas.drawRect(right - flangeW, top - 3 * density,
                right - flangeW + Math.max(1f, density), bottom, paint);

        // Corps filament : couleur pleine opaque, ombrage cylindrique
        // léger (centre = couleur exacte lue dans l'état).
        int dark = shade(base, 0.62f);
        int light = shade(base, 1.16f);
        paint.setShader(new LinearGradient(body.left, 0, body.right, 0,
                new int[]{dark, base, light, base, dark},
                new float[]{0f, 0.28f, 0.5f, 0.72f, 1f},
                Shader.TileMode.CLAMP));
        paint.setAlpha(AcePhotoLogic.RENDER_ALPHA);
        float radius = 9 * density;
        canvas.drawRoundRect(body, radius, radius, paint);
        paint.setShader(null);

        // Stries verticales fines du filament, découpées au corps.
        canvas.save();
        Path clip = new Path();
        clip.addRoundRect(body, radius, radius, Path.Direction.CW);
        canvas.clipPath(clip);
        float stripeStep = Math.max(3f, 2.2f * density);
        paint.setStrokeWidth(Math.max(1f, 0.7f * density));
        paint.setStyle(Paint.Style.STROKE);
        for (float x = body.left + stripeStep; x < body.right;
             x += stripeStep) {
            paint.setColor(Color.argb(52, 0, 0, 0));
            canvas.drawLine(x, body.top, x, body.bottom, paint);
            paint.setColor(Color.argb(30, 255, 255, 255));
            canvas.drawLine(x + stripeStep / 2f, body.top,
                    x + stripeStep / 2f, body.bottom, paint);
        }
        // Dessus de la bobine légèrement plus clair.
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Color.argb(42, 255, 255, 255));
        canvas.drawRect(body.left, body.top, body.right,
                body.top + 6 * density, paint);
        canvas.restore();
        paint.setStyle(Paint.Style.FILL);

        if (kind == AcePhotoLogic.RENDER_UNKNOWN) {
            textPaint.setTypeface(Typeface.DEFAULT_BOLD);
            textPaint.setTextSize(20 * density);
            textPaint.setTextAlign(Paint.Align.CENTER);
            textPaint.setColor(Color.rgb(35, 38, 44));
            canvas.drawText("?", body.centerX(),
                    body.centerY() + 7 * density, textPaint);
        }
    }

    private void drawLabel(Canvas canvas, float w, float h, int i,
                           AceStateParser.Slot slot, float density) {
        float cx = AcePhotoLogic.SPOOL_CENTER_X[i] * w;
        float left = AcePhotoLogic.SPOOL_LEFT[i] * w;
        float right = AcePhotoLogic.SPOOL_RIGHT[i] * w;
        float top = AcePhotoLogic.SPOOL_TOP * h;
        float bottom = AcePhotoLogic.SPOOL_BOTTOM * h;
        boolean loaded = headFedBySlot[i] >= 0;
        boolean active = AcePhotoLogic.inAction(
                headFedBySlot[i], printActive, activeHead);
        boolean unknown = AcePhotoLogic.renderKind(slot.isEmpty(),
                slot.color) == AcePhotoLogic.RENDER_UNKNOWN;

        if (active) {
            paint.setShader(null);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(3 * density);
            paint.setColor(COLOR_EMERALD);
            canvas.drawRoundRect(new RectF(left - 4 * density,
                            top - 9 * density, right + 4 * density,
                            bottom + 4 * density),
                    12 * density, 12 * density, paint);
            paint.setStyle(Paint.Style.FILL);
        }

        // Etiquettes courtes separees, deux lignes dans le
        // compartiment : jamais de chevauchement voisin.
        String line1 = (headFedBySlot[i] >= 0
                ? "T" + (headFedBySlot[i] + 1)
                : String.valueOf(i + displayBase))
                + (slot.isEmpty() ? I18n.t(" · Vide")
                        : slot.material == null || slot.material.isEmpty()
                                ? "" : " · " + slot.material);
        String quantity = slot.isEmpty() ? ""
                : AcePhotoLogic.quantityDetail(slot.remainingPercent,
                        slot.remainingGrams);
        String line2 = !quantity.isEmpty() ? quantity
                : unknown ? I18n.t("Couleur ?") : "";
        float bayLeft = AcePhotoLogic.BAY_LEFT[i] * w;
        float bayRight = AcePhotoLogic.BAY_RIGHT[i] * w;
        float chipW = bayRight - bayLeft - 6 * density;
        float chipH = (line2.isEmpty() ? 22 : 36) * density;
        float chipLeft = bayLeft + 3 * density;
        float chipTop = bottom + 6 * density;
        paint.setColor(active ? Color.argb(235, 6, 60, 44)
                : loaded ? Color.argb(215, 28, 34, 44)
                : Color.argb(215, 13, 16, 22));
        canvas.drawRoundRect(new RectF(chipLeft, chipTop,
                        chipLeft + chipW, chipTop + chipH),
                10 * density, 10 * density, paint);
        if (active) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1.5f * density);
            paint.setColor(COLOR_EMERALD);
            canvas.drawRoundRect(new RectF(chipLeft, chipTop,
                            chipLeft + chipW, chipTop + chipH),
                    10 * density, 10 * density, paint);
            paint.setStyle(Paint.Style.FILL);
        }
        textPaint.setTypeface(Typeface.DEFAULT_BOLD);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setColor(Color.WHITE);
        float size1 = 12 * density;
        textPaint.setTextSize(size1);
        while (size1 > 9 * density
                && textPaint.measureText(line1) > chipW - 8 * density) {
            size1 -= 0.5f * density;
            textPaint.setTextSize(size1);
        }
        canvas.drawText(line1, chipLeft + chipW / 2f,
                chipTop + (line2.isEmpty() ? chipH / 2f + 4 * density
                        : 15 * density), textPaint);
        if (!line2.isEmpty()) {
            float size2 = 11.5f * density;
            textPaint.setTextSize(size2);
            textPaint.setColor(Color.rgb(110, 231, 183));
            while (size2 > 9 * density && textPaint.measureText(line2)
                    > chipW - 8 * density) {
                size2 -= 0.5f * density;
                textPaint.setTextSize(size2);
            }
            canvas.drawText(line2, chipLeft + chipW / 2f,
                    chipTop + 30 * density, textPaint);
        }

        if (active) {
            String action = I18n.t("En action");
            textPaint.setTextSize(11.5f * density);
            float aw = textPaint.measureText(action) + 14 * density;
            float ah = 20 * density;
            float aLeft = Math.max(2 * density,
                    Math.min(w - aw - 2 * density, cx - aw / 2f));
            float aTop = Math.max(2 * density,
                    AcePhotoLogic.BAY_TOP * h - ah - 4 * density);
            paint.setColor(COLOR_EMERALD);
            canvas.drawRoundRect(new RectF(aLeft, aTop, aLeft + aw,
                            aTop + ah), ah / 2f, ah / 2f, paint);
            textPaint.setColor(Color.rgb(4, 32, 22));
            canvas.drawText(action, aLeft + aw / 2f,
                    aTop + ah / 2f + 4 * density, textPaint);
        }
    }

    private static int shade(int color, float factor) {
        return Color.rgb(
                clamp(Math.round(Color.red(color) * factor)),
                clamp(Math.round(Color.green(color) * factor)),
                clamp(Math.round(Color.blue(color) * factor)));
    }

    private static int clamp(int value) {
        return Math.max(0, Math.min(255, value));
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (getWidth() <= 0 || getHeight() <= 0) {
            return super.onTouchEvent(event);
        }
        float fx = event.getX() / getWidth();
        float fy = event.getY() / getHeight();
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                int slot = touchTracker.onDown(fx, fy);
                if (slot < 0) {
                    return super.onTouchEvent(event);
                }
                // Consommer DOWN : indispensable pour recevoir UP.
                // Empêcher aussi le ScrollView parent de voler le geste.
                if (getParent() != null) {
                    getParent().requestDisallowInterceptTouchEvent(true);
                }
                setPressed(true);
                invalidate(); // surbrillance immédiate
                return true;
            }
            case MotionEvent.ACTION_MOVE:
                return touchTracker.pressedSlot() >= 0;
            case MotionEvent.ACTION_UP: {
                int slot = touchTracker.onUp(fx, fy);
                setPressed(false);
                invalidate();
                if (slot >= 0 && listener != null) {
                    performClick();
                    listener.onSpoolTap(slot);
                }
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                touchTracker.onCancel();
                setPressed(false);
                invalidate();
                return true;
            default:
                return super.onTouchEvent(event);
        }
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }
}
