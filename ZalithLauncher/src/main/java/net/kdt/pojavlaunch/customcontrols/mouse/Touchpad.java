package net.kdt.pojavlaunch.customcontrols.mouse;

import static net.kdt.pojavlaunch.Tools.currentDisplayMetrics;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.util.AttributeSet;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import com.movtery.zalithlauncher.R;
import com.movtery.zalithlauncher.setting.AllSettings;
import com.movtery.zalithlauncher.setting.AllStaticSettings;
import com.movtery.zalithlauncher.utils.ZHTools;
import com.movtery.zalithlauncher.utils.image.Dimension;
import com.movtery.zalithlauncher.utils.image.ImageUtils;

import net.kdt.pojavlaunch.GrabListener;

import org.lwjgl.glfw.CallbackBridge;

/**
 * Class dealing with the virtual mouse
 */
public class Touchpad extends View implements GrabListener, AbstractTouchpad {
    /* Whether the Touchpad should be displayed */
    private boolean mDisplayState;
    /* Mouse pointer icon used by the touchpad */
    private Drawable mMousePointerDrawable;
    private float mMouseX, mMouseY;

    public Touchpad(@NonNull Context context) {
        this(context, null);
    }

    public Touchpad(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    /** Enable the touchpad */
    private void _enable(){
        setVisibility(VISIBLE);
        // Centre of the picture, so it starts where the player expects it.
        placeMouseAt(spanX() / 2f, spanY() / 2f);
    }

    /** Disable the touchpad and hides the mouse */
    private void _disable(){
        setVisibility(GONE);
    }

    /** @return The new state, enabled or disabled */
    public boolean switchState(){
        mDisplayState = !mDisplayState;
        if(!CallbackBridge.isGrabbing()) {
            if(mDisplayState) _enable();
            else _disable();
        }
        return mDisplayState;
    }

    public void placeMouseAt(float x, float y) {
        mMouseX = x;
        mMouseY = y;
        updateMousePosition();
    }

    /**
     * Sends the pointer to the game. {@link CallbackBridge#sendCursorPos} expects game-window coordinates,
     * while {@link #mMouseX}/{@link #mMouseY} are view pixels, hence the scale factor.
     */
    private void sendMousePosition() {
        CallbackBridge.sendCursorPos(
                CursorGeometry.toGameCoordinate(mMouseX, CallbackBridge.windowWidth, AllStaticSettings.scaleFactor),
                CursorGeometry.toGameCoordinate(mMouseY, CallbackBridge.windowHeight, AllStaticSettings.scaleFactor));
    }

    private void updateMousePosition() {
        sendMousePosition();
        // I wanted to implement a dirty rect for this, but it is ignored since API level 21
        // (which is our min API)
        // Let's hope the "internally calculated area" is good enough.
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (mMousePointerDrawable == null) return;
        canvas.translate(mMouseX, mMouseY);
        mMousePointerDrawable.draw(canvas);
    }

    private void init(){
        // Setup mouse pointer
        updateMouseDrawable();

        updateMouseScale();

        setFocusable(false);
        setDefaultFocusHighlightEnabled(false);

        // When the game is grabbing, we should not display the mouse
        disable();
        mDisplayState = false;
    }

    public void updateMouseScale() {
        if (mMousePointerDrawable == null) return;
        int width = mMousePointerDrawable.getIntrinsicWidth();
        int height = mMousePointerDrawable.getIntrinsicHeight();
        // Some drawables (and a zero scale) report -1 or 0: keep the previous bounds instead of drawing a
        // zero-sized pointer the player cannot see.
        if (width <= 0 || height <= 0) return;
        Dimension mousescale = ImageUtils.resizeWithRatio(width, height, AllSettings.getMouseScale().getValue());
        if (mousescale.width < 1 || mousescale.height < 1) return;
        mMousePointerDrawable.setBounds(0, 0, (int) (mousescale.width * 0.5), (int) (mousescale.height * 0.5));
        invalidate();
    }

    public void updateMouseDrawable() {
        // A custom cursor that Android cannot decode (or a file that was deleted since it was picked) makes
        // ZHTools return no drawable at all; without this the touchpad draws nothing and later NPEs inside
        // onDraw. Falling back to the built-in pointer keeps the cursor visible.
        Drawable drawable = ZHTools.customMouse(getContext());
        if (drawable == null) {
            drawable = ContextCompat.getDrawable(getContext(), R.drawable.ic_mouse_pointer);
        }
        mMousePointerDrawable = drawable;
        updateMouseScale();
        clampPointerToSpan();
    }

    @Override
    public void onGrabState(boolean isGrabbing) {
        post(()->updateGrabState(isGrabbing));
    }

    /** What the player can actually see, which is what touch routing must follow. */
    @Override
    public boolean isPointerVisible() {
        return getVisibility() == VISIBLE;
    }

    @Override
    public void onWindowFocusChanged(boolean hasWindowFocus) {
        super.onWindowFocusChanged(hasWindowFocus);
        // The grab notifications arrive through a frame callback, and one is lost whenever the activity is
        // recreated while the game already owns the pointer. Coming back to the foreground is the moment to
        // resynchronise: a pointer that should be visible must not stay hidden behind a stale flag.
        if (hasWindowFocus) post(this::syncWithGrabState);
    }

    /** Shows the pointer again if it is supposed to be displayed but a grab change hid it. */
    private void syncWithGrabState() {
        if (mDisplayState && !CallbackBridge.isGrabbing() && getVisibility() != VISIBLE) _enable();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        // Rotation, split screen, or a new resolution or pointer size: an old position can be outside the
        // new span, which looks exactly like a cursor that refuses to follow the finger.
        clampPointerToSpan();
    }

    private void clampPointerToSpan() {
        float clampedX = CursorGeometry.move(mMouseX, 0f, spanX());
        float clampedY = CursorGeometry.move(mMouseY, 0f, spanY());
        if (clampedX == mMouseX && clampedY == mMouseY) return;
        placeMouseAt(clampedX, clampedY);
    }

    private void updateGrabState(boolean isGrabbing) {
        if(!isGrabbing) {
            if(mDisplayState && getVisibility() != VISIBLE) _enable();
            if(!mDisplayState && getVisibility() == VISIBLE) _disable();
        }else{
            if(getVisibility() != View.GONE) _disable();
        }
    }

    @Override
    public boolean getDisplayState() {
        return mDisplayState;
    }

    @Override
    public void applyMotionVector(float x, float y) {
        // The pointer is drawn and placed in view pixels, so it is moved and clamped in view pixels too.
        // (It used to be clamped to the game window's size multiplied by the resolution scale, which is a
        // third of the screen at 75 %: the cursor stopped well before the right and bottom edges.)
        float speed = TouchRouting.speedFactor(AllSettings.getMouseSpeed().getValue());
        mMouseX = CursorGeometry.move(mMouseX, x * speed, limitX());
        mMouseY = CursorGeometry.move(mMouseY, y * speed, limitY());
        updateMousePosition();
    }

    /*
     * Limits of the pointer glyph, which is drawn in view pixels. The pointer is drawn with its top-left at
     * the position, so it is allowed to hang over the right/bottom edge by its own size instead of having its
     * corner stop at the edge; below 100 % resolution it may also leave the visible picture a little, because
     * the pointer itself then has to express game positions that are off-screen.
     */
    private float limitX() {
        return spanX() + glyphWidth();
    }

    private float limitY() {
        return spanY() + glyphHeight();
    }

    /** The visible span the pointer may be placed on (without the glyph's own overflow). */
    private float spanX() {
        return CursorGeometry.limit(getWidth(), currentDisplayMetrics.widthPixels);
    }

    private float spanY() {
        return CursorGeometry.limit(getHeight(), currentDisplayMetrics.heightPixels);
    }

    private float glyphWidth() {
        if (mMousePointerDrawable == null) return 0f;
        return margin(mMousePointerDrawable.getIntrinsicWidth(), mMousePointerDrawable.getBounds().width());
    }

    private float glyphHeight() {
        if (mMousePointerDrawable == null) return 0f;
        return margin(mMousePointerDrawable.getIntrinsicHeight(), mMousePointerDrawable.getBounds().height());
    }

    /** How far the glyph itself extends past its position, so it stays fully reachable. */
    private static float margin(int intrinsic, int drawn) {
        int size = Math.max(intrinsic, drawn);
        return size > 0 ? size : 0f;
    }

    @Override
    public void enable(boolean supposed) {
        if(mDisplayState) return;
        mDisplayState = true;
        if(supposed && CallbackBridge.isGrabbing()) return;
        _enable();
    }

    @Override
    public void disable() {
        if(!mDisplayState) return;
        mDisplayState = false;
        _disable();
    }
}
