package fr.fabrice.multiace;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

/**
 * Aperçu 3D du G-code tranché (v9.4) : plateau 270 × 270 en
 * perspective, pièce aux couleurs des têtes T1-T4, couches
 * jusqu'au curseur (anciennes en fondu, couche courante vive).
 * Glisser = tourner autour, pincement = zoom, double-tap =
 * recentrer. Boutons Vue 3D / Dessus / Face dans l'écran.
 * Dessin borné : au-delà de ~70 000 segments visibles, on
 * échantillonne les anciennes couches pour rester fluide
 * même sur un G-code de 46 Mo / 750 couches.
 */
final class GcodePreviewView extends View {

    private static final int[] FALLBACK = {
            Color.rgb(16, 185, 129), Color.rgb(45, 212, 191),
            Color.rgb(120, 230, 120), Color.rgb(255, 90, 90),
            Color.rgb(200, 160, 255), Color.rgb(255, 220, 90),
            Color.rgb(120, 255, 220), Color.rgb(240, 240, 240)};

    private static final int MAX_DRAWN_OLD = 70000;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final GcodePreviewLogic.Camera camera =
            new GcodePreviewLogic.Camera();
    private final double[] projA = new double[3];
    private final double[] projB = new double[3];
    private final Path platePath = new Path();
    private GcodePreviewLogic.Preview preview;
    /** Couleurs des bobines sélectionnées, par outil (v10.2). */
    private int[] toolColorOverrides;
    private int[] prefixCounts = new int[0];
    private float frameOffsetX;
    private float frameOffsetY;
    private int layerIndex;

    private float lastTouchX;
    private float lastTouchY;
    private boolean dragging;

    private final ScaleGestureDetector scaleDetector;
    private final GestureDetector gestureDetector;

