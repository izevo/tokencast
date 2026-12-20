package dev.tokencast

import android.app.GameManager
import android.app.GameState
import android.content.Context
import android.os.Build
import android.os.PerformanceHintManager
import java.io.File

/**
 * Asks Android for full CPU speed while the model is writing, through the two official channels:
 * the Game Mode "gameplay" state (TokenCast declares itself a game) and a performance-hint session
 * covering llama-server's threads that keeps reporting it is running behind its target.
 * Neither can lift a hardware or thermal limit; they only tell the power manager this work matters.
 */
object Boost {
    @Volatile private var thread: Thread? = null
    @Volatile var hinting = false; private set

    fun start(ctx: Context, pid: Int) {
        stop()
        if (pid <= 0) return
        val app = ctx.applicationContext
        thread = Thread({ run(app, pid) }, "tc-boost").apply { isDaemon = true; start() }
    }

    fun stop() { thread?.interrupt(); thread = null; hinting = false }

    private fun run(ctx: Context, pid: Int) {
        val game = if (Build.VERSION.SDK_INT >= 33) runCatching { ctx.getSystemService(GameManager::class.java) }.getOrNull() else null
        var gameSet = false
        var session: PerformanceHintManager.Session? = null
        try {
            if (game != null && Build.VERSION.SDK_INT >= 33) gameSet = runCatching { game.setGameState(GameState(false, GameState.MODE_GAMEPLAY_UNINTERRUPTIBLE)) }.isSuccess
            if (Build.VERSION.SDK_INT < 31) return
            val phm = ctx.getSystemService(PerformanceHintManager::class.java) ?: return
            val target = 8_000_000L // 8 ms per step
            var tids = intArrayOf()
            var listedAt = 0L
            while (!Thread.currentThread().isInterrupted) {
                val busy = ServerService.busy
                val now = System.currentTimeMillis()
                // llama-server's threads only change when it starts; re-list them every few seconds, not every step.
                if (now - listedAt > (if (busy) 3_000 else 10_000)) {
                    listedAt = now
                    val cur = runCatching { File("/proc/$pid/task").list()?.mapNotNull { it.toIntOrNull() }?.sorted()?.toIntArray() }.getOrNull()
                    if (cur == null || cur.isEmpty()) return
                    if (!cur.contentEquals(tids)) {
                        runCatching { session?.close() }
                        session = runCatching { phm.createHintSession(cur, target) }.getOrNull()
                        tids = cur
                    }
                    hinting = session != null
                }
                // While writing, report each step as twice the target: the governor's cue to raise clocks.
                if (busy) runCatching { session?.reportActualWorkDuration(target * 2) }
                // Idle: wake rarely (the server's own wake lock keeps the CPU up; this thread need not).
                Thread.sleep(if (busy) 20 else 2_000)
            }
        } catch (_: InterruptedException) {
        } finally {
            runCatching { session?.close() }; hinting = false
            // Leave "uninterruptible gameplay" when the server stops, so notifications and the like are normal again.
            if (gameSet && Build.VERSION.SDK_INT >= 33) runCatching { game?.setGameState(GameState(false, GameState.MODE_NONE)) }
        }
    }
}
