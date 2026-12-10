package com.movtery.zalithlauncher.launch

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import net.kdt.pojavlaunch.Logger
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Watches the game and writes a thread dump into the game log when it stops making progress.
 *
 * A hang is invisible today: when the client stops advancing, the log simply ends, and nothing records which
 * thread stopped or where it was. Two signals are polled here:
 *
 *  * the main looper, with a message it can only answer while it is running, so a blocked UI thread (a deadlock,
 *    a lock held by a JNI callback, a network call on the UI thread) is detected without its cooperation;
 *  * the native log thread's "when did the game last print" counter, so a render thread that stopped while the
 *    UI stayed responsive is caught too.
 *
 * When neither has moved for long enough, every thread's stack is written to latestlog.txt through [Logger], so
 * it travels with the log the player already sends. The timing rules live in [StallDetector], which is tested on
 * a plain JVM; this class only supplies the clock and the threading.
 */
object StallWatchdog {
    /** How often the signals are checked. */
    private const val POLL_INTERVAL_MS = 5_000L

    private val detector = StallDetector()
    @Volatile private var running = false
    @Volatile private var mainThread: Thread? = null

    /** Whether either signal has shown progress since the watchdog started. */
    @Volatile private var everProgressed = false

    /** Starts watching; safe to call more than once (a second call is ignored). */
    @JvmStatic
    fun start() {
        if (running) return
        running = true
        mainThread = Looper.getMainLooper().thread
        Thread({ pollLoop() }, "Stall watchdog").apply {
            isDaemon = true
            start()
        }
    }

    private fun pollLoop() {
        while (running) {
            try {
                pollOnce()
            } catch (t: Throwable) {
                // A watchdog that dies quietly is worse than none: keep watching after a failure.
                Logger.appendToLog("Warning: stall watchdog iteration failed: " + t)
            }
            try {
                Thread.sleep(POLL_INTERVAL_MS)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                return
            }
        }
    }

    private fun pollOnce() {
        val now = SystemClock.uptimeMillis()
        val outputAt = lastGameOutputAt()
        val looperAlive = askTheLooper()
        // A line printed within the last poll interval means the game is still initialising, not hung.
        val printing = outputAt > 0 && now - outputAt < POLL_INTERVAL_MS
        if (looperAlive || printing) {
            everProgressed = true
            detector.progress(now)
        } else if (detector.shouldDump(now, everProgressed)) {
            dumpStacks(detector.stalledFor(now))
        }
    }

    /**
     * When the game last printed a line, or 0 if it never did.
     *
     * Read from the native counter rather than pushed in through a log listener: during a normal launch no
     * listener is attached, so a listener-based signal would be dead exactly when a hang needs it.
     */
    private fun lastGameOutputAt(): Long = try {
        Logger.lastOutputMillis()
    } catch (t: Throwable) {
        // Not fatal: the looper signal still works on its own.
        0L
    }

    /**
     * Posts to the main looper and waits for it. False means the looper did not run the message in time, so the
     * UI thread is blocked.
     */
    private fun askTheLooper(): Boolean {
        val answered = CountDownLatch(1)
        if (!Handler(Looper.getMainLooper()).post { answered.countDown() }) return false
        return try {
            answered.await(POLL_INTERVAL_MS, TimeUnit.MILLISECONDS)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
    }

    private fun dumpStacks(stalledMs: Long) {
        val threads = Thread.getAllStackTraces()
        for (line in StallDetector.describe(
                stalledMs, detector.dumpCount(), detector.maxDumps(), threads.size)) {
            Logger.appendToLog(line)
        }
        // The main thread and any game/renderer thread first: those explain a hang that stops the window
        // updating. The remaining threads follow so a lock held elsewhere is visible too.
        for (interestingFirst in listOf(true, false)) {
            for ((thread, stack) in threads) {
                if (isInteresting(thread) != interestingFirst) continue
                for (line in StallDetector.describeThread(thread.name, thread.state.name, stack)) {
                    Logger.appendToLog(line)
                }
            }
        }
        Logger.appendToLog("--------- STALL DUMP END")
    }

    private fun isInteresting(thread: Thread): Boolean =
        thread === mainThread ||
            thread.name.equals("main", ignoreCase = true) ||
            thread.name.contains("render", ignoreCase = true) ||
            thread.name.contains("glfw", ignoreCase = true)
}
