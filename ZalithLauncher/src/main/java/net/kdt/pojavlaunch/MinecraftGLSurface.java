package net.kdt.pojavlaunch;

import android.app.Activity;
import org.libsdl.app.SDL;
import org.libsdl.app.SDLActivity;
import org.libsdl.app.SDLSurface;
import static net.kdt.pojavlaunch.MainActivity.touchCharInput;
import static org.lwjgl.glfw.CallbackBridge.sendMouseButton;
import static org.lwjgl.glfw.CallbackBridge.windowHeight;
import static org.lwjgl.glfw.CallbackBridge.windowWidth;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.ContextWrapper;
import android.graphics.SurfaceTexture;
import android.util.AttributeSet;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;

import com.movtery.zalithlauncher.event.single.RefreshHotbarEvent;
import com.movtery.zalithlauncher.feature.MCOptions;
import com.movtery.zalithlauncher.feature.log.Logging;
import com.movtery.zalithlauncher.setting.AllSettings;
import com.movtery.zalithlauncher.setting.AllStaticSettings;
import com.movtery.zalithlauncher.launch.FpsLimitStore;
import com.movtery.zalithlauncher.launch.PerformanceProfile;
import com.movtery.zalithlauncher.ui.activity.BaseActivity;
import com.movtery.zalithlauncher.utils.platform.DisplayRefreshController;

import net.kdt.pojavlaunch.customcontrols.ControlLayout;
import net.kdt.pojavlaunch.customcontrols.gamepad.DefaultDataProvider;
import net.kdt.pojavlaunch.customcontrols.gamepad.Gamepad;
import net.kdt.pojavlaunch.customcontrols.mouse.AbstractTouchpad;
import net.kdt.pojavlaunch.customcontrols.mouse.AndroidPointerCapture;
import net.kdt.pojavlaunch.customcontrols.mouse.InGUIEventProcessor;
import net.kdt.pojavlaunch.customcontrols.mouse.InGameEventProcessor;
import net.kdt.pojavlaunch.customcontrols.mouse.TouchEventProcessor;
import net.kdt.pojavlaunch.customcontrols.mouse.TouchRouting;
import net.kdt.pojavlaunch.utils.JREUtils;

import org.greenrobot.eventbus.EventBus;
import org.lwjgl.glfw.CallbackBridge;

import java.util.Locale;

import fr.spse.gamepad_remapper.RemapperManager;
import fr.spse.gamepad_remapper.RemapperView;

/**
 * Class dealing with showing minecraft surface and taking inputs to dispatch them to minecraft
 */
public class MinecraftGLSurface extends View implements GrabListener {
    /* Gamepad object for gamepad inputs, instantiated on need */
    private Gamepad mGamepad = null;
    /* The RemapperView.Builder object allows you to set which buttons to remap */
    private final RemapperManager mInputManager = new RemapperManager(getContext(), new RemapperView.Builder(null)
            .remapA(true)
            .remapB(true)
            .remapX(true)
            .remapY(true)

            .remapLeftJoystick(true)
            .remapRightJoystick(true)
            .remapStart(true)
            .remapSelect(true)
            .remapLeftShoulder(true)
            .remapRightShoulder(true)
            .remapLeftTrigger(true)
            .remapRightTrigger(true)
            .remapDpad(true));

    /* Sensitivity, adjusted according to screen size */
    private final double mSensitivityFactor = (1.4 * (1080f/ Tools.getDisplayMetrics((BaseActivity) getContext()).heightPixels));

    /* Surface ready listener, used by the activity to launch minecraft */
    SurfaceReadyListener mSurfaceReadyListener = null;
    final Object mSurfaceReadyListenerLock = new Object();
    /* View holding the surface, either a SurfaceView or a TextureView */
    View mSurface;
    /**
     * The game uses SDL3 instead of GLFW (Minecraft 26.3+). Set by MainActivity before start(); only then
     * is the SDL glue (org.libsdl.app) attached to the surface.
     */
    public static boolean sdlVersion = false;
    /** The game initialized SDL (see CallbackBridge.notifyLauncher): from then on SDL owns the surface and input. */
    public static volatile boolean sdlEnabled = false;
    private Surface mNativeSurface;

