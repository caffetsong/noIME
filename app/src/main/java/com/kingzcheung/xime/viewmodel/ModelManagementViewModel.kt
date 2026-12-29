package com.kingzcheung.xime.viewmodel

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.kingzcheung.xime.model.DownloadMirrors
import com.kingzcheung.xime.model.DownloadRegion
import com.kingzcheung.xime.model.ModelCategory
import com.kingzcheung.xime.model.ModelImporter
import com.kingzcheung.xime.model.ModelDownloadState
import com.kingzcheung.xime.model.ModelInfo
import com.kingzcheung.xime.model.ModelManager
import com.kingzcheung.xime.model.ModelVersion
import com.kingzcheung.xime.settings.MarketVersionStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ModelItemState(
    val model: ModelInfo,
    val isDownloaded: Boolean = false,
    val diskSize: Long = 0,
    val downloadState: ModelDownloadState = ModelDownloadState.Idle,
    /** 本地已下载的模型版本（无则未下载或版本未知） */
    val installedVersion: String? = null,
    /** 当前已装版本是否由用户主动选定并锁定（不被自动更新换回默认版）。 */
    val isPinned: Boolean = false,
    /** 输入法目录里和这个候选模型同名、认不出版本的文件（挡着下载的这一版装不上）。 */
    val unknownFiles: List<String> = emptyList(),
) {
    /** 是否已有更新：已下载，且默认版本比本地的新；本地版本在目录里认不出时，和默认版本不同就算。 */
    val hasUpdate: Boolean
        get() {
            if (!isDownloaded || installedVersion == null) return false
            val latest = model.resolvedVersion() ?: return false
            val installed = model.versions.firstOrNull { it.version == installedVersion }
                ?: return installedVersion != latest.version
            return com.kingzcheung.xime.model.ModelAutoUpdater.isNewer(model, latest, installed)
        }

    /**
     * 装着别的版本，可以换成 [version]。#1214、#1229：以前装了任意一版，每张版本卡片都写「已安装」、没有按钮，
     * 点卡片只是选中，重开又回到装着的那版，完整版自带 r5 后就没法换成 r6。
     */
    fun canSwitchTo(version: String): Boolean = isDownloaded && installedVersion != null &&
        version != installedVersion && model.downloadableVersions.any { it.version == version }
}

data class ModelManagementUiState(
    val models: List<ModelItemState> = emptyList(),
    val isLoading: Boolean = true,
    val toastMessage: String? = null,
    /** 当前选中的模型 id → 版本字符串（空表示默认版本） */
    val selectedVersions: Map<String, String> = emptyMap(),
    /** 分类过滤：null 表示全部 */
    val selectedCategory: ModelCategory? = null,
    /** 正在从本机导入模型文件。 */
    val isImporting: Boolean = false,
    /** 点了获取，但目录里有认不出版本的同名文件：等用户确认替换。 */
    val pendingReplace: PendingReplace? = null,
    /** 模型下载线路偏好。 */
    val downloadRegion: DownloadRegion = DownloadRegion.AUTO,
    /** 自动模式下的判断结果：是否按中国大陆线路下载。 */
    val detectedChina: Boolean = false,
) {
    /** 商店里按分类过滤后的模型列表；已全部退役的条目不再提供下载（已下载的仍在模型管理里可删）。 */
    val filteredModels: List<ModelItemState>
        get() = models.filter { it.model.downloadableVersions.isNotEmpty() &&
            it.model.id !in RETIRED_MODEL_IDS &&
            (selectedCategory == null || it.model.category == selectedCategory) }

    companion object {
        /** 手写已移除：手写相关模型不再出现在商店里（本机已下载的仍可在模型管理里删）。 */
        private val RETIRED_MODEL_IDS = setOf(
            "ochwpro", "handwriting-formula",
            "handwriting-rare", "japanese-handwriting",
        )
    }
}

