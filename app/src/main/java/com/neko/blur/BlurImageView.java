package com.neko.blur;

import android.content.Context;
import android.content.res.TypedArray;
import android.graphics.Bitmap;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.renderscript.Allocation;
import android.renderscript.Element;
import android.renderscript.RenderScript;
import android.renderscript.ScriptIntrinsicBlur;
import androidx.appcompat.widget.AppCompatImageView;
import android.util.AttributeSet;
import android.util.Log;
import io.nekohasekai.sagernet.R;


public class BlurImageView extends AppCompatImageView {


    private float defaultBitmapScale = 0.1f;
    private static final int MAX_RADIUS = 25;
    private static final int MIN_RADIUS = 1;
    int width = 0;
    int height = 0;
    Drawable imageOnView;


    public BlurImageView(Context context) {
        super(context);
        init(null);
    }

    public BlurImageView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init(attrs);
    }

    public BlurImageView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init(attrs);
    }

    @Override public void setImageBitmap(Bitmap bm) {
        super.setImageBitmap(bm);
        setImageDrawable(new BitmapDrawable(getResources(), bm));
    }

    public void setImageDrawable(Drawable drawable) {
        super.setImageDrawable(drawable);
        //if (imageOnView == null)
            imageOnView = drawable;
    }

    private void init(AttributeSet attrs) {

        if (attrs != null && getDrawable() != null) {

            imageOnView = getDrawable();

            TypedArray typedArray = getContext().getTheme().obtainStyledAttributes(attrs, R.styleable.BlurImageView, 0, 0);

            Integer radius = typedArray.getInteger(R.styleable.BlurImageView_blur_radius, 0);

            setBlur(radius);

            typedArray.recycle();
        }
    }


    public void setBitmapScale(float bitmapScale) {
        this.defaultBitmapScale = bitmapScale;
    }

    public void setBlur(int radius) {

        if (imageOnView == null)
            imageOnView = getDrawable();

        if (imageOnView == null) return;

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (radius > MIN_RADIUS && radius <= MAX_RADIUS) {
                float effectRadius = Math.min(40f, Math.max(1f, (radius / Math.max(0.05f, defaultBitmapScale)) * 0.5f));
                setRenderEffect(RenderEffect.createBlurEffect(effectRadius, effectRadius, Shader.TileMode.CLAMP));
                invalidate();
            } else if (radius == 0) {
                setRenderEffect(null);
                invalidate();
            } else {
                Log.e("BLUR", "actualRadius invalid: " + radius);
            }
            return;
        }

        // max radius = 25
        if (radius > MIN_RADIUS && radius <= MAX_RADIUS) {
            if (imageOnView instanceof BitmapDrawable) {
                Bitmap bitmap = ((BitmapDrawable) imageOnView).getBitmap();
                if (bitmap != null && !bitmap.isRecycled()) {
                    Bitmap blurred = blurRenderScript(bitmap, radius);
                    setImageBitmap(blurred);
                    invalidate();
                }
            }
        } else if (radius == 0) {
            setImageDrawable(imageOnView);
            invalidate();

        } else
            Log.e("BLUR", "actualRadius invalid: " + radius);
    }

    private Bitmap blurRenderScript(Bitmap smallBitmap, int radius) {
        int width = Math.max(1, Math.round(smallBitmap.getWidth() * defaultBitmapScale));
        int height = Math.max(1, Math.round(smallBitmap.getHeight() * defaultBitmapScale));

        RenderScript renderScript = null;
        ScriptIntrinsicBlur theIntrinsic = null;
        Allocation tmpIn = null;
        Allocation tmpOut = null;
        try {
            Bitmap inputBitmap = Bitmap.createScaledBitmap(smallBitmap, width, height, false);
            Bitmap outputBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);

            renderScript = RenderScript.create(getContext());
            theIntrinsic = ScriptIntrinsicBlur.create(renderScript, Element.U8_4(renderScript));
            tmpIn = Allocation.createFromBitmap(renderScript, inputBitmap);
            tmpOut = Allocation.createFromBitmap(renderScript, outputBitmap);
            theIntrinsic.setRadius(radius);
            theIntrinsic.setInput(tmpIn);
            theIntrinsic.forEach(tmpOut);
            tmpOut.copyTo(outputBitmap);

            if (inputBitmap != smallBitmap) {
                inputBitmap.recycle();
            }
            return outputBitmap;
        } catch (Exception e) {
            Log.e("BLUR", "RenderScript error", e);
            return smallBitmap;
        } finally {
            if (tmpIn != null) tmpIn.destroy();
            if (tmpOut != null) tmpOut.destroy();
            if (theIntrinsic != null) theIntrinsic.destroy();
            if (renderScript != null) renderScript.destroy();
        }
    }
}