    /** Borrowed game buffer queue only; callers must never release it or capture the Window. */
    public Surface getGameplayCaptureSurface() { return mNativeSurface; }


    private final InGameEventProcessor mIngameProcessor = new InGameEventProcessor(mSensitivityFactor);
    private final InGUIEventProcessor mInGUIProcessor = new InGUIEventProcessor();
    private TouchEventProcessor mCurrentTouchProcessor = mInGUIProcessor;
    private AndroidPointerCapture mPointerCapture;
    private boolean mLastGrabState = false;

    private OnRenderingStartedListener mOnRenderingStartedListener = null;
    private boolean mIsRenderingStarted = false;

    public MinecraftGLSurface(Context context) {
        this(context, null);
    }

    public MinecraftGLSurface(Context context, AttributeSet attributeSet) {
        super(context, attributeSet);
        setFocusable(true);
    }

    private void setUpPointerCapture(AbstractTouchpad touchpad) {
        if(mPointerCapture != null) mPointerCapture.detach();
        mPointerCapture = new AndroidPointerCapture(touchpad, this);
    }

    /** Initialize the view and all its settings
     * @param isAlreadyRunning set to true to tell the view that the game is already running
     *                         (only updates the window without calling the start listener)
     * @param touchpad the optional cursor-emulating touchpad, used for touch event processing
     *                 when the cursor is not grabbed
     */
    /** Attaches SDL's Android glue to the game surface (ported from Amethyst-Android). */
    private static void setupSDL(Context ctx, Surface nativeSurface, ViewGroup layout) {
        if (!sdlVersion) return;
        SDLSurface surface = new SDLSurface(ctx);
        // Sets up the Java side; must run on a looper thread, or the SDLCommandHandler crashes
        SDL.initialize();
        Context activity = ctx;
        while (!(activity instanceof Activity) && activity instanceof ContextWrapper) {
            activity = ((ContextWrapper) activity).getBaseContext();
        }
        if (!(activity instanceof Activity)) return;
        SDL.setContext((Activity) activity);
        SDLActivity.externalInitialize(surface, layout, nativeSurface);
    }