/** 获取 [modelId] 前要替换的认不出版本的文件 [files]；[version] 为空时装默认版本。 */
data class PendingReplace(val modelId: String, val modelName: String, val files: List<String>, val version: ModelVersion?)

class ModelManagementViewModel(application: Application) : AndroidViewModel(application) {
    private val context = application.applicationContext

    private val _uiState = MutableStateFlow(ModelManagementUiState(
        downloadRegion = DownloadMirrors.region(context),
        detectedChina = DownloadMirrors.detectChina(context),
    ))
    val uiState: StateFlow<ModelManagementUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            ModelManager.modelsFlow.drop(1).collectLatest { loadModels() }
        }
        viewModelScope.launch {
            var completed = emptySet<String>()
            ModelManager.downloadStates.collectLatest { states ->
                _uiState.update { current ->
                    current.copy(models = current.models.map { item ->
                        val state = states[item.model.id]
                        if (state == null) item else item.copy(downloadState =
                            if (state is ModelDownloadState.Complete) ModelDownloadState.Idle else state)
                    })
                }
                val nowCompleted = states.filterValues { it is ModelDownloadState.Complete }.keys
                if ((nowCompleted - completed).isNotEmpty()) loadModels()
                completed = nowCompleted
            }
        }
        viewModelScope.launch {
            loadModels()
            refreshFromRemote()
        }
    }

    private suspend fun loadModels() {
        // 安装包里本来就有的拍照识别引擎、日语词库和引擎（带模型的安装包）不列出来。
        val packaged = withContext(Dispatchers.IO) { com.kingzcheung.xime.model.packagedPacks(context) }
        val allModels = ModelManager.getAllModels().filterNot { it.id in packaged }
        val versions = withContext(Dispatchers.IO) {
            MarketVersionStore.getAllModelVersions(context)
        }
        val items = allModels.map { model ->
            val downloaded = withContext(Dispatchers.IO) {
                ModelManager.isModelDownloaded(context, model)
            }
            val size = if (downloaded) {
                withContext(Dispatchers.IO) {
                    ModelManager.getModelSizeOnDisk(context, model.id)
                }
            } else 0L
            val installedVersion = if (downloaded) withContext(Dispatchers.IO) {
                ModelManager.installedVersionOf(context, model)?.version
            } ?: versions[model.id] else null
            val pinned = if (downloaded && installedVersion != null) withContext(Dispatchers.IO) {
                com.kingzcheung.xime.model.ModelAutoUpdater.pinnedVersion(context, model.id) == installedVersion
            } else false
            ModelItemState(
                model = model,
                isDownloaded = downloaded,
                diskSize = size,
                unknownFiles = if (downloaded) emptyList() else withContext(Dispatchers.IO) {
                    ModelManager.unknownRuntimeFiles(context, model)
                },
                installedVersion = installedVersion,
                isPinned = pinned,
                downloadState = ModelManager.downloadStates.value[model.id]
                    ?.takeUnless { it is ModelDownloadState.Complete } ?: ModelDownloadState.Idle,
            )
        }
        _uiState.update { it.copy(models = items, isLoading = false) }
    }

    private suspend fun refreshFromRemote() {
        _uiState.update { it.copy(isLoading = true) }
        ModelManager.loadFromRemote(context)
        loadModels()
    }

    fun refresh() {
        // 连点防抖：刷新进行中忽略后续点击（重复拉取网络 index 徒增开销）
        if (_uiState.value.isLoading) return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true) }
            refreshFromRemote()
        }
    }

    /** 仅重新检查本地下载状态（不重新拉取远程 index），用于从本地管理页返回后同步。 */
    fun refreshDownloadedState() {
        viewModelScope.launch { loadModels() }
    }

    fun selectVersion(modelId: String, version: String) {
        _uiState.update {
            it.copy(selectedVersions = it.selectedVersions + (modelId to version))
        }
    }

    fun selectCategory(category: ModelCategory?) {
        _uiState.update { it.copy(selectedCategory = category) }
    }

    /**
     * [replaceUnknown]：用户在提示框里确认替换认不出版本的同名文件。没确认过、目录里又有这样的文件时，
     * 先弹提示（[pendingReplace]），不直接下载：以前下载完装不上，按钮又回到「获取」，用户看不出原因。
     */
    fun downloadModel(modelId: String, version: ModelVersion? = null, replaceUnknown: Boolean = false) {
        val index = _uiState.value.models.indexOfFirst { it.model.id == modelId }
        if (index < 0) return
        val unknown = _uiState.value.models[index].unknownFiles
        if (!replaceUnknown && unknown.isNotEmpty()) {
            _uiState.update { it.copy(pendingReplace = PendingReplace(modelId,
                it.models[index].model.name, unknown, version)) }
            return
        }

        viewModelScope.launch {
            updateModelState(index) {
                it.copy(downloadState = ModelDownloadState.Downloading(0f, 0, -1))
            }

            var downloadError: String? = null
            val selectedVersion = version
                ?: _uiState.value.selectedVersions[modelId]?.let { versionStr ->
                    ModelManager.getModel(modelId)?.versions?.firstOrNull { it.version == versionStr }
                }
            // 点了某一版就先记下：下载在后台接着跑，中途离开这一页时，下面装好后的记录不会执行，
            // 不先记的话自动更新会把特意选的旧版本换掉。没下成时记着的版本和装着的不同，不起作用。
            if (selectedVersion != null) withContext(Dispatchers.IO) {
                com.kingzcheung.xime.model.ModelAutoUpdater.onUserInstalled(
                    context, _uiState.value.models[index].model, selectedVersion)
            }
            ModelManager.downloadModel(context, _uiState.value.models[index].model, { state ->
                when (state) {
                    is ModelDownloadState.Downloading -> {
                        updateModelState(index) { it.copy(downloadState = state) }
                    }
                    is ModelDownloadState.Error -> {
                        downloadError = state.message
                        updateModelState(index) { it.copy(downloadState = state) }
                    }
                    else -> {}
                }
            }, selectedVersion, replaceUnknown = replaceUnknown, pinInstalledVersion = true)

            if (downloadError != null) {
                // 失败原因留在按钮和详情页上，再弹一句：以前这里改回空闲，按钮回到「获取」，看不出发生了什么。
                val unknownNow = withContext(Dispatchers.IO) {
                    ModelManager.unknownRuntimeFiles(context, _uiState.value.models[index].model)
                }
                updateModelState(index) { it.copy(unknownFiles = unknownNow) }
                _uiState.update { s -> s.copy(toastMessage = downloadError) }
            } else {
                val downloaded = withContext(Dispatchers.IO) {
                    ModelManager.isModelDownloaded(context, modelId)
                }
                val size = if (downloaded) {
                    withContext(Dispatchers.IO) {
                        ModelManager.getModelSizeOnDisk(context, modelId)
                    }
                } else 0L
                // 版本由 ModelManager 与最终安装一起记录，UI 不在删除后补写旧下载版本。
                val actualVersion = if (downloaded) withContext(Dispatchers.IO) {
                    MarketVersionStore.getModelVersion(context, modelId)
                } else null
                val pinned = if (downloaded && actualVersion != null) {
                    // 特意装了旧版本就固定在这一版，不被自动更新换掉；装最新版时解除。
                    withContext(Dispatchers.IO) {
                        val model = _uiState.value.models[index].model
                        com.kingzcheung.xime.model.ModelAutoUpdater.onUserInstalled(context, model,
                            model.versions.firstOrNull { it.version == actualVersion })
                        com.kingzcheung.xime.model.ModelAutoUpdater.pinnedVersion(context, modelId) == actualVersion
                    }
                } else false
                updateModelState(index) {
                    it.copy(
                        isDownloaded = downloaded,
                        diskSize = size,
                        installedVersion = actualVersion,
                        isPinned = pinned,
                        downloadState = ModelDownloadState.Idle,
                        unknownFiles = if (downloaded) emptyList() else it.unknownFiles,
                    )
                }
                if (downloaded) {
                    if (actualVersion != null) {
                        _uiState.update { s ->
                            s.copy(selectedVersions = s.selectedVersions + (modelId to actualVersion))
                        }
                    }
                    // 词组模型键盘马上换上（RimeEngine.reloadT9ModelIfChanged），其他候选模型仍要重启输入法。
                    val ngram = modelId in com.kingzcheung.xime.model.CandidateModelCatalog.NGRAM_TIERS
                    val message = when {
                        ngram -> "已安装，已生效"
                        ModelManager.getModel(modelId)?.category == com.kingzcheung.xime.model.ModelCategory.CANDIDATE ->
                            "已安装，重新启动输入法后生效"
                        else -> "模型下载完成"
                    }
                    _uiState.update { s -> s.copy(toastMessage = message) }
                }
            }
        }
    }

    fun deleteModel(modelId: String) {
        viewModelScope.launch {
            val success = withContext(Dispatchers.IO) {
                ModelManager.deleteModel(context, modelId)
            }
            if (success) {
                withContext(Dispatchers.IO) {
                    MarketVersionStore.removeModelVersion(context, modelId)
                    com.kingzcheung.xime.model.ModelAutoUpdater.onUserDeleted(context, modelId)
                }
                val index = _uiState.value.models.indexOfFirst { it.model.id == modelId }
                if (index >= 0) {
                    updateModelState(index) {
                        it.copy(isDownloaded = false, diskSize = 0, installedVersion = null, isPinned = false)
                    }
                }
                _uiState.update { s -> s.copy(toastMessage = "模型已删除") }
            } else {
                // 以前删不掉时什么都不提示，看起来像按钮没反应。
                _uiState.update { s -> s.copy(toastMessage = "删除失败") }
            }
        }
    }

    /** 提示框里点了「替换」：下载并换掉认不出版本的同名文件。 */
    fun confirmReplace() {
        val pending = _uiState.value.pendingReplace ?: return
        _uiState.update { it.copy(pendingReplace = null) }
        downloadModel(pending.modelId, pending.version, replaceUnknown = true)
    }

    fun dismissReplace() {
        _uiState.update { it.copy(pendingReplace = null) }
    }

    /** 模型管理里删掉认不出版本的同名文件（用户已确认）。 */
    fun deleteUnknownFiles(modelId: String) {
        val model = ModelManager.getModel(modelId) ?: return
        viewModelScope.launch {
            val success = withContext(Dispatchers.IO) { ModelManager.deleteUnknownRuntimeFiles(context, model) }
            loadModels()
            _uiState.update { s -> s.copy(toastMessage = if (success) "已删除" else "删除失败") }
        }
    }

    fun setDownloadRegion(region: DownloadRegion) {
        DownloadMirrors.setRegion(context, region)
        _uiState.update { it.copy(downloadRegion = region) }
    }

    /** 从选中的文件、整合包或文件夹导入；按哈希自动认出属于哪个模型。 */
    fun importDocuments(uris: List<Uri>) = runImport { ModelImporter.importDocuments(context, uris) }

    fun importTree(treeUri: Uri) = runImport { ModelImporter.importTree(context, treeUri) }

    private fun runImport(block: suspend () -> ModelImporter.Report) {
        if (_uiState.value.isImporting) return
        _uiState.update { it.copy(isImporting = true) }
        viewModelScope.launch {
            val message = try { block().message() } catch (e: Exception) { "导入失败：${e.message}" }
            loadModels()
            _uiState.update { it.copy(isImporting = false, toastMessage = message) }
        }
    }

    fun clearToast() {
        _uiState.update { it.copy(toastMessage = null) }
    }

    private fun updateModelState(index: Int, transform: (ModelItemState) -> ModelItemState) {
        _uiState.update { state ->
            val updated = state.models.toMutableList()
            updated[index] = transform(updated[index])
            state.copy(models = updated)
        }
    }
}
