package com.famicombro.pocketcommander.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.famicombro.pocketcommander.filesystem.SharedAccessStatus
import com.famicombro.pocketcommander.filesystem.SharedVolume
import com.famicombro.pocketcommander.filesystem.VolumeUnavailableException
import com.famicombro.pocketcommander.model.FileItem
import java.io.FileNotFoundException
import java.nio.file.AccessDeniedException
import java.nio.file.NoSuchFileException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal class BrowserViewModel(
    private val readDirectory: suspend (BrowserLocation) -> Result<List<FileItem>>,
    private val discoverVolumes: suspend () -> List<SharedVolume>,
    private val checkAccess: () -> SharedAccessStatus,
    private val hasSafAccess: (BrowserLocation.Saf) -> Boolean,
    private val testScope: CoroutineScope? = null
) : ViewModel() {
    private val scope get() = testScope ?: viewModelScope
    private val mutableState = MutableStateFlow(BrowserState())
    val state = mutableState.asStateFlow()
    private val reads = mutableMapOf<PanelId, Job>()
    private var discovery: Job? = null
    private var discoveryRequest = 0L
    private var pendingAccess: PanelId? = null

    fun activate(id: PanelId) {
        mutableState.value = state.value.copy(active = id)
        initialize(id)
    }

    fun setDisplay(mode: DisplayMode) {
        mutableState.value = state.value.copy(mode = mode)
    }

    fun showBoth() {
        PanelId.entries.forEach(::initialize)
    }

    fun expectSharedAccess(id: PanelId) {
        pendingAccess = id
    }

    fun cancelSharedAccessRequest() {
        pendingAccess = null
    }

    fun checkSources(openGrantedRoot: Boolean = false) {
        val access = checkAccess()
        discovery?.cancel()
        val request = ++discoveryRequest
        val previous = state.value
        mutableState.value = previous.copy(
            access = access,
            volumes = if (access == SharedAccessStatus.ALLOWED) previous.volumes else emptyList(),
            volumeStatus = if (access == SharedAccessStatus.ALLOWED) ReadStatus.LOADING else ReadStatus.NO_ACCESS
        )
        PanelId.entries.forEach { id ->
            when (val location = state.value.panel(id).location) {
                is BrowserLocation.Shared -> if (access != SharedAccessStatus.ALLOWED) {
                    invalidate(id, ReadStatus.NO_ACCESS)
                }
                is BrowserLocation.Saf -> if (!hasSafAccess(location)) {
                    invalidate(id, ReadStatus.NO_ACCESS)
                }
                else -> Unit
            }
        }
        if (access != SharedAccessStatus.ALLOWED) {
            if (openGrantedRoot) pendingAccess = null
            initialize(state.value.active)
            return
        }

        discovery = scope.launch {
            val volumes = try {
                discoverVolumes()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (request == discoveryRequest) {
                    mutableState.value = state.value.copy(volumeStatus = ReadStatus.ERROR)
                    initialize(state.value.active)
                }
                return@launch
            }
            ensureActive()
            if (request != discoveryRequest) return@launch
            if (checkAccess() != SharedAccessStatus.ALLOWED) {
                checkSources(openGrantedRoot)
                return@launch
            }
            mutableState.value = state.value.copy(volumes = volumes, volumeStatus = ReadStatus.READY)
            PanelId.entries.forEach { id ->
                val location = state.value.panel(id).location as? BrowserLocation.Shared
                    ?: return@forEach
                if (volumes.none { it.matches(location.volume) }) {
                    invalidate(id, ReadStatus.UNAVAILABLE)
                } else if (state.value.panel(id).status in setOf(ReadStatus.NO_ACCESS, ReadStatus.UNAVAILABLE)) {
                    load(id)
                }
            }

            val requested = pendingAccess
            pendingAccess = null
            if (requested != null) {
                navigate(requested, defaultLocation())
            }
            initialize(state.value.active)
        }
    }

    fun openVolume(id: PanelId, volume: SharedVolume) {
        if (state.value.volumes.any { it.matches(volume) }) {
            navigate(id, BrowserLocation.Shared(volume))
        }
    }

    fun openDirectory(id: PanelId, item: FileItem) {
        val panel = state.value.panel(id)
        val currentItem = panel.files.firstOrNull { it.resource.id == item.resource.id } ?: return
        panel.location?.child(currentItem)?.let { navigate(id, it) }
    }

    fun navigate(id: PanelId, target: BrowserLocation) {
        val panel = state.value.panel(id)
        if (panel.location == target) return
        update(id, panel.navigate(target))
        load(id)
    }

    fun goToParent(id: PanelId) {
        state.value.panel(id).location?.parent()?.let { navigate(id, it) }
    }

    fun goBack(id: PanelId) {
        val panel = state.value.panel(id).goBack() ?: return
        update(id, panel)
        load(id)
    }

    fun refresh(id: PanelId) {
        checkSources()
        load(id)
    }

    fun rememberPosition(id: PanelId, location: BrowserLocation, request: Long, position: ListPosition) {
        val panel = state.value.panel(id)
        val visit = panel.visit ?: return
        if (visit.location == location && panel.request == request && panel.status == ReadStatus.READY) {
            update(id, panel.copy(visit = visit.copy(position = position)))
        }
    }

    private fun initialize(id: PanelId) {
        if (state.value.panel(id).location != null) return
        if (state.value.access == null || state.value.volumeStatus == ReadStatus.LOADING) return
        navigate(id, defaultLocation())
    }

    private fun defaultLocation(): BrowserLocation =
        state.value.volumes.firstOrNull { it.primary }?.let { BrowserLocation.Shared(it) }
            ?: BrowserLocation.Volumes

    private fun invalidate(id: PanelId, status: ReadStatus) {
        reads.remove(id)?.cancel()
        val panel = state.value.panel(id)
        update(id, panel.copy(request = panel.request + 1, status = status, files = emptyList()))
    }

    private fun load(id: PanelId) {
        val panel = state.value.panel(id)
        val location = panel.location ?: return
        if (location == BrowserLocation.Volumes) {
            invalidate(id, ReadStatus.READY)
            return
        }
        invalidate(id, ReadStatus.LOADING)
        val request = state.value.panel(id).request
        reads[id] = scope.launch {
            val result = try {
                readDirectory(location)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
            ensureActive()
            val status = when (val error = result.exceptionOrNull()) {
                null -> ReadStatus.READY
                is CancellationException -> throw error
                is SecurityException, is AccessDeniedException -> ReadStatus.NO_ACCESS
                is VolumeUnavailableException, is FileNotFoundException, is NoSuchFileException -> ReadStatus.UNAVAILABLE
                else -> ReadStatus.ERROR
            }
            update(id, state.value.panel(id).complete(request, result.getOrDefault(emptyList()), status))
        }
    }

    private fun update(id: PanelId, panel: PanelState) {
        mutableState.value = state.value.withPanel(id, panel)
    }
}