    GcodePreviewView(Context context) {
        super(context);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        setContentDescription(I18n.t("Aperçu 3D du fichier tranché : ")
                + I18n.t("glisse pour tourner, pince pour zoomer"));
        scaleDetector = new ScaleGestureDetector(context,
                new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    @Override
                    public boolean onScale(
                            ScaleGestureDetector detector) {
                        camera.pinch(detector.getScaleFactor());
                        invalidate();
                        return true;
                    }
                });
        gestureDetector = new GestureDetector(context,
                new GestureDetector.SimpleOnGestureListener() {
                    @Override
                    public boolean onDoubleTap(MotionEvent e) {
                        camera.reset3d();
                        invalidate();
                        return true;
                    }
                });
    }

    void setPreview(GcodePreviewLogic.Preview value) {
        preview = value;
        layerIndex = value == null ? 0
                : Math.max(0, value.layerCount() - 1);
        if (value == null) {
            prefixCounts = new int[0];
        } else {
            prefixCounts = new int[value.layerCount()];
            int sum = 0;
            for (int i = 0; i < value.layerCount(); i++) {
                sum += value.layers.get(i).count;
                prefixCounts[i] = sum;
            }
        }
        invalidate();
    }

    void setToolColorOverrides(int[] colors) {
        toolColorOverrides = colors;
        invalidate();
    }

    void setLayerIndex(int index) {
        layerIndex = index;
        invalidate();
    }

    int layerIndex() {
        return layerIndex;
    }

    void view3d() {
        camera.reset3d();
        invalidate();
    }

    void viewTop() {
        camera.viewTop();
        invalidate();
    }

    void viewFront() {
        camera.viewFront();
        invalidate();
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec);
        setMeasuredDimension(width, width);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        // L'aperçu est dans un ScrollView : le glisser doit
        // tourner la pièce, pas faire défiler la page.
        if (getParent() != null) {
            getParent().requestDisallowInterceptTouchEvent(true);
        }
        scaleDetector.onTouchEvent(event);
        gestureDetector.onTouchEvent(event);
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                lastTouchX = event.getX();
                lastTouchY = event.getY();
                dragging = true;
                return true;
            case MotionEvent.ACTION_POINTER_DOWN:
                dragging = false;
                return true;
            case MotionEvent.ACTION_MOVE:
                if (dragging && event.getPointerCount() == 1
                        && !scaleDetector.isInProgress()) {
                    float dx = event.getX() - lastTouchX;
                    float dy = event.getY() - lastTouchY;
                    lastTouchX = event.getX();
                    lastTouchY = event.getY();
                    if (dx != 0f || dy != 0f) {
                        camera.drag(dx, dy);
                        invalidate();
                    }
                } else {
                    lastTouchX = event.getX();
                    lastTouchY = event.getY();
                }
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                dragging = false;
                if (getParent() != null) {
                    getParent().requestDisallowInterceptTouchEvent(
                            false);
                }
                performClick();
                return true;
            default:
                return true;
        }
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }

    private int toolColor(int tool) {
        if (toolColorOverrides != null && tool >= 0
                && tool < toolColorOverrides.length
                && toolColorOverrides[tool] >= 0) {
            return 0xFF000000 | GcodePreviewLogic.visibleRgb(
                    toolColorOverrides[tool]);
        }
        if (preview != null && tool < preview.filamentColors.size()) {
            try {
                return 0xFF000000 | GcodePreviewLogic.visibleRgb(
                        Color.parseColor(
                                preview.filamentColors.get(tool)));
            } catch (Exception ignored) {
                // Couleur illisible : palette de repli.
            }
        }
        return FALLBACK[Math.abs(tool) % FALLBACK.length];
    }

    /**
     * Cadre les bornes réelles (pièces + tour de purge), pas
     * seulement le plateau entier : sinon un plateau décentré
     * paraît minuscule et la tour semble décalée au bord.
     */
    private float fitScale(float size) {
        frameOffsetX = 0;
        frameOffsetY = 0;
        double plate = GcodePreviewLogic.PLATE_MM;
        double height = preview == null ? 0 : preview.maxZ;
        double[][] plateCorners = {
                {0, 0, 0}, {plate, 0, 0}, {plate, plate, 0},
                {0, plate, 0}, {0, 0, height}, {plate, 0, height},
                {plate, plate, height}, {0, plate, height}};
        double[] plateBounds = projectedBounds(plateCorners);
        double plateExtent = Math.max(plateBounds[2] - plateBounds[0],
                plateBounds[3] - plateBounds[1]);
        if (preview == null || !preview.ok
                || preview.minX == Double.MAX_VALUE) {
            return plateExtent <= 0 ? 1f
                    : (float) (size * 0.92 / plateExtent * camera.zoom);
        }
        double pad = 8.0;
        double x0 = Math.max(0, preview.minX - pad);
        double x1 = Math.min(plate, preview.maxX + pad);
        double y0 = Math.max(0, preview.minY - pad);
        double y1 = Math.min(plate, preview.maxY + pad);
        double[][] corners = {
                {x0, y0, 0}, {x1, y0, 0}, {x1, y1, 0}, {x0, y1, 0},
                {x0, y0, height}, {x1, y0, height},
                {x1, y1, height}, {x0, y1, height}};
        double[] bounds = projectedBounds(corners);
        double extent = Math.max(bounds[2] - bounds[0],
                bounds[3] - bounds[1]);
        if (extent <= 0 || plateExtent <= 0) {
            return 1f;
        }
        double boundsScale = size * 0.92 / extent;
        double plateScale = size * 0.92 / plateExtent;
        double scale = Math.min(boundsScale, plateScale * 1.9)
                * camera.zoom;
        frameOffsetX = (float) (-(bounds[0] + bounds[2]) / 2.0
                * scale);
        frameOffsetY = (float) (-(bounds[1] + bounds[3]) / 2.0
                * scale);
        return (float) scale;
    }

    private double[] projectedBounds(double[][] corners) {
        double[] bounds = {Double.MAX_VALUE, Double.MAX_VALUE,
                -Double.MAX_VALUE, -Double.MAX_VALUE};
        for (double[] corner : corners) {
            camera.project(corner[0], corner[1], corner[2], projA);
            bounds[0] = Math.min(bounds[0], projA[0]);
            bounds[1] = Math.min(bounds[1], projA[1]);
            bounds[2] = Math.max(bounds[2], projA[0]);
            bounds[3] = Math.max(bounds[3], projA[1]);
        }
        return bounds;
    }

    private float screenX(double[] proj, float center, float scale) {
        return center + frameOffsetX + (float) proj[0] * scale;
    }

    private float screenY(double[] proj, float center, float scale) {
        return center + frameOffsetY + (float) proj[1] * scale;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float size = Math.min(getWidth(), getHeight());
        float center = size / 2f;
        float scale = fitScale(size);
        double plate = GcodePreviewLogic.PLATE_MM;

        // Fond.
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Color.rgb(13, 16, 22));
        canvas.drawRoundRect(0, 0, size, size, 18f, 18f, paint);

        // Plateau projeté.
        double[][] corners = {
                {0, 0}, {plate, 0}, {plate, plate}, {0, plate}};
        platePath.reset();
        for (int i = 0; i < corners.length; i++) {
            camera.project(corners[i][0], corners[i][1], 0, projA);
            float sx = screenX(projA, center, scale);
            float sy = screenY(projA, center, scale);
            if (i == 0) {
                platePath.moveTo(sx, sy);
            } else {
                platePath.lineTo(sx, sy);
            }
        }
        platePath.close();
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Color.rgb(22, 27, 36));
        canvas.drawPath(platePath, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(2f);
        paint.setColor(Color.rgb(80, 90, 110));
        canvas.drawPath(platePath, paint);

        // Grille 50 mm sur le plateau.
        paint.setStrokeWidth(1f);
        paint.setColor(Color.argb(55, 120, 130, 150));
        for (int mm = 50; mm < 270; mm += 50) {
            camera.project(mm, 0, 0, projA);
            camera.project(mm, plate, 0, projB);
            canvas.drawLine(screenX(projA, center, scale),
                    screenY(projA, center, scale),
                    screenX(projB, center, scale),
                    screenY(projB, center, scale), paint);
            camera.project(0, mm, 0, projA);
            camera.project(plate, mm, 0, projB);
            canvas.drawLine(screenX(projA, center, scale),
                    screenY(projA, center, scale),
                    screenX(projB, center, scale),
                    screenY(projB, center, scale), paint);
        }

        if (preview == null || !preview.ok) {
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Color.rgb(160, 166, 178));
            paint.setTextSize(size * 0.045f);
            paint.setTextAlign(Paint.Align.CENTER);
            canvas.drawText(I18n.t("Aperçu en préparation…"), center,
                    center, paint);
            return;
        }

        // Segments, du bas vers le haut (tri profondeur
        // approximatif, suffisant et fluide), anciennes couches
        // échantillonnées si le fichier est énorme.
        paint.setStyle(Paint.Style.STROKE);
        int upTo = Math.min(layerIndex, preview.layerCount() - 1);
        int oldSegments = upTo > 0 && upTo - 1 < prefixCounts.length
                ? prefixCounts[upTo - 1] : 0;
        int stride = Math.max(1,
                (oldSegments + MAX_DRAWN_OLD - 1) / MAX_DRAWN_OLD);
        for (int li = 0; li <= upTo; li++) {
            GcodePreviewLogic.Layer layer = preview.layers.get(li);
            boolean current = li == upTo;
            paint.setStrokeWidth(current ? 2.6f : 1.9f);
            int lastTool = -1;
            int[] seenByTool = new int[8];
            int previousTool = -1;
            for (int i = 0; i < layer.count; i++) {
                int tool = layer.tools[i];
                int seen = tool >= 0 && tool < seenByTool.length
                        ? seenByTool[tool]++ : 0;
                boolean runStart = tool != previousTool;
                previousTool = tool;
                if (!current && stride > 1 && seen % stride != 0
                        && !runStart) {
                    continue;
                }
                if (tool != lastTool) {
                    int color = toolColor(tool);
                    paint.setColor(current ? color
                            : Color.argb(165, Color.red(color),
                                    Color.green(color),
                                    Color.blue(color)));
                    lastTool = tool;
                }
                int o = i * 4;
                camera.project(layer.segments[o],
                        layer.segments[o + 1], layer.z, projA);
                camera.project(layer.segments[o + 2],
                        layer.segments[o + 3], layer.z, projB);
                canvas.drawLine(screenX(projA, center, scale),
                        screenY(projA, center, scale),
                        screenX(projB, center, scale),
                        screenY(projB, center, scale), paint);
            }
        }
    }
}
