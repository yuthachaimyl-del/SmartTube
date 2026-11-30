package com.liskovsoft.smartyoutubetv2.tv.ui.playback.car;

import android.graphics.SurfaceTexture;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Surface;

import com.liskovsoft.smartyoutubetv2.common.car.CarLog;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Car build: one video decoder, picture on two screens. The player renders into {@link #getInputSurface()},
 * every frame is then drawn (GPU copy) onto each output surface: the main screen and the second screen.
 */
public final class MirrorRenderer {
    private static final String TAG = "CarMirror";

    /** Called on the main thread once OpenGL is up (ok) or couldn't start (not ok). */
    public interface ReadyListener {
        void onReady(MirrorRenderer renderer, boolean ok);
    }

    private static final String VS =
            "attribute vec4 aPos; attribute vec4 aTex; uniform mat4 uTex; varying vec2 vTex;" +
            "void main(){ gl_Position = aPos; vTex = (uTex * aTex).xy; }";
    private static final String FS =
            "#extension GL_OES_EGL_image_external : require\n" +
            "precision mediump float; varying vec2 vTex; uniform samplerExternalOES sTex;" +
            "void main(){ gl_FragColor = texture2D(sTex, vTex); }";
    private static final float[] QUAD = { // x, y, u, v
            -1, -1, 0, 0,   1, -1, 1, 0,   -1, 1, 0, 1,   1, 1, 1, 1 };

    private final HandlerThread mThread = new HandlerThread("car-mirror");
    private final Handler mHandler;
    private EGLDisplay mDisplay = EGL14.EGL_NO_DISPLAY;
    private EGLContext mContext = EGL14.EGL_NO_CONTEXT;
    private EGLConfig mConfig;
    private EGLSurface mPbuffer = EGL14.EGL_NO_SURFACE;
    private SurfaceTexture mTexture;
    private volatile Surface mInput;
    private int mProgram, mTexId, aPos, aTex, uTex;
    private final float[] mMatrix = new float[16];
    private FloatBuffer mQuad;

    /** One output: a screen's surface and how it is doing. */
    private static final class Target {
        final EGLSurface egl;
        final String name;
        final long addedAt = SystemClock.uptimeMillis();
        volatile long drawnAt;   // the last picture that really went out to it (uptime ms)
        long drawn;              // pictures since the last report
        int fails;               // failed pictures in a row
        boolean tuned;

        Target(EGLSurface egl, String name) {
            this.egl = egl;
            this.name = name;
        }
    }

    private final Map<Surface, Target> mTargets = new ConcurrentHashMap<>();
    private volatile boolean mReleased;
    private long mFrames;
    private volatile long mFrameAt; // the last picture from the decoder (uptime ms)
    private int mLastAddError;
    private long mLastAddErrorAt;

    /**
     * OpenGL starts on its own thread (it can take seconds on a busy head unit), the main thread never waits for it.
     */
    public MirrorRenderer(ReadyListener listener) {
        mThread.start();
        mHandler = new Handler(mThread.getLooper());
        final Handler main = new Handler(Looper.getMainLooper());
        mHandler.post(() -> {
            long start = SystemClock.uptimeMillis();
            boolean ok;
            try {
                init();
                ok = mInput != null;
            } catch (Throwable t) {
                Log.e(TAG, "OpenGL init failed", t);
                mInput = null;
                ok = false;
            }
            Log.i(TAG, "init " + (ok ? "ok" : "FAILED") + " in " + (SystemClock.uptimeMillis() - start) + " ms");
            final boolean fok = ok;
            main.post(() -> listener.onReady(this, fok));
        });
    }

    /** True when this surface is already being drawn by the mirror. */
    public boolean hasTarget(Surface s) {
        return s != null && mTargets.containsKey(s);
    }

    /** Null when OpenGL couldn't start (then fall back to a single screen). */
    public Surface getInputSurface() {
        return mInput;
    }

    /**
     * When this screen last got a picture (uptime ms); while it waits for its first one, the time it was added.
     * 0 when it isn't drawn by the mirror.
     */
    public long lastDrawn(Surface s) {
        Target t = s == null ? null : mTargets.get(s);
        return t == null ? 0 : Math.max(t.drawnAt, t.addedAt);
    }

    /** When the decoder last delivered a picture (uptime ms). */
    public long lastFrameAt() {
        return mFrameAt;
    }

    /**
     * One attempt (the decoder may still hold this surface for a moment: then it fails and the caller tries again).
     */
    public void addTarget(Surface s, String name) {
        if (s == null || !s.isValid() || mReleased) {
            return;
        }
        mHandler.post(() -> {
            if (mReleased || mTargets.containsKey(s) || !s.isValid()) {
                return;
            }
            EGLSurface es = EGL14.EGL_NO_SURFACE;
            try {
                es = EGL14.eglCreateWindowSurface(mDisplay, mConfig, s, new int[]{EGL14.EGL_NONE}, 0);
            } catch (Throwable t) {
                Log.w(TAG, "eglCreateWindowSurface threw", t);
            }
            if (es != null && es != EGL14.EGL_NO_SURFACE) {
                mTargets.put(s, new Target(es, name));
                CarLog.i(TAG, name + " screen added, screens=" + mTargets.size());
            } else {
                int err = EGL14.eglGetError();
                long now = SystemClock.uptimeMillis();
                if (err != mLastAddError || now - mLastAddErrorAt > 5000) { // the caller retries several times a second
                    mLastAddError = err;
                    mLastAddErrorAt = now;
                    CarLog.i(TAG, name + " screen not ready yet, egl error 0x" + Integer.toHexString(err));
                }
            }
        });
    }

    public void removeTarget(Surface s) {
        // synchronous: the caller's surface is about to be destroyed
        runAndWait(() -> {
            Target t = mTargets.remove(s);
            if (t != null) {
                EGL14.eglMakeCurrent(mDisplay, mPbuffer, mPbuffer, mContext);
                EGL14.eglDestroySurface(mDisplay, t.egl);
                CarLog.i(TAG, t.name + " screen removed, screens=" + mTargets.size());
            }
        });
    }

    /** A screen that fails three pictures in a row is let go; its owner (DualScreen's watchdog) attaches it again. */
    private void failed(Surface s, Target t, String what) {
        int err = EGL14.eglGetError();
        if (++t.fails == 1) {
            CarLog.i(TAG, t.name + " screen " + what + ", egl error 0x" + Integer.toHexString(err));
        }
        if (t.fails >= 3 && mTargets.remove(s) != null) {
            EGL14.eglMakeCurrent(mDisplay, mPbuffer, mPbuffer, mContext);
            EGL14.eglDestroySurface(mDisplay, t.egl);
            CarLog.i(TAG, t.name + " screen dropped after " + t.fails + " failed pictures, screens=" + mTargets.size());
        }
    }

    public void release() {
        if (mReleased) {
            return;
        }
        runAndWait(() -> {
            mReleased = true;
            for (Target t : mTargets.values()) {
                EGL14.eglDestroySurface(mDisplay, t.egl);
            }
            mTargets.clear();
            if (mTexture != null) {
                mTexture.release();
            }
            if (mInput != null) {
                mInput.release();
            }
            if (mDisplay != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(mDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
                if (mPbuffer != EGL14.EGL_NO_SURFACE) {
                    EGL14.eglDestroySurface(mDisplay, mPbuffer);
                }
                EGL14.eglDestroyContext(mDisplay, mContext);
                EGL14.eglTerminate(mDisplay);
            }
        });
        mThread.quitSafely();
    }

    private void runAndWait(Runnable r) {
        if (Thread.currentThread() == mThread) {
            r.run();
            return;
        }
        final Object lock = new Object();
        final boolean[] done = {false};
        boolean posted = mHandler.post(() -> {
            try {
                r.run();
            } catch (Throwable ignored) {
            }
            synchronized (lock) {
                done[0] = true;
                lock.notifyAll();
            }
        });
        if (!posted) {
            return;
        }
        synchronized (lock) {
            if (!done[0]) {
                try {
                    lock.wait(1000);
                } catch (InterruptedException ignored) {
                }
            }
        }
    }

    private void init() {
        mDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        int[] ver = new int[2];
        EGL14.eglInitialize(mDisplay, ver, 0, ver, 1);
        int[] attribs = {
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT | EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_NONE};
        EGLConfig[] configs = new EGLConfig[1];
        int[] num = new int[1];
        EGL14.eglChooseConfig(mDisplay, attribs, 0, configs, 0, 1, num, 0);
        mConfig = configs[0];
        mContext = EGL14.eglCreateContext(mDisplay, mConfig, EGL14.EGL_NO_CONTEXT,
                new int[]{EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE}, 0);
        mPbuffer = EGL14.eglCreatePbufferSurface(mDisplay, mConfig,
                new int[]{EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE}, 0);
        EGL14.eglMakeCurrent(mDisplay, mPbuffer, mPbuffer, mContext);

        mProgram = program(VS, FS);
        aPos = GLES20.glGetAttribLocation(mProgram, "aPos");
        aTex = GLES20.glGetAttribLocation(mProgram, "aTex");
        uTex = GLES20.glGetUniformLocation(mProgram, "uTex");
        mQuad = ByteBuffer.allocateDirect(QUAD.length * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        mQuad.put(QUAD).position(0);

        int[] tex = new int[1];
        GLES20.glGenTextures(1, tex, 0);
        mTexId = tex[0];
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, mTexId);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);

        mTexture = new SurfaceTexture(mTexId);
        mTexture.setOnFrameAvailableListener(st -> drawFrame(), mHandler);
        mInput = new Surface(mTexture);
    }

    private void drawFrame() {
        if (mReleased) {
            return;
        }
        try {
            EGL14.eglMakeCurrent(mDisplay, mPbuffer, mPbuffer, mContext);
            mTexture.updateTexImage();
            mTexture.getTransformMatrix(mMatrix);
            mFrameAt = SystemClock.uptimeMillis();
            if (++mFrames % 600 == 1) {
                report();
            }
            for (Map.Entry<Surface, Target> e : mTargets.entrySet()) {
                Target t = e.getValue();
                EGLSurface es = t.egl;
                if (!e.getKey().isValid() || !EGL14.eglMakeCurrent(mDisplay, es, es, mContext)) {
                    failed(e.getKey(), t, "can't be drawn on");
                    continue;
                }
                if (!t.tuned) {
                    t.tuned = true;
                    EGL14.eglSwapInterval(mDisplay, 0); // never wait for this screen: a slow one must not hold up the other
                }
                int[] w = new int[1], h = new int[1];
                EGL14.eglQuerySurface(mDisplay, es, EGL14.EGL_WIDTH, w, 0);
                EGL14.eglQuerySurface(mDisplay, es, EGL14.EGL_HEIGHT, h, 0);
                GLES20.glViewport(0, 0, w[0], h[0]); // both surfaces already have the video's aspect ratio
                GLES20.glClearColor(0, 0, 0, 1);
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
                GLES20.glUseProgram(mProgram);
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
                GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, mTexId);
                GLES20.glUniformMatrix4fv(uTex, 1, false, mMatrix, 0);
                mQuad.position(0);
                GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 16, mQuad);
                GLES20.glEnableVertexAttribArray(aPos);
                mQuad.position(2);
                GLES20.glVertexAttribPointer(aTex, 2, GLES20.GL_FLOAT, false, 16, mQuad);
                GLES20.glEnableVertexAttribArray(aTex);
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
                if (EGL14.eglSwapBuffers(mDisplay, es)) {
                    t.fails = 0;
                    t.drawn++;
                    t.drawnAt = mFrameAt;
                } else {
                    failed(e.getKey(), t, "didn't take the picture");
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "draw failed", t);
        }
    }

    /** Every 600 pictures: how many each screen got. Into the diary only when a screen got clearly fewer. */
    private void report() {
        StringBuilder sb = new StringBuilder("frame ").append(mFrames).append(':');
        boolean odd = mTargets.isEmpty() && mFrames > 1;
        for (Target t : mTargets.values()) {
            sb.append(' ').append(t.name).append('=').append(t.drawn);
            if (mFrames > 1 && t.drawn < 500 && SystemClock.uptimeMillis() - t.addedAt > 30_000) {
                odd = true;
            }
            t.drawn = 0;
        }
        if (mTargets.isEmpty()) {
            sb.append(" no screen");
        }
        if (odd) {
            CarLog.i(TAG, sb.toString());
        } else {
            Log.i(TAG, sb.toString());
        }
    }

    private static int program(String vs, String fs) {
        int v = shader(GLES20.GL_VERTEX_SHADER, vs);
        int f = shader(GLES20.GL_FRAGMENT_SHADER, fs);
        int p = GLES20.glCreateProgram();
        GLES20.glAttachShader(p, v);
        GLES20.glAttachShader(p, f);
        GLES20.glLinkProgram(p);
        return p;
    }

    private static int shader(int type, String src) {
        int s = GLES20.glCreateShader(type);
        GLES20.glShaderSource(s, src);
        GLES20.glCompileShader(s);
        return s;
    }
}
