package fr.fabrice.multiace;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Vue dessus plateau 270 : toucher/glisser les objets (v10.3). */
final class PlacementView extends View {
    interface Listener {
        void onMove(int itemIndex, double dx, double dy);
        void onSelect(int itemIndex);
    }

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private List<ThreeMfConverter.ObjectPlacement> objects =
            new ArrayList<>();
    private Map<Integer, double[]> offsets;
    private Listener listener;
    private int selectedItem = -1;
    private float lastX;
    private float lastY;

    PlacementView(Context context) {
        super(context);
        setContentDescription(I18n.t(
                "Plateau 270 : touche et glisse un objet"));
    }

    void setObjects(
            List<ThreeMfConverter.ObjectPlacement> value,
            Map<Integer, double[]> offsets, Listener listener) {
        objects = value == null
                ? new ArrayList<ThreeMfConverter.ObjectPlacement>()
                : value;
        this.offsets = offsets;
        this.listener = listener;
        invalidate();
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec);
        setMeasuredDimension(width, width);
    }

    private double[] offset(int itemIndex) {
        double[] value = offsets == null ? null
                : offsets.get(itemIndex);
        return value == null ? new double[] {0, 0} : value;
    }

    private boolean collides(
            ThreeMfConverter.ObjectPlacement object) {
        double[] o = offset(object.itemIndex);
        for (ThreeMfConverter.ObjectPlacement other : objects) {
            if (other.itemIndex == object.itemIndex) {
                continue;
            }
            double[] oo = offset(other.itemIndex);
            if (PlacementLogic.overlaps(
                    object.minX + o[0], object.minY + o[1],
                    object.maxX + o[0], object.maxY + o[1],
                    other.minX + oo[0], other.minY + oo[1],
                    other.maxX + oo[0], other.maxY + oo[1])) {
                return true;
            }
        }
        return false;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float size = Math.min(getWidth(), getHeight());
        float scale = size / 270f;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Color.rgb(22, 27, 36));
        canvas.drawRoundRect(0, 0, size, size, 16f, 16f, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1f);
        paint.setColor(Color.argb(70, 130, 140, 160));
        for (int mm = 50; mm < 270; mm += 50) {
            canvas.drawLine(mm * scale, 0, mm * scale, size, paint);
            canvas.drawLine(0, mm * scale, size, mm * scale, paint);
        }
        paint.setStrokeWidth(2f);
        paint.setColor(Color.rgb(90, 100, 120));
        canvas.drawRect(1, 1, size - 1, size - 1, paint);
        int index = 0;
        for (ThreeMfConverter.ObjectPlacement object : objects) {
            double[] o = offset(object.itemIndex);
            float left = (float) (object.minX + o[0]) * scale;
            float right = (float) (object.maxX + o[0]) * scale;
            // Vue dessus : Y imprimante vers le haut.
            float top = size - (float) (object.maxY + o[1]) * scale;
            float bottom = size
                    - (float) (object.minY + o[1]) * scale;
            boolean bad = collides(object) || PlacementLogic.outside(
                    object.minX + o[0], object.minY + o[1],
                    object.maxX + o[0], object.maxY + o[1]);
            int[] palette = {Color.rgb(255, 138, 61),
                    Color.rgb(80, 200, 255), Color.rgb(120, 230, 120),
                    Color.rgb(255, 90, 90), Color.rgb(200, 160, 255),
                    Color.rgb(255, 220, 90)};
            int color = palette[index++ % palette.length];
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Color.argb(105, Color.red(color),
                    Color.green(color), Color.blue(color)));
            canvas.drawRoundRect(left, top, right, bottom,
                    8f, 8f, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(
                    object.itemIndex == selectedItem ? 4f : 2f);
            paint.setColor(bad ? Color.rgb(255, 70, 70)
                    : object.itemIndex == selectedItem
                            ? Color.WHITE : color);
            canvas.drawRoundRect(left, top, right, bottom,
                    8f, 8f, paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Color.WHITE);
            paint.setTextSize(Math.max(22f, size * 0.035f));
            paint.setTextAlign(Paint.Align.CENTER);
            String label = object.name;
            if (label.length() > 18) {
                label = label.substring(0, 17) + "…";
            }
            canvas.drawText(label, (left + right) / 2f,
                    (top + bottom) / 2f, paint);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (getParent() != null) {
            getParent().requestDisallowInterceptTouchEvent(true);
        }
        float size = Math.min(getWidth(), getHeight());
        float scale = size / 270f;
        double xMm = event.getX() / scale;
        double yMm = 270 - event.getY() / scale;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                lastX = event.getX();
                lastY = event.getY();
                selectedItem = -1;
                for (int i = objects.size() - 1; i >= 0; i--) {
                    ThreeMfConverter.ObjectPlacement object =
                            objects.get(i);
                    double[] o = offset(object.itemIndex);
                    if (xMm >= object.minX + o[0]
                            && xMm <= object.maxX + o[0]
                            && yMm >= object.minY + o[1]
                            && yMm <= object.maxY + o[1]) {
                        selectedItem = object.itemIndex;
                        break;
                    }
                }
                if (listener != null && selectedItem >= 0) {
                    listener.onSelect(selectedItem);
                }
                invalidate();
                return true;
            case MotionEvent.ACTION_MOVE:
                if (selectedItem >= 0 && listener != null) {
                    for (ThreeMfConverter.ObjectPlacement object
                            : objects) {
                        if (object.itemIndex != selectedItem) {
                            continue;
                        }
                        double[] o = offset(selectedItem);
                        double dx = o[0]
                                + (event.getX() - lastX) / scale;
                        double dy = o[1]
                                - (event.getY() - lastY) / scale;
                        double[] clamped =
                                PlacementLogic.clampOffset(
                                        object.minX, object.minY,
                                        object.maxX, object.maxY,
                                        dx, dy);
                        listener.onMove(selectedItem,
                                clamped[0], clamped[1]);
                    }
                }
                lastX = event.getX();
                lastY = event.getY();
                invalidate();
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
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
}