    public void start(boolean isAlreadyRunning, AbstractTouchpad touchpad){
        setUpPointerCapture(touchpad);
        mInGUIProcessor.setAbstractTouchpad(touchpad);
        if(AllSettings.getAlternateSurface().getValue()){
            SurfaceView surfaceView = new SurfaceView(getContext());
            mSurface = surfaceView;
            mNativeSurface = surfaceView.getHolder().getSurface();

            surfaceView.getHolder().addCallback(new SurfaceHolder.Callback() {
                private boolean isCalled = isAlreadyRunning;
                @Override
                public void surfaceCreated(@NonNull SurfaceHolder holder) {
                    mNativeSurface = holder.getSurface();
                    if (!mIsRenderingStarted) {
                        mIsRenderingStarted = true;
                        if (mOnRenderingStartedListener != null) mOnRenderingStartedListener.isStarted();
                    }
                    if (!isCalled) setupSDL(getContext(), mNativeSurface, (ViewGroup) getParent());
                    if (sdlVersion) SDLSurface.setNativeSurface(mNativeSurface);
                    if(isCalled) {
                        JREUtils.setupBridgeWindow(mNativeSurface);
                        if (sdlEnabled) {
                            SDLActivity.getSDLSurface().surfaceChanged();
                        }
                        return;
                    }
                    isCalled = true;

                    realStart(mNativeSurface);
                }

                @Override
                public void surfaceChanged(@NonNull SurfaceHolder holder, int format, int width, int height) {
                    refreshSize();
                    if (sdlEnabled) {
                        int sdlW = CallbackBridge.windowWidth > 0 ? CallbackBridge.windowWidth : Tools.currentDisplayMetrics.widthPixels;
                        int sdlH = CallbackBridge.windowHeight > 0 ? CallbackBridge.windowHeight : Tools.currentDisplayMetrics.heightPixels;
                        SDLActivity.getSDLSurface().surfaceChanged(holder, format, sdlW, sdlH);
                    }
                }

                @Override
                public void surfaceDestroyed(@NonNull SurfaceHolder holder) {
                    // The surface goes away whenever it is out of view; SDL must release its EGL surface
                    if (sdlEnabled) SDLActivity.getSDLSurface().surfaceDestroyed(holder);
                    JREUtils.releaseBridgeWindow();
                    mNativeSurface = null;
                }
            });

            ((ViewGroup)getParent()).addView(surfaceView);
        } else {
            TextureView textureView = new TextureView(getContext());
            textureView.setOpaque(true);
            textureView.setAlpha(1.0f);
            mSurface = textureView;

            textureView.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
                private boolean isCalled = isAlreadyRunning;
                @Override
                public void onSurfaceTextureAvailable(@NonNull SurfaceTexture surface, int width, int height) {
                    Surface tSurface = new Surface(surface);
                    mNativeSurface = tSurface;
                    // Do not reset SDL's Java/JNI state while the existing game is resuming.
                    if (!isCalled) setupSDL(getContext(), mNativeSurface, (ViewGroup) getParent());
                    if (sdlVersion) SDLSurface.setNativeSurface(mNativeSurface);
                    if(isCalled) {
                        JREUtils.setupBridgeWindow(tSurface);
                        if (sdlEnabled) {
                            SDLActivity.getSDLSurface().surfaceChanged();
                        }
                        return;
                    }
                    isCalled = true;

                    realStart(tSurface);
                }

                @Override
                public void onSurfaceTextureSizeChanged(@NonNull SurfaceTexture surface, int width, int height) {
                    refreshSize();
                    if (sdlEnabled) {
                        int sdlW = CallbackBridge.windowWidth > 0 ? CallbackBridge.windowWidth : Tools.currentDisplayMetrics.widthPixels;
                        int sdlH = CallbackBridge.windowHeight > 0 ? CallbackBridge.windowHeight : Tools.currentDisplayMetrics.heightPixels;
                        SDLActivity.getSDLSurface().surfaceChanged(null, 0, sdlW, sdlH);
                    }
                }

                @Override
                public boolean onSurfaceTextureDestroyed(@NonNull SurfaceTexture surface) {
                    if (sdlEnabled) SDLActivity.getSDLSurface().surfaceDestroyed(null);
                    JREUtils.releaseBridgeWindow();
                    if (mNativeSurface != null) mNativeSurface.release();
                    mNativeSurface = null;
                    return true;
                }

                @Override
                public void onSurfaceTextureUpdated(@NonNull SurfaceTexture surface) {
                    if (!mIsRenderingStarted) {
                        mIsRenderingStarted = true;
                        //在正式渲染画面的时候，调用这个监听器，关闭启动器背景图像，防止一些设备的半透明问题
                        if (mOnRenderingStartedListener != null) mOnRenderingStartedListener.isStarted();
                    }
                }
            });

