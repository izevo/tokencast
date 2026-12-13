package dev.tokencast

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent

/** Starts the server after a reboot or an app update, if the user left it switched on. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val p = Prefs(ctx)
        KeepAliveJob.schedule(ctx)
        val boot = intent.action != Intent.ACTION_MY_PACKAGE_REPLACED
        if (p.wantRunning && (!boot || p.startOnBoot)) ServerService.ensure(ctx)
    }
}

/** Every 15 minutes (the shortest Android allows): if the server should be on but isn't, start it. */
class KeepAliveJob : JobService() {
    override fun onStartJob(params: JobParameters?): Boolean {
        ServerService.ensure(this)
        return false
    }
    override fun onStopJob(params: JobParameters?) = true

    companion object {
        private const val ID = 4242
        fun schedule(ctx: Context) {
            val js = ctx.getSystemService(JobScheduler::class.java) ?: return
            if (js.getPendingJob(ID) != null) return
            js.schedule(JobInfo.Builder(ID, ComponentName(ctx, KeepAliveJob::class.java))
                .setPeriodic(15 * 60 * 1000L)
                .setPersisted(true)
                .build())
        }
    }
}
