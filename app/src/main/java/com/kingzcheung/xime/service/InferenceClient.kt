package com.kingzcheung.xime.service

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.DeadObjectException
import android.os.IBinder
import com.kingzcheung.xime.util.FileLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class InferenceClient(context: Context) {
    // Shared model engines outlive one IME service instance. Binding through that
    // service leaks its connection when Android recreates the input method.
    private val context = context.applicationContext

    companion object {
        private const val TAG = "InferenceClient"
    }

    @Volatile private var service: IInferenceService? = null
    @Volatile private var bound = false

    /** 服务进程死亡/绑定失效时通知宿主：宿主据此重置本地"已加载"假象实现自愈
     *  （AUTO_CREATE 会自动重启服务，但新进程里模型是空的，客户端标志必须跟着复位）。 */
    @Volatile
    var onDisconnected: (() -> Unit)? = null

    @Volatile
    private var connectLatch = CountDownLatch(1)

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            service = IInferenceService.Stub.asInterface(binder)
            bound = true
            connectLatch.countDown()
            FileLogger.i(TAG, "Connected to InferenceService")
        }

        override fun onServiceDisconnected(name: ComponentName) {
            service = null
            bound = false
            onDisconnected?.invoke()
            FileLogger.w(TAG, "InferenceService disconnected (crash?)")
        }

        override fun onBindingDied(name: ComponentName) {
            service = null
            bound = false
            connectLatch.countDown()
            onDisconnected?.invoke()
            FileLogger.e(TAG, "InferenceService binding died")
        }
    }

    /** 服务是否处于可用绑定状态（进程存活且 binder 有效）。 */
    fun isBound(): Boolean = bound && service != null

    suspend fun ensureBound(timeoutMs: Long = 3_000L): Boolean = withContext(Dispatchers.IO) {
        if (isBound()) return@withContext true

        // 服务进程可能崩溃重启：latch 是一次性的，重绑前必须重建，
        // 否则旧 latch 已 countDown 会让 await 立即假成功（实际未连接）
        synchronized(this@InferenceClient) {
            if (isBound()) return@withContext true
            connectLatch = CountDownLatch(1)
            val intent = Intent(context, InferenceService::class.java)
            val ok = context.bindService(intent, connection, Context.BIND_AUTO_CREATE)
            if (!ok) return@withContext false
        }

        val connected = connectLatch.await(timeoutMs, TimeUnit.MILLISECONDS)
        connected && isBound()
    }

    fun unbind() {
        try {
            context.unbindService(connection)
        } catch (_: Exception) {}
        bound = false
        service = null
    }

    private fun requireService(): IInferenceService {
        return service ?: throw IllegalStateException("InferenceService not bound")
    }

    /** binder 调用失败后重置绑定状态；下一次 ensureBound 会重新 bindService。 */
    private fun invalidateBinding() {
        service = null
        bound = false
    }

    suspend fun loadModel(modelId: String, modelPath: String, extraPath: String = ""): Boolean = withContext(Dispatchers.IO) {
        try {
            requireService().loadModel(modelId, modelPath, extraPath)
        } catch (e: DeadObjectException) {
            invalidateBinding()
            FileLogger.e(TAG, "loadModel($modelId) failed: service died", e)
            false
        } catch (e: Exception) {
            FileLogger.e(TAG, "loadModel($modelId) failed", e)
            false
        }
    }

    suspend fun unloadModel(modelId: String) = withContext(Dispatchers.IO) {
        try {
            requireService().unloadModel(modelId)
        } catch (_: Exception) {}
    }

    suspend fun isModelLoaded(modelId: String): Boolean = withContext(Dispatchers.IO) {
        try {
            requireService().isModelLoaded(modelId)
        } catch (_: Exception) {
            false
        }
    }

    suspend fun processAudioBytes(input: ByteArray, sampleRate: Int = 16000): ByteArray = withContext(Dispatchers.IO) {
        try {
            requireService().processAudioBytes(input, sampleRate)
        } catch (_: Exception) {
            input
        }
    }
}