            ((ViewGroup)getParent()).addView(textureView);
        }


    }

    /**
     * The touch event for both grabbed an non-grabbed mouse state on the touch screen
     * Does not cover the virtual mouse touchpad
     */
    @Override
    @SuppressWarnings("accessibility")
    public boolean onTouchEvent(MotionEvent e) {
        // Kinda need to send this back to the layout
        if(((ControlLayout)getParent()).getModifiable()) return false;

        // Looking for a mouse to handle, won't have an effect if no mouse exists.
        for (int i = 0; i < e.getPointerCount(); i++) {
            int toolType = e.getToolType(i);
            if(toolType == MotionEvent.TOOL_TYPE_MOUSE) {
                if(mPointerCapture != null) {
                    mPointerCapture.handleAutomaticCapture();
                    return true;
                }
            }else if(toolType != MotionEvent.TOOL_TYPE_STYLUS) continue;

            // Mouse found
            if(CallbackBridge.isGrabbing()) return false;
            CallbackBridge.sendCursorPos(   e.getX(i) * AllStaticSettings.scaleFactor, e.getY(i) * AllStaticSettings.scaleFactor);
            return true; //mouse event handled successfully
        }
        if (mIngameProcessor == null || mInGUIProcessor == null) return true;
        return currentTouchProcessor().processTouchEvent(e);
    }

    private void createGamepad(View contextView, InputDevice inputDevice) {
        mGamepad = new Gamepad(contextView, inputDevice, DefaultDataProvider.INSTANCE, true);
    }

    /**
     * The event for mouse/joystick movements
     */
    @SuppressLint("NewApi")
    @Override
    public boolean dispatchGenericMotionEvent(MotionEvent event) {
        int mouseCursorIndex = -1;

        if(Gamepad.isGamepadEvent(event)){
            if(mGamepad == null) createGamepad(this, event.getDevice());

            mInputManager.handleMotionEventInput(getContext(), event, mGamepad);
            return true;
        }

        for(int i = 0; i < event.getPointerCount(); i++) {
            if(event.getToolType(i) != MotionEvent.TOOL_TYPE_MOUSE && event.getToolType(i) != MotionEvent.TOOL_TYPE_STYLUS ) continue;
            // Mouse found
            mouseCursorIndex = i;
            break;
        }
        if(mouseCursorIndex == -1) return false; // we cant consoom that, theres no mice!

        // Make sure we grabbed the mouse if necessary
        updateGrabState(CallbackBridge.isGrabbing());

        switch(event.getActionMasked()) {
            case MotionEvent.ACTION_HOVER_MOVE:
                CallbackBridge.mouseX = (event.getX(mouseCursorIndex) * AllStaticSettings.scaleFactor);
                CallbackBridge.mouseY = (event.getY(mouseCursorIndex) * AllStaticSettings.scaleFactor);
                CallbackBridge.sendCursorPos(CallbackBridge.mouseX, CallbackBridge.mouseY);
                return true;
            case MotionEvent.ACTION_SCROLL:
                CallbackBridge.sendScroll(event.getAxisValue(MotionEvent.AXIS_HSCROLL), event.getAxisValue(MotionEvent.AXIS_VSCROLL));
                return true;
            case MotionEvent.ACTION_BUTTON_PRESS:
                return sendMouseButtonUnconverted(event.getActionButton(),true);
            case MotionEvent.ACTION_BUTTON_RELEASE:
                return sendMouseButtonUnconverted(event.getActionButton(),false);
            default:
                return false;
        }
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        if (mCurrentTouchProcessor != null) {
            mCurrentTouchProcessor.dispatchTouchEvent(event, this);
        }
        return super.dispatchTouchEvent(event);
    }

    /** The event for keyboard/ gamepad button inputs */
    public boolean processKeyEvent(KeyEvent event) {
        //Log.i("KeyEvent", event.toString());

        //Filtering useless events by order of probability
        int eventKeycode = event.getKeyCode();
        if(eventKeycode == KeyEvent.KEYCODE_UNKNOWN) return true;
        if(eventKeycode == KeyEvent.KEYCODE_VOLUME_DOWN) return false;
        if(eventKeycode == KeyEvent.KEYCODE_VOLUME_UP) return false;
        if(event.getRepeatCount() != 0) return true;
        int action = event.getAction();
        if(action == KeyEvent.ACTION_MULTIPLE) return true;
        // Ignore the cancelled up events. They occur when the user switches layouts.
        // In accordance with https://developer.android.com/reference/android/view/KeyEvent#FLAG_CANCELED
        if(action == KeyEvent.ACTION_UP &&
                (event.getFlags() & KeyEvent.FLAG_CANCELED) != 0) return true;

        //Sometimes, key events comes from SOME keys of the software keyboard
        //Even weirder, is is unknown why a key or another is selected to trigger a keyEvent
        if((event.getFlags() & KeyEvent.FLAG_SOFT_KEYBOARD) == KeyEvent.FLAG_SOFT_KEYBOARD){
            if(eventKeycode == KeyEvent.KEYCODE_ENTER) return true; //We already listen to it.
            touchCharInput.dispatchKeyEvent(event);
            return true;
        }

        //Sometimes, key events may come from the mouse
        if(event.getDevice() != null
                && ( (event.getSource() & InputDevice.SOURCE_MOUSE_RELATIVE) == InputDevice.SOURCE_MOUSE_RELATIVE
                ||   (event.getSource() & InputDevice.SOURCE_MOUSE) == InputDevice.SOURCE_MOUSE)  ){

            if(eventKeycode == KeyEvent.KEYCODE_BACK){
                sendMouseButton(LwjglGlfwKeycode.GLFW_MOUSE_BUTTON_RIGHT, event.getAction() == KeyEvent.ACTION_DOWN);
                return true;
            }
        }

        if(Gamepad.isGamepadEvent(event)){
            if(mGamepad == null) createGamepad(this, event.getDevice());

            mInputManager.handleKeyEventInput(getContext(), event, mGamepad);
            return true;
        }

        int index = EfficientAndroidLWJGLKeycode.getIndexByKey(eventKeycode);
        if(EfficientAndroidLWJGLKeycode.containsIndex(index)) {
            EfficientAndroidLWJGLKeycode.execKey(event, index);
            return true;
        }

        // Some events will be generated an infinite number of times when no consumed
        return (event.getFlags() & KeyEvent.FLAG_FALLBACK) == KeyEvent.FLAG_FALLBACK;
    }

    /** Convert the mouse button, then send it
     * @return Whether the event was processed
     */
    public static boolean sendMouseButtonUnconverted(int button, boolean status) {
        int glfwButton = -256;
        switch (button) {
            case MotionEvent.BUTTON_PRIMARY:
                glfwButton = LwjglGlfwKeycode.GLFW_MOUSE_BUTTON_LEFT;
                break;
            case MotionEvent.BUTTON_TERTIARY:
                glfwButton = LwjglGlfwKeycode.GLFW_MOUSE_BUTTON_MIDDLE;
                break;
            case MotionEvent.BUTTON_SECONDARY:
                glfwButton = LwjglGlfwKeycode.GLFW_MOUSE_BUTTON_RIGHT;
                break;
        }
        if(glfwButton == -256) return false;
        sendMouseButton(glfwButton, status);
        return true;
    }





    /**
     * The resolution scale of this launch, read from the saved setting.
     *
     * <p>{@link AllStaticSettings#scaleFactor} is a snapshot taken when that class is first touched, which
     * happens on the settings screen (it reads the notch size) - before the user moves the resolution
     * slider. Using the snapshot here sized the game's buffer with the old ratio while
     * {@code glfwstub.windowWidth/Height} were launched with the new one, so the game rendered at one size
     * into a buffer of another: a scaled composite every frame instead of the requested reduction. Reading
     * the setting also keeps the touch-to-cursor mapping (which uses the static) in sync for this launch.
     */
    private float resolutionScaleFactor() {
        float scale = AllSettings.getResolutionRatio().getValue() / 100f;
        if (!(scale > 0f)) scale = 1f; // a damaged preference must not collapse the window to 0 px
        AllStaticSettings.scaleFactor = scale;
        return scale;
    }

    /** Called when the size need to be set at any point during the surface lifecycle. */
    public void refreshSize() {
        float scale = resolutionScaleFactor();
        int newWidth = Tools.getDisplayFriendlyRes(Tools.currentDisplayMetrics.widthPixels, scale);
        int newHeight = Tools.getDisplayFriendlyRes(Tools.currentDisplayMetrics.heightPixels, scale);
        if (newHeight < 1 || newWidth < 1) {
            Logging.e("MGLSurface", String.format(Locale.getDefault(), "Impossible resolution : %dx%d", newWidth, newHeight));
            return;
        }
        windowWidth = newWidth;
        windowHeight = newHeight;
        if(mSurface == null){
            Logging.w("MGLSurface", "Attempt to refresh size on null surface");
            return;
        }
        if(AllSettings.getAlternateSurface().getValue()){
            SurfaceView view = (SurfaceView) mSurface;
            if(view.getHolder() != null){
                view.getHolder().setFixedSize(windowWidth, windowHeight);
            }
        }else{
            TextureView view = (TextureView)mSurface;
            if(view.getSurfaceTexture() != null){
                view.getSurfaceTexture().setDefaultBufferSize(windowWidth, windowHeight);
            }
        }

        if (sdlEnabled && SDLActivity.getSDLSurface() != null) SDLActivity.getSDLSurface().nativeResize(windowWidth, windowHeight);

        CallbackBridge.sendUpdateWindowSize(windowWidth, windowHeight);
        EventBus.getDefault().post(new RefreshHotbarEvent());
    }

    /** The game directory whose options.txt MCOptions is editing, for the FPS limit record. */
    private java.io.File getGameDirForOptions() {
        try {
            // VersionsManager is a Kotlin object: getters are static members, there is no INSTANCE field.
            com.movtery.zalithlauncher.feature.version.Version version =
                    com.movtery.zalithlauncher.feature.version.VersionsManager.getCurrentVersion();
            return version == null ? null : version.getGameDir();
        } catch (Throwable t) {
            return null;
        }
    }

    private void realStart(Surface surface){
        // Initial size set
        refreshSize();

        // Tell the platform which rate this surface will render at (Android 11+), so vendor frame-rate
        // controllers keep the panel at the requested mode instead of the 60 Hz app cap.
        DisplayRefreshController.applySurfaceFrameRate(surface);

        //Load Minecraft options:
        MCOptions.INSTANCE.set("fullscreen", "false");
        MCOptions.INSTANCE.set("overrideWidth", String.valueOf(windowWidth));
        MCOptions.INSTANCE.set("overrideHeight", String.valueOf(windowHeight));
        boolean highestRefresh = DisplayRefreshController.isEnabled();
        if (!AllSettings.getForceVsync().getValue()) {
            MCOptions.INSTANCE.set("enableVsync", "false");
            String configuredMaxFps = MCOptions.INSTANCE.get("maxFps");
            if (configuredMaxFps == null) {
                MCOptions.INSTANCE.set("maxFps", "260");
                configuredMaxFps = "260";
            }
            // "Highest Refresh Rate": a saved limit below the panel's rate would waste the requested mode
            // (120 FPS on a 144/165 Hz screen), so it is raised to Minecraft's "Unlimited" (260).
            int configuredLimit;
            try {
                configuredLimit = Integer.parseInt(configuredMaxFps.trim());
            } catch (NumberFormatException e) {
                configuredLimit = PerformanceProfile.MINECRAFT_UNLIMITED_FPS;
            }
            float panelHz = DisplayRefreshController.getRequestedHz();
            if (panelHz <= 0f) panelHz = DisplayRefreshController.getCurrentHz(getContext());
            java.io.File gameDir = getGameDirForOptions();
            int limit = PerformanceProfile.frameRateLimit(configuredLimit, false, panelHz, highestRefresh);
            if (limit > 0) {
                // Remember the player's own limit first, so turning the setting off gives it back.
                FpsLimitStore.save(gameDir, configuredLimit);
                MCOptions.INSTANCE.set("maxFps", String.valueOf(limit));
            } else {
                // The setting is off (or V-Sync is on): undo an earlier raise if this is the value we wrote.
                int restored = PerformanceProfile.restoredLimit(configuredLimit, FpsLimitStore.load(gameDir),
                        AllSettings.getForceVsync().getValue(), highestRefresh);
                if (restored > 0) {
                    MCOptions.INSTANCE.set("maxFps", String.valueOf(restored));
                    FpsLimitStore.clear(gameDir);
                }
            }
            Logging.i("MGLSurface", "Frame rate limit " + MCOptions.INSTANCE.get("maxFps")
                    + " (screen " + panelHz + " Hz, highest refresh rate setting " + highestRefresh + ")");
        }
        String graphicsBackend = com.movtery.zalithlauncher.launch.GraphicsBackend.resolveBackend();
        MCOptions.INSTANCE.set(com.movtery.zalithlauncher.launch.GraphicsBackend.OPTION, "\"" + graphicsBackend + "\"");
        MCOptions.INSTANCE.set(com.movtery.zalithlauncher.launch.GraphicsBackend.STARTED_CLEANLY_OPTION, "true");
        MCOptions.INSTANCE.save();
        MCOptions.INSTANCE.getMcScale();

        JREUtils.setupBridgeWindow(surface);

        new Thread(() -> {
            try {
                // Wait until the listener is attached
                synchronized(mSurfaceReadyListenerLock) {
                    if(mSurfaceReadyListener == null) mSurfaceReadyListenerLock.wait();
                }

                mSurfaceReadyListener.isReady();
            } catch (Throwable e) {
                Tools.showError(getContext(), e, true);
            }
        }, "JVM Main thread").start();
    }

    @Override
    public void onGrabState(boolean isGrabbing) {
        post(()->updateGrabState(isGrabbing));
    }

    /**
     * Picks the processor for the next touch. A visible virtual mouse always wins: its glyph is what the
     * player sees, so the finger must move it even if the grab flag is stale (see TouchRouting).
     */
    private TouchEventProcessor pickEventProcessor(boolean isGrabbing) {
        boolean virtualMouse = TouchRouting.useVirtualMouse(isGrabbing, mInGUIProcessor.isTouchpadDisplayed());
        return virtualMouse ? mInGUIProcessor : mIngameProcessor;
    }

    /**
     * Routes one touch to the processor that matches what is on screen right now. The grab flag is only cached
     * from a frame callback, so a touch that arrives after a missed or late change would otherwise go to the
     * wrong processor: to the camera while a pointer is drawn (a cursor that never moves) or to the pointer
     * while the game owns the mouse.
     */
    private TouchEventProcessor currentTouchProcessor() {
        TouchEventProcessor wanted = pickEventProcessor(CallbackBridge.isGrabbing());
        if (wanted != mCurrentTouchProcessor) {
            mCurrentTouchProcessor.cancelPendingActions();
            mCurrentTouchProcessor = wanted;
        }
        return mCurrentTouchProcessor;
    }

    private void updateGrabState(boolean isGrabbing) {
        if(mLastGrabState != isGrabbing) {
            mCurrentTouchProcessor.cancelPendingActions();
            mCurrentTouchProcessor = pickEventProcessor(isGrabbing);
            mLastGrabState = isGrabbing;
        }
    }

    /** A small interface called when the listener is ready for the first time */
    public interface SurfaceReadyListener {
        void isReady();
    }

    public void setSurfaceReadyListener(SurfaceReadyListener listener){
        synchronized (mSurfaceReadyListenerLock) {
            mSurfaceReadyListener = listener;
            mSurfaceReadyListenerLock.notifyAll();
        }
    }

    public interface OnRenderingStartedListener {
        void isStarted();
    }

    public void setOnRenderingStartedListener(OnRenderingStartedListener listener) {
        mOnRenderingStartedListener = listener;
    }
}
