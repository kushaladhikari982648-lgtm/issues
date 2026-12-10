package net.kdt.pojavlaunch;

import androidx.annotation.Keep;

/** Singleton class made to log on one file
 * The singleton part can be removed but will require more implementation from the end-dev
 */
@Keep
public class Logger {
    /** Print the text to the log file if not censored */
    public static native void appendToLog(String text);


    /** Reset the log file, effectively erasing any previous logs */
    public static synchronized native void begin(String logFilePath);

    /** Small listener for anything listening to the log */
    public interface eventLogListener {
        void onEventLogged(String text);
    }

    /** Link a log listener to the logger */
    public static native void setLogListener(eventLogListener logListener);

    /**
     * Milliseconds since boot of the last line written to the log, or 0 before the first one.
     *
     * Cheap to poll: it is a counter the native log thread updates, with no JNI callback per line. The stall
     * watchdog uses it as the "the game is still doing something" signal, which works even when no log listener
     * is attached (most launches have none).
     */
    public static native long lastOutputMillis();
}
