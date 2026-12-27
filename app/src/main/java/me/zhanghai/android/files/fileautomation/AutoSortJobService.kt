/*
 * Copyright (c) 2026 Filetalino
 */

package me.zhanghai.android.files.fileautomation

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import me.zhanghai.android.files.app.defaultSharedPreferences
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.valueCompat

/**
 * Periodic JobScheduler service that automatically executes enabled Auto-Sort rules in the
 * background every 6 hours when enabled by the user.
 */
class AutoSortJobService : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onStartJob(params: JobParameters?): Boolean {
        scope.launch {
            try {
                val rules = Settings.FILE_RULES.valueCompat.filter { it.enabled }
                for (rule in rules) {
                    FileRuleEngine.runRule(rule, applicationContext)
                }
            } catch (_: Exception) {
            } finally {
                jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        scope.cancel()
        return true
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val JOB_ID = 7319
        private const val PREF_SCHEDULE_ENABLED = "pref_autosort_schedule_enabled"
        private const val INTERVAL_MILLIS = 6L * 60L * 60L * 1000L

        fun isScheduledEnabled(): Boolean =
            try {
                defaultSharedPreferences.getBoolean(PREF_SCHEDULE_ENABLED, false)
            } catch (_: Exception) {
                false
            }

        fun setScheduledEnabled(context: Context, enabled: Boolean) {
            defaultSharedPreferences.edit().putBoolean(PREF_SCHEDULE_ENABLED, enabled).apply()
            syncSchedule(context)
        }

        fun syncSchedule(context: Context) {
            val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
            if (!isScheduledEnabled()) {
                scheduler.cancel(JOB_ID)
                return
            }
            val exists = scheduler.allPendingJobs.any { it.id == JOB_ID }
            if (exists) return
            val info = JobInfo.Builder(JOB_ID, ComponentName(context, AutoSortJobService::class.java))
                .setPeriodic(INTERVAL_MILLIS)
                .setPersisted(false)
                .setRequiresBatteryNotLow(true)
                .build()
            scheduler.schedule(info)
        }
    }
}
