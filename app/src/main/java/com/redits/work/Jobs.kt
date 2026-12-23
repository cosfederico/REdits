package com.redits.work

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.redits.MainActivity
import com.redits.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** Kinds of work that compete for the same resource wait for each other. */
enum class Lane(permits: Int) {
    MEDIA(2), MODEL(1), NET(3), EXPORT(1);

    val gate = Semaphore(permits)
}

/** [detail] names what the job works on, when the title does not. */
data class JobState(val key: String, val title: String, val detail: String, val progress: Float = 0f, val waiting: Boolean = true, val pace: Pace? = null) {
    fun left(now: Long = SystemClock.elapsedRealtime()) = if (waiting) "Waiting" else timeLeft(pace?.left(now))
}

/** A finished job, or a failed one when [error] is set. */
class JobEnd(val key: String, val title: String, val detail: String, val error: String?, val at: Long = System.currentTimeMillis(), val retry: () -> Unit = {})

/** Long work that outlives screens. A foreground service keeps the process alive while anything runs. */
object Jobs {
    /** Smaller moves of progress are not worth a redraw. */
    const val STEP = 0.005f

    private lateinit var app: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val handles = HashMap<String, Job>()
    private val _running = MutableStateFlow<Map<String, JobState>>(emptyMap())
    private val _ended = MutableStateFlow<List<JobEnd>>(emptyList())
    private val _errors = MutableSharedFlow<String>(extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val running: StateFlow<Map<String, JobState>> = _running
    /** Newest first, for this run of the app. Cancelled jobs are left out. */
    val ended: StateFlow<List<JobEnd>> = _ended
    val errors: SharedFlow<String> = _errors

    fun init(context: Context) { app = context.applicationContext }

    fun fail(message: String) { _errors.tryEmit(message) }

    fun clearEnded(key: String? = null) = _ended.update { l -> l.filter { key != null && it.key != key } }

    /** Starts [block] unless a job with this key is already running. */
    @Synchronized
    fun start(key: String, title: String, lane: Lane, detail: String = "", block: suspend (progress: (Float) -> Unit) -> Unit) {
        if (handles[key]?.isActive == true) return
        _running.update { it + (key to JobState(key, title, detail)) }
        _ended.update { l -> l.filter { it.key != key } }
        fun end(error: String?) = _ended.update { l -> (listOf(JobEnd(key, title, detail, error) { start(key, title, lane, detail, block) }) + l).take(50) }
        handles[key] = scope.launch(Dispatchers.IO) {
            try {
                lane.gate.withPermit {
                    _running.update { m -> m[key]?.let { m + (key to it.copy(waiting = false, pace = Pace(SystemClock.elapsedRealtime()))) } ?: m }
                    block { p -> _running.update { m -> m[key]?.let { if (p - it.progress >= STEP || p < it.progress) m + (key to it.copy(progress = p, pace = it.pace?.step(p, SystemClock.elapsedRealtime()))) else m } ?: m } }
                }
                end(null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // Stopping a tool midway makes it complain; that is still the user's cancel
                ensureActive()
                Log.e("Jobs", "$key failed", e)
                val why = e.message?.lineSequence()?.firstOrNull { it.isNotBlank() }?.take(140) ?: "failed"
                end(why)
                fail("$title: $why")
            } finally {
                _running.update { it - key }
            }
        }
        // Not allowed from the background; the job then simply runs without the service
        runCatching { ContextCompat.startForegroundService(app, Intent(app, WorkService::class.java)) }
    }

    @Synchronized
    fun cancel(key: String) { handles[key]?.cancel() }
}

class WorkService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL, "Tasks", NotificationManager.IMPORTANCE_LOW))
        show(Jobs.running.value.values)
        scope.launch {
            Jobs.running.collect { m ->
                if (m.isEmpty()) stopSelf() else {
                    show(m.values)
                    kotlinx.coroutines.delay(500)
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        show(Jobs.running.value.values)
        if (Jobs.running.value.isEmpty()) stopSelf()
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) = stopSelf()

    private fun show(jobs: Collection<JobState>) {
        val first = jobs.firstOrNull()
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_logo)
            .setContentTitle(first?.title ?: getString(R.string.app_name))
            .setContentText(listOfNotNull(first?.left(), if (jobs.size > 1) "+${jobs.size - 1}" else null).joinToString("  ·  "))
            .setProgress(100, ((first?.progress ?: 0f) * 100).toInt(), first == null || first.progress <= 0f)
            .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open).build()
        runCatching { ServiceCompat.startForeground(this, 1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) }
    }

    override fun onDestroy() {
        scope.coroutineContext[Job]?.cancel()
        super.onDestroy()
    }

    private companion object { const val CHANNEL = "tasks" }
}
