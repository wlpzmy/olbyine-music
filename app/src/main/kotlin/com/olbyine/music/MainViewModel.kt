package com.olbyine.music

import android.app.Application
import android.content.IntentSender
import android.net.Uri
import android.provider.DocumentsContract
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.olbyine.music.data.AlbumInfo
import com.olbyine.music.data.AppleMusicSettings
import com.olbyine.music.data.MotionArtwork
import com.olbyine.music.data.MotionArtworkRepository
import com.olbyine.music.data.UiStyle
import com.olbyine.music.data.ArtistInfo
import com.olbyine.music.data.AudioFileTagSnapshot
import com.olbyine.music.data.AudioFileTagValues
import com.olbyine.music.data.AudioFileTagWriteOptions
import com.olbyine.music.data.AudioFileTagWriter
import com.olbyine.music.data.FileTagWriteLog
import com.olbyine.music.data.FileTagWriteMessages
import com.olbyine.music.data.FileTagWritePendingStore
import com.olbyine.music.data.FileTagWritePreparer
import com.olbyine.music.data.LocalAudioFile
import com.olbyine.music.data.LocalFileTagStorage
import com.olbyine.music.data.ArtworkPaletteRepository
import com.olbyine.music.data.MetadataCandidate
import com.olbyine.music.data.MetadataSource
import com.olbyine.music.data.PendingFileTagWrite
import com.olbyine.music.data.OnlineMetadataRepository
import com.olbyine.music.data.RemotePlaylist
import com.olbyine.music.data.RemoteSong
import com.olbyine.music.data.SpotifyPlaylistSummary
import com.olbyine.music.data.LyricsDocument
import com.olbyine.music.data.LyricsCandidate
import com.olbyine.music.data.LyricsMatchStatus
import com.olbyine.music.data.LyricsMatcher
import com.olbyine.music.data.LyricsSearchSource
import com.olbyine.music.data.LyricsParser
import com.olbyine.music.data.Playlist
import com.olbyine.music.data.ThemeMode
import com.olbyine.music.data.Track
import com.olbyine.music.data.UserSettings
import com.olbyine.music.data.StartPageCatalog
import com.olbyine.music.data.StartTarget
import com.olbyine.music.data.StartupConsumption
import com.olbyine.music.playback.ExternalMediaMonitor
import com.olbyine.music.playback.ExternalNowPlaying
import com.olbyine.music.playback.PlaybackState
import com.olbyine.music.playback.UsbBitPerfectState
import com.olbyine.music.playback.UsbBitPerfectStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.DataInputStream
import java.io.FileInputStream
import java.util.UUID
import kotlin.math.abs

enum class AppDestination { NOW_PLAYING, LIBRARY, ONLINE, SETTINGS }

enum class OutputMode(val label: String, val description: String) {
    STANDARD("标准", "16 位，经系统混音器输出，兼容性最好"),
    HI_RES("高解析", "32 位浮点输出，24 位音源不会被截成 16 位"),
    USB_DRIVER("USB 独占", "Olbyine 自带驱动直连 USB DAC，绕过系统音频"),
}

fun com.olbyine.music.data.UserSettings.outputMode(): OutputMode = when {
    usbDirectDriver -> OutputMode.USB_DRIVER
    floatOutput -> OutputMode.HI_RES
    else -> OutputMode.STANDARD
}
enum class LibraryFilter { ALL, FAVORITES }
enum class LibraryViewMode { LIST, GRID, TILES }
enum class LibrarySortMode(val label: String, val defaultDescending: Boolean = false) {
    TITLE("歌曲名"),
    ARTIST("艺术家"),
    ALBUM("专辑"),
    RECENT("最近导入", true),
    EDITED("修改时间", true),
    PLAYS("播放次数", true),
    TRACK_NUMBER("曲目编号"),
}

val AlbumOrder: Comparator<Track> = compareBy<Track> { if (it.discNumber > 0) it.discNumber else 1 }
    .thenBy { if (it.trackNumber > 0) it.trackNumber else Int.MAX_VALUE }
    .thenBy { it.displayName.lowercase() }

data class OnlineLyricsUiState(
    val trackId: String? = null,
    val visible: Boolean = false,
    val selectedSource: LyricsSearchSource = LyricsSearchSource.ALL,
    val queryTitle: String = "",
    val queryArtist: String = "",
    val searching: Boolean = false,
    val downloading: Boolean = false,
    val candidates: List<LyricsCandidate> = emptyList(),
    val message: String? = null,
)

enum class PlaylistSource(val label: String) { NETEASE("网易云"), SPOTIFY("Spotify") }

enum class StreamedSource(val label: String) { NETEASE("网易云"), LX("洛雪"), SOUNDCLOUD("SoundCloud") }

data class StreamedPlaylistItem(
    val key: String,
    val name: String,
    val count: Int,
    val cover: String?,
    val source: StreamedSource,
)

data class StreamedPlaylistUiState(
    val open: Boolean = false,
    val target: String? = null,
    val source: StreamedSource = StreamedSource.NETEASE,
    val loading: Boolean = false,
    val items: List<StreamedPlaylistItem> = emptyList(),
    val importing: String? = null,
    val message: String? = null,
)

data class PlaylistImportUiState(
    val visible: Boolean = false,
    val source: PlaylistSource = PlaylistSource.NETEASE,
    val spotifyConnected: Boolean = false,
    val spotifyClientId: String = "",
    val spotifyPlaylists: List<SpotifyPlaylistSummary> = emptyList(),
    val loading: Boolean = false,
    val playlist: RemotePlaylist? = null,
    val matches: Map<String, String> = emptyMap(),
    val message: String? = null,
)

data class ExternalLyricsUiState(
    val visible: Boolean = false,
    val access: Boolean = false,
    val nowPlaying: ExternalNowPlaying? = null,
    val document: LyricsDocument = LyricsDocument.Empty,
    val searching: Boolean = false,
    val message: String? = null,
    val fallbackArtworkPath: String? = null,
    val fallbackKey: String? = null,
) {
    val artworkPath: String?
        get() = nowPlaying?.artworkPath ?: fallbackArtworkPath?.takeIf { fallbackKey == nowPlaying?.key }
}

data class NeteaseLoginUiState(
    val qrContent: String? = null,
    val status: com.olbyine.music.data.QrLoginStatus? = null,
    val busy: Boolean = false,
    val error: String? = null,
)

data class NeteaseUiState(
    val account: com.olbyine.music.data.NeteaseAccount? = null,
    val playlists: List<com.olbyine.music.data.NeteasePlaylistSummary> = emptyList(),
    val loading: Boolean = false,
    val message: String? = null,
    val openPlaylist: com.olbyine.music.data.NeteasePlaylistSummary? = null,
    val songs: List<com.olbyine.music.data.NeteaseSong> = emptyList(),
    val songsLoading: Boolean = false,
    val songsPartial: Boolean = false,
    val liked: Set<Long> = emptySet(),
    val localMatches: Map<Long, String> = emptyMap(),
    val login: NeteaseLoginUiState? = null,
)

data class MetadataMatchUiState(
    val visible: Boolean = false,
    val trackId: String? = null,
    val queryTitle: String = "",
    val queryArtist: String = "",
    val searching: Boolean = false,
    val applying: Boolean = false,
    val candidates: List<MetadataCandidate> = emptyList(),
    val message: String? = null,
)

data class FileTagFieldRow(
    val label: String,
    val oldValue: String,
    val newValue: String,
)

enum class FileTagAuthorizationKind {
    MEDIA_READ_PERMISSION,
    MEDIASTORE_WRITE,
    SAF_TREE,
}

data class FileTagAuthorizationRequest(
    val id: Long,
    val kind: FileTagAuthorizationKind,
    val permission: String? = null,
    val intentSender: IntentSender? = null,
    val initialTreeUri: Uri? = null,
)

data class FileTagWriteUiState(
    val visible: Boolean = false,
    val loading: Boolean = false,
    val writing: Boolean = false,
    val waitingAuthorization: Boolean = false,
    val authorizationRequest: FileTagAuthorizationRequest? = null,
    val trackId: String? = null,
    val trackTitle: String = "",
    val filePath: String = "",
    val format: String = "",
    val supported: Boolean = true,
    val error: String? = null,
    val oldSnapshot: AudioFileTagSnapshot? = null,
    val values: AudioFileTagValues? = null,
    val fields: List<FileTagFieldRow> = emptyList(),
    val hasNewCover: Boolean = false,
    val hasNewLyrics: Boolean = false,
    val overwriteTags: Boolean = true,
    val overwriteCover: Boolean = true,
    val overwriteLyrics: Boolean = true,
    val resultSuccess: Boolean? = null,
    val resultMessage: String? = null,
    val resultSnapshot: AudioFileTagSnapshot? = null,
    val resultOriginalIntact: Boolean? = null,
    val resultStage: String? = null,
    val stageLog: String = "",
    val guardWarning: String = "",
    val suggestedFileName: String = "",
    val scrapeCandidates: List<MetadataCandidate> = emptyList(),
    val scraping: Boolean = false,
    val scrapeMessage: String = "",
)

data class MainUiState(
    val tracks: List<Track> = emptyList(),
    val streamedTracks: List<Track> = emptyList(),
    val visibleTracks: List<Track> = emptyList(),
    val playlists: List<Playlist> = emptyList(),
    val currentTrack: Track? = null,
    val lxFavorites: Set<Long> = emptySet(),
    val queue: List<Track> = emptyList(),
    val playback: PlaybackState = PlaybackState(),
    val usbBitPerfectState: UsbBitPerfectState = UsbBitPerfectState(UsbBitPerfectStatus.NO_DEVICE),
    val settings: UserSettings = UserSettings(),
    val artworkColors: List<Int> = ArtworkPaletteRepository.DefaultColors,
    val destination: AppDestination = AppDestination.LIBRARY,
    val libraryFilter: LibraryFilter = LibraryFilter.ALL,
    val libraryViewMode: LibraryViewMode = LibraryViewMode.LIST,
    val librarySortMode: LibrarySortMode = LibrarySortMode.TITLE,
    val librarySortDescending: Boolean = false,
    /** 全部歌曲 / 收藏按自定义顺序排列（长按菜单按钮拖动调整） */
    val libraryCustomOrder: Boolean = false,
    val libraryFolderId: String? = null,
    val activePlaylistId: String? = null,
    val search: String = "",
    val lyricsVisible: Boolean = false,
    val importing: Boolean = false,
    val onlineLyrics: OnlineLyricsUiState = OnlineLyricsUiState(),
    val message: String? = null,
    val trackKeys: Map<String, TrackSortKeys> = emptyMap(),
    val libraryLoaded: Boolean = false,
)

data class PlayOrigin(
    val kind: String,
    val id: String,
    val title: String = "",
    val cover: String? = null,
    val scPlaylist: com.olbyine.music.data.ScPlaylist? = null,
    val ndAlbum: com.olbyine.music.data.NdAlbum? = null,
    val ndPlaylist: com.olbyine.music.data.NdPlaylist? = null,
)

private fun PlayOrigin.scStubPlaylist(): com.olbyine.music.data.ScPlaylist? {
    if (kind != "sc:playlist") return null
    val playlistId = id.substringAfterLast(':').toLongOrNull() ?: return null
    return com.olbyine.music.data.ScPlaylist(
        id = playlistId,
        title = title.ifBlank { "歌单" },
        user = com.olbyine.music.data.ScUser(0, "", null),
        artworkUrl = cover,
        trackCount = 0,
        album = false,
    )
}

private fun PlayOrigin.ndStubAlbum(): com.olbyine.music.data.NdAlbum? {
    if (kind != "nd:album" || id.isBlank()) return null
    return com.olbyine.music.data.NdAlbum(
        id = id,
        name = title.ifBlank { "专辑" },
        artist = "",
        artistId = null,
        coverArt = cover,
        songCount = 0,
        year = 0,
        durationSec = 0L,
        starred = false,
    )
}

private fun PlayOrigin.ndStubPlaylist(): com.olbyine.music.data.NdPlaylist? {
    if (kind != "nd:playlist" || id.isBlank()) return null
    return com.olbyine.music.data.NdPlaylist(id = id, name = title.ifBlank { "歌单" }, songCount = 0, coverArt = cover, owner = "")
}

data class LibraryReveal(
    val trackId: String,
    val kind: String,
    val id: String,
)

data class OnlineReveal(
    val provider: String,
    val trackId: String,
    val title: String = "",
    val artist: String = "",
    val songId: Long = 0,
    val scTrackId: Long = 0,
    val scPlaylist: com.olbyine.music.data.ScPlaylist? = null,
    val ndAlbum: com.olbyine.music.data.NdAlbum? = null,
    val ndPlaylist: com.olbyine.music.data.NdPlaylist? = null,
)

data class KuwoUiState(
    val query: String = "",
    val searching: Boolean = false,
    val hot: List<String> = emptyList(),
    val results: List<com.olbyine.music.data.KuwoSong> = emptyList(),
    val playlists: List<com.olbyine.music.data.KuwoPlaylist> = emptyList(),
    val searchingPlaylists: Boolean = false,
    /** 洛雪搜索：所选平台 kw/wy/tx/kg 与类型 song/artist/album/playlist */
    val searchPlatform: String = com.olbyine.music.data.LxPlatformSearch.KW,
    val searchType: String = com.olbyine.music.data.LxPlatformSearch.TYPE_SONG,
    val searchArtists: List<com.olbyine.music.data.LxSearchArtist> = emptyList(),
    val searchAlbums: List<com.olbyine.music.data.LxSearchAlbum> = emptyList(),
    val searchPlaylists: List<com.olbyine.music.data.LxSearchPlaylist> = emptyList(),
    val recommend: List<com.olbyine.music.data.KuwoPlaylist> = emptyList(),
    val recommendSort: String = "hot",
    val loadingRecommend: Boolean = false,
    val boards: List<com.olbyine.music.data.KuwoBoard> = emptyList(),
    val loadingBoards: Boolean = false,
    val mine: List<com.olbyine.music.data.LxPlaylist> = emptyList(),
    val mineOpen: Boolean = false,
    val importing: String? = null,
    val collection: com.olbyine.music.data.KuwoCollection? = null,
    val collectionId: String = "",
    val loadingCollection: Boolean = false,
    val message: String? = null,
)

data class BackupUiState(
    val busy: Boolean = false,
    val message: String? = null,
    val lastBackupAt: Long = 0L,
    val lastRestoreAt: Long = 0L,
)

data class NeteaseDownloadState(
    val songId: Long,
    val title: String,
    val level: String,
    val progress: Float = 0f,
    val done: Boolean = false,
    val failed: Boolean = false,
    val paused: Boolean = false,
    val fileName: String = "",
    val bytes: Long = 0L,
    val totalBytes: Long = 0L,
    val speedBytesPerSec: Long = 0L,
    val etaSeconds: Long = 0L,
    val threads: Int = 0,
    val route: String = "",
    val stage: String = "准备中",
)

/** T21 第二期批量标签 UI 状态 */
data class BatchTagUiState(
    val visible: Boolean = false,
    val loading: Boolean = false,
    val scraping: Boolean = false,
    val message: String = "",
    val preview: com.olbyine.music.data.BatchTagPreview? = null,
    val report: com.olbyine.music.data.BatchTagReport? = null,
    val commonAlbum: String = "",
    val commonArtist: String = "",
    val commonYear: String = "",
    val commonGenre: String = "",
    val canUndo: Boolean = false,
    val undoReport: com.olbyine.music.data.BatchTagReport? = null,
    val failedScrape: List<String> = emptyList(),
)

/** 下载过的歌又要下载时，等用户决定跳过还是重新下载 */
data class DuplicateDownloadPrompt(
    val songs: List<com.olbyine.music.data.NeteaseSong>,
    val level: String,
)

data class CollectionResumePoint(
    val songId: Long,
    val title: String,
    val positionMs: Long,
    val at: Long,
)

data class TrackSortKeys(val title: String, val artist: String, val album: String) {
    fun forMode(mode: LibrarySortMode): String = when (mode) {
        LibrarySortMode.ARTIST -> artist
        LibrarySortMode.ALBUM -> album
        else -> title
    }
}

object SortKeys {
    private val memo = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val transliterator by lazy { android.icu.text.Transliterator.getInstance("Any-Latin; Latin-ASCII") }

    fun of(value: String): String = memo[value] ?: synchronized(this) {
        memo.getOrPut(value) { transliterator.transliterate(value.trim()).lowercase(java.util.Locale.ROOT) }
    }

    fun cachedOrPlain(value: String): String = memo[value] ?: value.trim().lowercase(java.util.Locale.ROOT)

    fun letter(key: String): String = key.firstOrNull()?.uppercaseChar()?.takeIf { it in 'A'..'Z' }?.toString() ?: "#"
}

sealed interface BestLinkUiState {
    data object Idle : BestLinkUiState
    data class Searching(
        val title: String,
        val progress: String,
        val startedAt: Long = System.currentTimeMillis(),
        val preview: List<String> = emptyList(),
    ) : BestLinkUiState
    data class Found(val result: com.olbyine.music.data.BestLinkSearchResult, val notice: String? = null) : BestLinkUiState
    data class ConfirmWake(val result: com.olbyine.music.data.BestLinkSearchResult, val appLabel: String) : BestLinkUiState
    data class LocalFile(val title: String, val artist: String, val path: String) : BestLinkUiState
    data class Failed(val title: String, val message: String) : BestLinkUiState
}

data class ToolPickerUiState(val title: String, val message: String)

data class LinkLookupContext(
    val kind: com.olbyine.music.data.LinkRequestKind,
    val song: com.olbyine.music.data.NeteaseSong? = null,
    val task: com.olbyine.music.data.LxDownloadTask? = null,
    val track: Track? = null,
)

private data class PendingToolResume(
    val result: com.olbyine.music.data.BestLinkSearchResult? = null,
    val context: LinkLookupContext? = null,
    val accelerated: Boolean = false,
)

private data class PendingDirectDownload(
    val key: Long,
    val result: com.olbyine.music.data.BestLinkSearchResult,
    val context: LinkLookupContext,
)

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as OlbyineApplication
    val listenTogether: com.olbyine.music.data.ListenTogetherController get() = app.listenTogether
    private val library = app.musicLibrary
    val lastScanSummary: StateFlow<String?> get() = library.lastScanSummary
    private val playback = app.playback
    private val settingsRepository = app.settings
    val userSettings: StateFlow<UserSettings> = settingsRepository.settings
    private val onlineLyricsRepository = app.onlineLyrics
    private val artworkPaletteRepository = ArtworkPaletteRepository(application.applicationContext)
    private val savedPlayback = application.getSharedPreferences("native_playback", Application.MODE_PRIVATE)
    private val libraryPreferences = application.getSharedPreferences("native_library_view", Application.MODE_PRIVATE)

    private val _trackReveal = MutableStateFlow<LibraryReveal?>(null)
    val trackReveal: StateFlow<LibraryReveal?> = _trackReveal
    private val _playOrigin = MutableStateFlow<PlayOrigin?>(null)
    val playOrigin: StateFlow<PlayOrigin?> = _playOrigin
    private val _downloadRecords = MutableStateFlow(app.downloadRecords.all())
    val downloadRecords: StateFlow<List<com.olbyine.music.data.DownloadRecord>> = _downloadRecords
    private val _neteaseDownloads = MutableStateFlow<Map<Long, NeteaseDownloadState>>(emptyMap())
    val neteaseDownloads: StateFlow<Map<Long, NeteaseDownloadState>> = _neteaseDownloads
    private val _duplicateDownloads = MutableStateFlow<List<DuplicateDownloadPrompt>>(emptyList())
    val duplicateDownloads: StateFlow<List<DuplicateDownloadPrompt>> = _duplicateDownloads
    private val _bestLinkState = MutableStateFlow<BestLinkUiState>(BestLinkUiState.Idle)
    val bestLinkState: StateFlow<BestLinkUiState> = _bestLinkState
    private val _externalTagNotice = MutableStateFlow("")
    val externalTagNotice: StateFlow<String> = _externalTagNotice
    private var externalTagScanJob: Job? = null
    private var externalTagPollJob: Job? = null
    private val _toolPicker = MutableStateFlow<ToolPickerUiState?>(null)
    val toolPicker: StateFlow<ToolPickerUiState?> = _toolPicker
    private var bestLinkJob: Job? = null
    @Volatile private var bestLinkGeneration = 0L
    private var currentLinkResult: com.olbyine.music.data.BestLinkSearchResult? = null
    private val downloadStartMs = java.util.concurrent.ConcurrentHashMap<Long, Long>()
    private val _batchTag = MutableStateFlow(BatchTagUiState())
    val batchTag: StateFlow<BatchTagUiState> = _batchTag
    private var batchTagItems: List<com.olbyine.music.data.BatchTagItem> = emptyList()
    private var batchTagMatches: Map<String, com.olbyine.music.data.AudioFileTagValues> = emptyMap()
    private var batchTagUndo: List<com.olbyine.music.data.BatchUndoSnapshot> = emptyList()
    private var currentLinkContext: LinkLookupContext? = null
    private var pendingToolResume: PendingToolResume? = null
    private var pendingDirectDownload: PendingDirectDownload? = null
    /** 统一下载管线：记录每首歌最近一次最佳直链结果，供暂停/继续直接复用，不再回落到旧的网易云直下逻辑。 */
    private val directLinkResults = java.util.concurrent.ConcurrentHashMap<Long, Pair<com.olbyine.music.data.BestLinkSearchResult, LinkLookupContext>>()
    /** 网易云多选批量：逐首走同一个 handleLinkRequest 管线，上一首完成/失败/取消后再进入下一首。 */
    private val unifiedNeteaseQueue = ArrayDeque<com.olbyine.music.data.NeteaseSong>()
    private var unifiedNeteaseBatchActive = false
    private var unifiedNeteaseCurrentKey: Long? = null
    private val _netease = MutableStateFlow(NeteaseUiState(account = app.netease.account.value))
    val neteaseState: StateFlow<NeteaseUiState> = _netease
    private val _kuwo = MutableStateFlow(KuwoUiState())
    val kuwoState: StateFlow<KuwoUiState> = _kuwo
    private var kuwoJob: Job? = null
    private val _backupState = MutableStateFlow(BackupUiState())
    val backupState: StateFlow<BackupUiState> = _backupState
    private val _appUpdate = MutableStateFlow<com.olbyine.music.data.AppUpdate?>(null)
    val appUpdate: StateFlow<com.olbyine.music.data.AppUpdate?> = _appUpdate
    private val _updateChecking = MutableStateFlow(false)
    val updateChecking: StateFlow<Boolean> = _updateChecking
    private val _onlineReveal = MutableStateFlow<OnlineReveal?>(null)
    val onlineReveal: StateFlow<OnlineReveal?> = _onlineReveal
    private val _collectionResume = MutableStateFlow<Map<String, CollectionResumePoint>>(emptyMap())
    val collectionResume: StateFlow<Map<String, CollectionResumePoint>> = _collectionResume
    private val _activeCollection = MutableStateFlow<String?>(null)
    val activeCollection: StateFlow<String?> = _activeCollection
    private var activeQueueIds: Set<String> = emptySet()
    private var activeSongByTrack: Map<String, Long> = emptyMap()
    private var activeCollectionAt = 0L
    private var resumeWriteAt = 0L

    private val startupTarget: StartTarget = settingsRepository.settings.value.let {
        StartPageCatalog.resolve(it.startCategory, it.startTab)
    }
    private val startupConsumption = StartupConsumption(startupTarget)

    /** 仅进程内第一次冷启动消费一次；Activity 重建 / 后台恢复不会再次拿走启动目标。 */
    fun consumeStartupTarget(): StartTarget? = startupConsumption.consume()

    fun hasEnabledLxSource(): Boolean = runCatching { app.lxScripts.enabled().isNotEmpty() }.getOrDefault(false)

    private val destination = MutableStateFlow(startDestination())
    private var returnDestination = startDestination()

    private fun startDestination(): AppDestination =
        if (startupTarget.category == StartPageCatalog.LIBRARY) AppDestination.LIBRARY else AppDestination.ONLINE
    private val filter = MutableStateFlow(LibraryFilter.ALL)
    private val search = MutableStateFlow("")
    private val viewMode = MutableStateFlow(enumPreference(KEY_VIEW_MODE, LibraryViewMode.LIST))
    private val sortMode = MutableStateFlow(enumPreference(KEY_SORT_MODE, LibrarySortMode.TITLE))
    private val sortDescending = MutableStateFlow(libraryPreferences.getBoolean(KEY_SORT_DESC, false))
    private val customOrder = MutableStateFlow(libraryPreferences.getBoolean(KEY_SORT_CUSTOM, false))
    // 曲库可能有几千首，顺序单独存成文件，不塞进偏好设置
    private val customOrderFile get() = java.io.File(app.filesDir, "library_custom_order.txt")
    private val customTrackOrder = MutableStateFlow(
        runCatching { customOrderFile.takeIf { it.exists() }?.readLines()?.filter(String::isNotBlank) }.getOrNull().orEmpty(),
    )
    private val folderId = MutableStateFlow<String?>(null)
    private val playlistId = MutableStateFlow<String?>(null)
    private val lyricsVisible = MutableStateFlow(false)
    private val importing = MutableStateFlow(false)
    private val onlineLyrics = MutableStateFlow(OnlineLyricsUiState())
    private val artworkColors = MutableStateFlow(ArtworkPaletteRepository.DefaultColors)
    private val message = MutableStateFlow<String?>(null)
    private val _externalLyrics = MutableStateFlow(ExternalLyricsUiState())
    val externalLyrics: StateFlow<ExternalLyricsUiState> = _externalLyrics
    private val automaticAttempts = mutableSetOf<String>()
    private val lyricsRepair = mutableSetOf<String>()
    private val automaticLyricsQueue = Channel<String>(Channel.BUFFERED)
    private var manualLyricsJob: Job? = null
    private var manualDownloadJob: Job? = null
    private var manualLyricsRequest = 0L
    private var fontImportJob: Job? = null
    private val onlineTracks = MutableStateFlow<Map<String, Track>>(emptyMap())

    private val _lxFavorites = MutableStateFlow(runCatching { app.lxPlaylists.favoriteIds() }.getOrDefault(emptySet()))

    val lxFavorites: StateFlow<Set<Long>> = _lxFavorites
    val lxPlaylists: com.olbyine.music.data.LxPlaylistStore get() = app.lxPlaylists

    /** 启用了洛雪自定义源且它没声明不支持网易云（wy）：网易云无版权/未开在线播放的歌可以交给洛雪取地址。 */
    fun lxCanPlayNetease(): Boolean = runCatching {
        app.lxScripts.enabled().any { script -> !script.initialized || script.sources.isEmpty() || script.sources.any { it.key == "wy" } }
    }.getOrDefault(false)

    private fun com.olbyine.music.data.NeteaseSong.lxTrack(): Track = toTrack().copy(uri = "ncm://song/$id?lx=1")

    private val indexedTracks = combine(library.tracks, library.loaded, library.streamedTracks, onlineTracks) { tracks, loaded, streamed, online ->
        val all = tracks + streamed
        IndexedTracks(
            tracks = tracks,
            streamed = streamed,
            byId = online + all.associateBy(Track::id),
            keys = all.associate { track ->
                track.id to TrackSortKeys(SortKeys.of(track.title), SortKeys.of(track.artist), SortKeys.of(track.album))
            },
            loaded = loaded,
        )
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), IndexedTracks(emptyList(), emptyList(), emptyMap(), emptyMap(), false))

    private val visibleTracks = combine(
        library.tracks,
        library.playlists,
        combine(filter, search) { selectedFilter, query -> selectedFilter to query.trim() },
        combine(sortMode, folderId, playlistId, sortDescending) { sort, folder, playlist, desc ->
            SortSelection(sort, folder, playlist, desc)
        },
        combine(customOrder, customTrackOrder) { custom, order -> if (custom) order else null },
    ) { tracks, playlists, query, selection, custom ->
        val (selectedFilter, normalizedQuery) = query
        val (sort, folder, playlist, desc) = selection
        val chosen = playlists.firstOrNull { it.id == playlist }
        val positions = chosen?.trackIds?.withIndex()?.associate { it.value to it.index }.orEmpty()
        tracks.filter { track ->
            (selectedFilter != LibraryFilter.FAVORITES || track.favorite) &&
                (folder == null || track.folderId == folder) &&
                (chosen == null || track.id in positions) &&
                (normalizedQuery.isEmpty() || listOf(track.title, track.artist, track.album)
                    .any { it.contains(normalizedQuery, ignoreCase = true) })
        }.let { filtered ->
            if (chosen != null) filtered.sortedBy { positions[it.id] ?: Int.MAX_VALUE }
            else if (custom != null && folder == null) customSorted(filtered, custom)
            else sortTracks(filtered, sort, desc)
        }
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    val albums: StateFlow<List<com.olbyine.music.data.Album>> = library.tracks
        .map { tracks -> buildAlbums(tracks) }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    val importProgress: StateFlow<com.olbyine.music.data.ImportProgress?> = library.importProgress

    val uiState: StateFlow<MainUiState> = combine(
        combine(indexedTracks, library.playlists, playback.state, playback.usbBitPerfectState, settingsRepository.settings) { tracks, playlists, player, usb, settings ->
            LibraryCore(tracks.tracks, tracks.streamed, tracks.byId, tracks.keys, tracks.loaded, playlists, player, usb, settings)
        },
        combine(destination, filter, search) { destination, filter, search ->
            Triple(destination, filter, search)
        },
        combine(viewMode, sortMode, folderId, playlistId, sortDescending) { view, sort, folder, playlist, desc ->
            LibrarySelection(view, sort, folder, playlist, desc)
        }.combine(customOrder) { selection, custom -> selection.copy(custom = custom) },
        combine(lyricsVisible, importing, onlineLyrics, message, artworkColors) { lyrics, importing, online, message, colors ->
            TransientState(lyrics, importing, online, message, colors)
        },
        visibleTracks,
    ) { core, navigation, selection, transient, visible ->
        val tracks = core.tracks
        val player = core.player
        val settings = core.settings
        val (currentDestination, currentFilter, query) = navigation
        val tracksById = core.tracksById
        MainUiState(
            tracks = tracks,
            streamedTracks = core.streamed,
            visibleTracks = visible,
            playlists = core.playlists,
            currentTrack = player.currentMediaId?.let { id ->
                val track = tracksById[id] ?: playerTrack(id, player)
                if (id.startsWith("ncm:") && !player.currentUri.isNullOrBlank()) track?.copy(uri = player.currentUri) else track
            },
            // 曲库里查不到的歌用播放器记的元数据补上，保证队列和播放器下标一一对应（拖动、移除、插播都按下标走）
            queue = player.queueIds.mapIndexed { i, id -> tracksById[id] ?: queueTrack(id, player.queueMeta.getOrNull(i)) },
            playback = player,
            usbBitPerfectState = core.usb,
            settings = settings,
            artworkColors = transient.artworkColors,
            destination = currentDestination,
            libraryFilter = currentFilter,
            libraryViewMode = selection.view,
            librarySortMode = selection.sort,
            librarySortDescending = selection.desc,
            libraryCustomOrder = selection.custom,
            libraryFolderId = selection.folder,
            activePlaylistId = selection.playlist,
            search = query,
            lyricsVisible = transient.lyricsVisible,
            importing = transient.importing,
            onlineLyrics = transient.onlineLyrics,
            message = transient.message,
            trackKeys = core.keys,
            libraryLoaded = core.loaded,
        )
    }.flowOn(Dispatchers.Default)
        .combine(_lxFavorites) { snapshot, favorites ->
            if (snapshot.lxFavorites == favorites) snapshot else snapshot.copy(lxFavorites = favorites)
        }
        .stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5_000L),
            MainUiState(
                settings = settingsRepository.settings.value,
                destination = destination.value,
                libraryViewMode = viewMode.value,
                librarySortMode = sortMode.value,
                librarySortDescending = sortDescending.value,
            ),
        )

    val parsedLyrics: StateFlow<LyricsDocument> = app.lyricsHub.document

    init {
        _collectionResume.value = readResumePoints()
        viewModelScope.launch { app.neteaseDownloader.clearPending() }
        readActiveCollection()
        if (settingsRepository.settings.value.autoUpdateCheck) checkForUpdates()
        restorePlaybackQueue()
        persistPlaybackPosition()
        processAutomaticLyricsQueue()
        observeArtworkColors()
        viewModelScope.launch {
            playback.state.map { it.currentMediaId }.distinctUntilChanged().collect { mediaId ->
                app.lyricsHub.setCurrent(mediaId)
                val trackId = mediaId ?: return@collect
                val track = library.tracks.value.firstOrNull { it.id == trackId } ?: return@collect
                val repair = track.jsonOnlyLyrics()
                if (!repair && !settingsRepository.settings.value.automaticLyricsEnabled) return@collect
                if ((repair || needsAutomaticLyrics(track)) && automaticAttempts.add(track.id)) {
                    if (repair) lyricsRepair.add(track.id)
                    automaticLyricsQueue.send(track.id)
                }
            }
        }
        viewModelScope.launch {
            library.loaded.first { it }
            val broken = library.tracks.value.filter { track -> track.jsonOnlyLyrics() }
            broken.forEach { track ->
                if (automaticAttempts.add(track.id)) {
                    lyricsRepair.add(track.id)
                    automaticLyricsQueue.send(track.id)
                }
            }
        }
        viewModelScope.launch {
            playback.state.collect { state ->
                val key = _activeCollection.value ?: return@collect
                val ids = activeQueueIds
                if (ids.isNotEmpty() && state.queueIds.isNotEmpty() && ids.none { it in state.queueIds } &&
                    System.currentTimeMillis() - activeCollectionAt > 2_500L
                ) {
                    _activeCollection.value = null
                    activeQueueIds = emptySet()
                    activeSongByTrack = emptyMap()
                    persistActiveCollection()
                    return@collect
                }
                val mediaId = state.currentMediaId ?: return@collect
                val songId = activeSongByTrack[mediaId] ?: return@collect
                val previous = _collectionResume.value[key]
                val changed = previous?.songId != songId
                val now = System.currentTimeMillis()
                if (!changed && now - resumeWriteAt < 3_000L) return@collect
                resumeWriteAt = now
                _collectionResume.value = _collectionResume.value + (key to CollectionResumePoint(
                    songId = songId,
                    title = state.currentTitle ?: previous?.title.orEmpty(),
                    positionMs = state.positionMs.coerceAtLeast(0L),
                    at = now,
                ))
                persistResumePoints()
            }
        }
    }

    fun navigateTo(value: AppDestination) {
        if (value == AppDestination.NOW_PLAYING && destination.value != AppDestination.NOW_PLAYING) {
            returnDestination = destination.value
        } else if (value != AppDestination.NOW_PLAYING) {
            returnDestination = value
        }
        destination.value = value
        if (value != AppDestination.NOW_PLAYING) lyricsVisible.value = false
    }

    fun collapseNowPlaying() {
        val target = returnDestination.takeIf { it != AppDestination.NOW_PLAYING } ?: AppDestination.LIBRARY
        destination.value = target
        lyricsVisible.value = false
    }

    fun setSearch(value: String) {
        search.value = value
    }

    fun setLibraryFilter(value: LibraryFilter) {
        filter.value = value
    }

    fun setLibraryViewMode(value: LibraryViewMode) {
        viewMode.value = value
        libraryPreferences.edit().putString(KEY_VIEW_MODE, value.name).apply()
    }

    /** 自定义顺序：没排过的歌（新导入的）按导入时间接在最后。 */
    private fun customSorted(tracks: List<Track>, order: List<String>): List<Track> {
        val position = HashMap<String, Int>(order.size * 2)
        order.forEachIndexed { index, id -> position.putIfAbsent(id, index) }
        return tracks.sortedWith(compareBy<Track> { position[it.id] ?: Int.MAX_VALUE }.thenBy { it.addedAt }.thenBy { it.id })
    }

    fun setLibraryCustomOrder() {
        if (customOrder.value) return
        // 第一次切到自定义顺序时，以当前看到的排序作为起点
        if (customTrackOrder.value.isEmpty()) {
            saveCustomTrackOrder(sortTracks(library.tracks.value, sortMode.value, sortDescending.value).map(Track::id))
        }
        customOrder.value = true
        libraryPreferences.edit().putBoolean(KEY_SORT_CUSTOM, true).apply()
    }

    /**
     * 拖动后保存。moved 可能只是收藏或搜索结果里的那几首：只在它们原来占的位置之间重排，其他歌曲不动。
     */
    fun reorderLibraryTracks(moved: List<String>) {
        val full = customSorted(library.tracks.value, customTrackOrder.value).map(Track::id)
        val subset = moved.toHashSet()
        val next = moved.iterator()
        val merged = full.map { id -> if (id in subset && next.hasNext()) next.next() else id }
        saveCustomTrackOrder(merged)
    }

    private fun saveCustomTrackOrder(ids: List<String>) {
        customTrackOrder.value = ids
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val tmp = java.io.File(app.filesDir, "library_custom_order.txt.tmp")
                tmp.writeText(ids.joinToString("\n"))
                tmp.renameTo(customOrderFile)
            }
        }
    }

    fun setLibrarySortMode(value: LibrarySortMode) {
        if (customOrder.value) {
            customOrder.value = false
            libraryPreferences.edit().putBoolean(KEY_SORT_CUSTOM, false).apply()
            if (sortMode.value == value) return
        }
        if (sortMode.value == value) {
            setLibrarySortDescending(!sortDescending.value)
            return
        }
        sortMode.value = value
        libraryPreferences.edit().putString(KEY_SORT_MODE, value.name).apply()
        setLibrarySortDescending(value.defaultDescending)
    }

    fun setLibrarySortDescending(value: Boolean) {
        sortDescending.value = value
        libraryPreferences.edit().putBoolean(KEY_SORT_DESC, value).apply()
    }

    fun setPlayOrigin(origin: PlayOrigin?) {
        _playOrigin.value = origin
        persistPlayOrigin(origin)
    }

    private fun persistPlayOrigin(origin: PlayOrigin?) {
        val editor = savedPlayback.edit()
        if (origin == null) {
            editor.remove(KEY_ORIGIN_KIND).remove(KEY_ORIGIN_ID).remove(KEY_ORIGIN_TITLE).remove(KEY_ORIGIN_COVER).apply()
            return
        }
        editor.putString(KEY_ORIGIN_KIND, origin.kind)
            .putString(KEY_ORIGIN_ID, origin.id)
            .putString(KEY_ORIGIN_TITLE, origin.title)
            .putString(KEY_ORIGIN_COVER, origin.cover)
            .apply()
    }

    private fun readPersistedOrigin(): PlayOrigin? {
        val kind = savedPlayback.getString(KEY_ORIGIN_KIND, null)?.takeIf(String::isNotBlank) ?: return null
        val id = savedPlayback.getString(KEY_ORIGIN_ID, null).orEmpty()
        return PlayOrigin(
            kind = kind,
            id = id,
            title = savedPlayback.getString(KEY_ORIGIN_TITLE, null).orEmpty(),
            cover = savedPlayback.getString(KEY_ORIGIN_COVER, null),
        )
    }

    fun revealInLibrary(track: Track) {
        val origin = _playOrigin.value
        if (!track.isOnline) {
            val kind = origin?.kind?.takeIf { it == "folder" || it == "playlist" || it == "album" }
            val id = origin?.id.orEmpty()
            _trackReveal.value = LibraryReveal(track.id, kind ?: "folder", if (kind == null) "" else id)
            navigateTo(AppDestination.LIBRARY)
            return
        }
        when {
            track.id.startsWith("ncm:") -> {
                val songId = track.id.removePrefix("ncm:").toLongOrNull() ?: return
                _onlineReveal.value = OnlineReveal(provider = "netease", trackId = track.id, songId = songId, title = track.title)
                val originKind = origin?.kind
                val originId = origin?.id?.toLongOrNull()
                if ((originKind == "ncm:PLAYLIST" || originKind == "ncm:ALBUM" || originKind == "ncm:CHART" || originKind == "ncm:DAILY") && originId != null) {
                    openNeteasePlaylist(
                        com.olbyine.music.data.NeteasePlaylistSummary(
                            originId,
                            origin?.title.orEmpty(),
                            origin?.cover,
                            0,
                            "",
                            liked = false,
                            own = false,
                            kind = runCatching { com.olbyine.music.data.NeteaseCollectionKind.valueOf(originKind.removePrefix("ncm:")) }
                                .getOrDefault(com.olbyine.music.data.NeteaseCollectionKind.PLAYLIST),
                        ),
                    )
                    return
                }
                viewModelScope.launch {
                    val albumId = runCatching { netease.song(songId)?.albumId?.takeIf { it > 0 } }.getOrNull()
                    if (albumId == null) {
                        _onlineReveal.value = null
                        message.value = "这首歌没有可打开的专辑页"
                    }
                    if (albumId != null) {
                        openNeteasePlaylist(
                            com.olbyine.music.data.NeteasePlaylistSummary(
                                albumId,
                                "专辑",
                                null,
                                0,
                                "",
                                liked = false,
                                own = false,
                                kind = com.olbyine.music.data.NeteaseCollectionKind.ALBUM,
                            ),
                        )
                    }
                }
            }
            track.id.startsWith("kw:") -> {
                _onlineReveal.value = OnlineReveal(
                    provider = "kuwo",
                    trackId = track.id,
                    title = track.title,
                    artist = track.artist,
                )
                when (origin?.kind) {
                    "kw:BOARD" -> openKuwoBoard(origin.id)
                    "kw:PLAYLIST" -> origin.id.toLongOrNull()?.let { openKuwoPlaylist(it) }
                    "kw:LX" -> openLxPlaylist(origin.id)
                    else -> Unit
                }
            }
            track.id.startsWith("sc:") -> {
                val scId = track.id.removePrefix("sc:").toLongOrNull() ?: return
                _onlineReveal.value = OnlineReveal(
                    provider = "soundcloud",
                    trackId = track.id,
                    scTrackId = scId,
                    title = track.title,
                    scPlaylist = origin?.scPlaylist ?: origin?.scStubPlaylist(),
                )
            }
            else -> _onlineReveal.value = OnlineReveal(
                provider = "navidrome",
                trackId = track.id,
                title = track.title,
                artist = track.artist,
                ndAlbum = origin?.ndAlbum ?: origin?.ndStubAlbum(),
                ndPlaylist = origin?.ndPlaylist ?: origin?.ndStubPlaylist(),
            )
        }
    }

    fun clearOnlineReveal() {
        _onlineReveal.value = null
    }

    fun clearTrackReveal() {
        _trackReveal.value = null
    }

    fun setLibraryFolderId(value: String?) {
        folderId.value = value
        if (value != null) playlistId.value = null
    }

    fun setActivePlaylistId(value: String?) {
        playlistId.value = value
        if (value != null) folderId.value = null
    }

    fun createPlaylist(name: String) = libraryAction {
        playlistId.value = library.createPlaylist(name).id
        folderId.value = null
    }

    fun renamePlaylist(id: String, name: String) = libraryAction { library.renamePlaylist(id, name) }

    fun deletePlaylist(id: String) = libraryAction {
        library.deletePlaylist(id)
        if (playlistId.value == id) playlistId.value = null
    }

    fun addToPlaylist(id: String, trackId: String) = libraryAction {
        library.addToPlaylist(id, trackId)
    }

    fun removeFromPlaylist(id: String, trackId: String) = libraryAction {
        library.removeFromPlaylist(id, trackId)
    }

    fun reorderPlaylistTracks(id: String, orderedTrackIds: List<String>) = libraryAction {
        library.reorderPlaylistTracks(id, orderedTrackIds)
    }

    private val _streamedPicker = MutableStateFlow(StreamedPlaylistUiState())
    val streamedPicker: StateFlow<StreamedPlaylistUiState> = _streamedPicker
    private var streamedPickerJob: Job? = null

    fun openStreamedPlaylistPicker(playlistId: String) {
        _streamedPicker.value = StreamedPlaylistUiState(open = true, target = playlistId)
        loadStreamedPlaylists(StreamedSource.NETEASE)
    }

    fun dismissStreamedPlaylistPicker() {
        streamedPickerJob?.cancel()
        streamedPickerJob = null
        _streamedPicker.value = StreamedPlaylistUiState()
    }

    fun selectStreamedSource(source: StreamedSource) {
        if (_streamedPicker.value.source == source && _streamedPicker.value.items.isNotEmpty()) return
        loadStreamedPlaylists(source)
    }

    private fun loadStreamedPlaylists(source: StreamedSource) {
        streamedPickerJob?.cancel()
        _streamedPicker.value = _streamedPicker.value.copy(source = source, loading = true, items = emptyList(), message = null)
        streamedPickerJob = viewModelScope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    when (source) {
                        StreamedSource.NETEASE -> app.netease.playlists().map { playlist ->
                            StreamedPlaylistItem(
                                key = "ncm:${playlist.id}",
                                name = playlist.name,
                                count = playlist.trackCount,
                                cover = playlist.coverUrl,
                                source = source,
                            )
                        }
                        StreamedSource.LX -> app.lxPlaylists.all().map { playlist ->
                            StreamedPlaylistItem(
                                key = "lx:${playlist.id}",
                                name = playlist.name.ifBlank { "未命名歌单" },
                                count = playlist.songs.size,
                                cover = playlist.songs.firstOrNull()?.coverUrl,
                                source = source,
                            )
                        }
                        StreamedSource.SOUNDCLOUD -> app.soundCloud.myPlaylists().map { playlist ->
                            StreamedPlaylistItem(
                                key = "sc:${playlist.id}",
                                name = playlist.title,
                                count = playlist.trackCount,
                                cover = playlist.artworkUrl,
                                source = source,
                            )
                        }
                    }
                }
            }
            _streamedPicker.value = result.fold(
                onSuccess = { items ->
                    _streamedPicker.value.copy(
                        loading = false,
                        items = items,
                        message = if (items.isEmpty()) "${source.label}没有可用的歌单" else null,
                    )
                },
                onFailure = { error ->
                    if (error is CancellationException) throw error
                    _streamedPicker.value.copy(
                        loading = false,
                        items = emptyList(),
                        message = error.message?.takeIf { it.isNotBlank() && !it.startsWith("HTTP") } ?: "读取${source.label}歌单失败",
                    )
                },
            )
        }
    }

    fun importStreamedPlaylist(item: StreamedPlaylistItem) {
        val target = _streamedPicker.value.target ?: return
        if (_streamedPicker.value.importing != null) return
        _streamedPicker.value = _streamedPicker.value.copy(importing = item.key, message = null)
        viewModelScope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val tracks = when (item.source) {
                        StreamedSource.NETEASE -> app.netease.playlistSongs(item.key.removePrefix("ncm:").toLong())
                            .map { it.toTrack() }
                        StreamedSource.LX -> app.lxPlaylists.find(item.key.removePrefix("lx:"))
                            ?.songs?.filter { it.isMatched }?.map { it.toTrack() }.orEmpty()
                        StreamedSource.SOUNDCLOUD -> {
                            val id = item.key.removePrefix("sc:").toLong()
                            app.soundCloud.playlist(
                                com.olbyine.music.data.ScPlaylist(
                                    id = id,
                                    title = item.name,
                                    user = com.olbyine.music.data.ScUser(0, "", null),
                                    artworkUrl = item.cover,
                                    trackCount = item.count,
                                    album = false,
                                ),
                            ).tracks.map { it.toTrack() }
                        }
                    }
                    library.addStreamedToPlaylist(target, tracks)
                }
            }
            _streamedPicker.value = result.fold(
                onSuccess = { added ->
                    _streamedPicker.value.copy(
                        importing = null,
                        message = if (added > 0) "已加入 $added 首到「${library.playlists.value.firstOrNull { it.id == target }?.name ?: "歌单"}」" else "这些歌曲已经在歌单里了",
                    )
                },
                onFailure = { error ->
                    if (error is CancellationException) throw error
                    _streamedPicker.value.copy(
                        importing = null,
                        message = error.message?.takeIf { it.isNotBlank() && !it.startsWith("HTTP") } ?: "加入歌单失败",
                    )
                },
            )
        }
    }

    fun reorderPlaylists(orderedIds: List<String>) = libraryAction {
        library.reorderPlaylists(orderedIds)
    }

    fun addStreamedTrackToLibraryPlaylist(playlistId: String, track: Track) {
        viewModelScope.launch {
            runCatching { library.addStreamedToPlaylist(playlistId, listOf(track)) }
                .onSuccess { message.value = "已加入音乐库歌单" }
                .onFailure { message.value = "加入歌单失败：${it.message ?: "未知错误"}" }
        }
    }

    fun createLibraryPlaylistWithStreamedTrack(name: String, track: Track) {
        viewModelScope.launch {
            runCatching {
                val playlist = library.createPlaylist(name)
                library.addStreamedToPlaylist(playlist.id, listOf(track))
            }.onSuccess { message.value = "已新建歌单「$name」" }
                .onFailure { message.value = "新建歌单失败：${it.message ?: "未知错误"}" }
        }
    }

    private fun libraryAction(action: suspend () -> Unit) {
        viewModelScope.launch {
            try { action() }
            catch (error: Throwable) {
                if (error is CancellationException) throw error
                message.value = "歌单操作失败：${error.message ?: "请重试"}"
            }
        }
    }

    private inline fun <reified T : Enum<T>> enumPreference(key: String, default: T): T =
        runCatching { enumValueOf<T>(libraryPreferences.getString(key, null) ?: default.name) }
            .getOrDefault(default)

    fun setLyricPreviewEnabled(value: Boolean) = settingsRepository.setLyricPreviewEnabled(value)
    fun setFullScreenCover(value: Boolean) = settingsRepository.setFullScreenCover(value)
    fun setFullCoverTopFade(value: Float) = settingsRepository.setFullCoverTopFade(value)
    fun setFullCoverBottomFade(value: Float) = settingsRepository.setFullCoverBottomFade(value)

    fun setLyricFontWeight(value: Int) = settingsRepository.setLyricFontWeight(value)

    fun setLiquidGlassEnabled(value: Boolean) = settingsRepository.setLiquidGlassEnabled(value)

    fun setDynamicAccentEnabled(value: Boolean) = settingsRepository.setDynamicAccentEnabled(value)

    fun setUsbBitPerfectEnabled(value: Boolean) = settingsRepository.setUsbBitPerfectEnabled(value)

    fun setPlayerGlassButtons(value: Boolean) = settingsRepository.setPlayerGlassButtons(value)

    fun setGlassPopups(value: Boolean) = settingsRepository.setGlassPopups(value)

    fun setGlassTuning(highlight: Float, blur: Float, opacity: Float, refraction: Float, gyro: Boolean) =
        settingsRepository.setGlassTuning(highlight, blur, opacity, refraction, gyro)

    fun setGlassBlur(value: Float) {
        val current = settingsRepository.settings.value
        settingsRepository.setGlassTuning(current.glassHighlight, value, current.glassOpacity, current.glassRefraction, current.glassGyro)
    }

    fun setCustomBackgroundBlur(value: Float) = settingsRepository.setCustomBackgroundBlur(value)

    fun setCustomBackgroundDim(value: Float) = settingsRepository.setCustomBackgroundDim(value)
    fun setAnimeTheme(value: String) = settingsRepository.setAnimeTheme(value)
    fun setExpressiveBeta(value: Boolean) = settingsRepository.setExpressiveBeta(value)
    fun setPlayerDesign(id: String) = settingsRepository.setPlayerDesign(id)
    fun setThemeDesign(id: String, accent: Long) = settingsRepository.setThemeDesign(id, accent)

    fun setCustomBackgroundOnPlayer(value: Boolean) = settingsRepository.setCustomBackgroundOnPlayer(value)

    fun importCustomBackground(uri: Uri) {
        viewModelScope.launch {
            try {
                val file = withContext(Dispatchers.IO) { copyBackground(uri) }
                val previous = settingsRepository.settings.value.customBackgroundPath
                settingsRepository.setCustomBackground(file.absolutePath)
                if (previous != null && previous != file.absolutePath) {
                    withContext(Dispatchers.IO) { privateBackground(previous)?.delete() }
                }
                message.value = "已设置自定义背景"
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                message.value = "背景导入失败：图片无效或无法读取"
            }
        }
    }

    fun clearCustomBackground() {
        val previous = settingsRepository.settings.value.customBackgroundPath ?: return
        settingsRepository.setCustomBackground(null)
        viewModelScope.launch(Dispatchers.IO) { privateBackground(previous)?.delete() }
    }

    private fun privateBackground(path: String): File? {
        val directory = File(getApplication<Application>().filesDir, "backgrounds").canonicalFile
        return File(path).canonicalFile.takeIf { it.parentFile == directory }
    }

    private fun copyBackground(uri: Uri): File {
        val resolver = getApplication<Application>().contentResolver
        val source = android.graphics.ImageDecoder.createSource(resolver, uri)
        val bitmap = android.graphics.ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val longest = maxOf(info.size.width, info.size.height).coerceAtLeast(1)
            val scale = (2160f / longest).coerceAtMost(1f)
            decoder.setTargetSize((info.size.width * scale).toInt().coerceAtLeast(1), (info.size.height * scale).toInt().coerceAtLeast(1))
            decoder.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
        }
        val directory = File(getApplication<Application>().filesDir, "backgrounds").apply { mkdirs() }
        val file = File(directory, "bg-${System.currentTimeMillis()}.jpg")
        file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, it) }
        bitmap.recycle()
        return file
    }

    fun setPlayMode(shuffle: Boolean, repeatMode: Int) = playback.setPlayMode(shuffle, repeatMode)

    fun setMotionCover(value: Boolean) = settingsRepository.setMotionCover(value)
    fun setMotionBackground(value: Boolean) = settingsRepository.setMotionBackground(value)
    fun setBeatPulse(value: Boolean) = settingsRepository.setBeatPulse(value)

    fun setLyricBlur(value: Boolean) = settingsRepository.setLyricBlur(value)
    fun setLyricPlayedOpacity(value: Float) = settingsRepository.setLyricPlayedOpacity(value)
    fun setLyricWordByWord(value: Boolean) = settingsRepository.setLyricWordByWord(value)
    fun setLyricTranslation(value: Boolean) = settingsRepository.setLyricTranslation(value)
    fun setLyricRomanization(value: Boolean) = settingsRepository.setLyricRomanization(value)
    fun setLyricSubScale(value: Float) = settingsRepository.setLyricSubScale(value)
    fun setFloatingLyrics(value: Boolean) = settingsRepository.setFloatingLyrics(value)
    fun setLockScreenPlayer(value: Boolean) = settingsRepository.setLockScreenPlayer(value)
    fun setAodPlayer(value: Boolean) = settingsRepository.setAodPlayer(value)
    fun setAodOverSystem(value: Boolean) = settingsRepository.setAodOverSystem(value)
    fun setLockScreenStyle(value: String) = settingsRepository.setLockScreenStyle(value)
    fun setResumeAfterOtherApp(value: Boolean) = settingsRepository.setResumeAfterOtherApp(value)
    fun setFloatingLyricsMode(value: String) = settingsRepository.setFloatingLyricsMode(value)
    fun setFloatingLyricsLocked(value: Boolean) = settingsRepository.setFloatingLyricsLocked(value)
    fun setFloatingLyricsColor(value: Int) = settingsRepository.setFloatingLyricsColor(value)
    fun setWidgetStyle(value: Int) = settingsRepository.setWidgetStyle(value)
    fun setWidgetFps(value: Float) = settingsRepository.setWidgetFps(value)
    fun setLyricDoubleTapSeek(value: Boolean) = settingsRepository.setLyricDoubleTapSeek(value)
    fun setLyricMvStyle(value: String) = settingsRepository.setLyricMvStyle(value)
    fun setShowSourceSwitch(value: Boolean) = settingsRepository.setShowSourceSwitch(value)


    fun setBackgroundStyle(value: String) = settingsRepository.setBackgroundStyle(value)
    fun setLayoutMode(value: String) = settingsRepository.setLayoutMode(value)
    fun setAlbumStyle(value: String) = settingsRepository.setAlbumStyle(value)
    fun setAlbumSort(value: String, descending: Boolean) = settingsRepository.setAlbumSort(value, descending)
    fun setAlbumOrder(keys: List<String>) = settingsRepository.setAlbumOrder(keys)
    fun setUiStyle(value: UiStyle) = settingsRepository.setUiStyle(value)

    val usbDriverState: StateFlow<com.olbyine.music.playback.usb.UsbDriverState> =
        com.olbyine.music.playback.usb.UsbAudioDriver.state

    fun setUsbDirectDriver(value: Boolean) = settingsRepository.setUsbDirectDriver(value)
    fun setImportMinDuration(seconds: Int) = settingsRepository.setImportMinDuration(seconds)
    fun setImportSkipDuplicates(value: Boolean) = settingsRepository.setImportSkipDuplicates(value)
    fun setAutoCompleteMetadata(value: Boolean) = settingsRepository.setAutoCompleteMetadata(value)
    fun setHapticArea(area: Int, enabled: Boolean) = settingsRepository.setHapticArea(area, enabled)
    fun setArtworkBackdrop(value: Boolean) = settingsRepository.setArtworkBackdrop(value)
    fun setPlayerFx(bit: Int, enabled: Boolean) = settingsRepository.setPlayerFx(bit, enabled)
    fun setNotificationLyrics(value: Boolean) = settingsRepository.setNotificationLyrics(value)
    fun setBluetoothLyrics(value: Boolean) = settingsRepository.setBluetoothLyrics(value)
    fun setTransitionMode(value: com.olbyine.music.data.TransitionMode) = settingsRepository.setTransitionMode(value)
    fun setCrossfadeSeconds(value: Float) = settingsRepository.setCrossfadeSeconds(value)
    fun setFloatOutput(value: Boolean) = settingsRepository.setFloatOutput(value)
    fun setEqEnabled(value: Boolean) = settingsRepository.setEqEnabled(value)
    fun setEqPreset(value: String) = settingsRepository.setEqPreset(value)
    fun setEqBand(index: Int, gain: Float) = settingsRepository.setEqBand(index, gain)
    fun setEqPreamp(value: Float) = settingsRepository.setEqPreamp(value)
    fun setBalance(value: Float) = settingsRepository.setBalance(value)
    fun setMonoAudio(value: Boolean) = settingsRepository.setMonoAudio(value)
    fun setUsbBitDepth(value: Int) = settingsRepository.setUsbBitDepth(value)
    fun setUsbDither(value: Boolean) = settingsRepository.setUsbDither(value)
    fun setUsbBufferMs(value: Int) = settingsRepository.setUsbBufferMs(value)
    fun setUsbVolumeMode(value: com.olbyine.music.data.UsbVolumeMode) = settingsRepository.setUsbVolumeMode(value)
    fun setUsbMaxVolume(value: Int) = settingsRepository.setUsbMaxVolume(value)
    fun setNeteaseOnline(value: Boolean) = settingsRepository.setNeteaseOnline(value)
    fun setNeteaseQualityWifi(value: String) = settingsRepository.setNeteaseQualityWifi(value)

    fun setNeteaseQualityMobile(value: String) = settingsRepository.setNeteaseQualityMobile(value)

    fun setPlayerFullscreen(value: String) = settingsRepository.setPlayerFullscreen(value)

    fun setKeepScreenOn(value: Boolean) = settingsRepository.setKeepScreenOn(value)

    fun setMultiAppPlayback(value: Boolean) = settingsRepository.setMultiAppPlayback(value)

    fun setPlayerButton(bit: Int, enabled: Boolean) = settingsRepository.setPlayerButton(bit, enabled)

    fun setStartPage(value: String) = settingsRepository.setStartPage(value)

    fun setStartLibrarySection(value: String) = settingsRepository.setStartLibrarySection(value)

    fun setStartStreamingProvider(value: String) = settingsRepository.setStartStreamingProvider(value)

    fun setStartDestination(category: String, tab: String) = settingsRepository.setStartDestination(category, tab)

    fun setNeteaseDownloadQuality(value: String) = settingsRepository.setNeteaseDownloadQuality(value)
    fun setNeteaseDownloadLyrics(value: Boolean) = settingsRepository.setNeteaseDownloadLyrics(value)

    fun setDownloadEmbedLyrics(value: Boolean) = settingsRepository.setDownloadEmbedLyrics(value)

    fun setNeteaseDownloadCover(value: Boolean) = settingsRepository.setNeteaseDownloadCover(value)

    fun setDownloadSkipDuplicates(value: Boolean) = settingsRepository.setDownloadSkipDuplicates(value)

    fun setDownloadAskDuplicates(value: Boolean) = settingsRepository.setDownloadAskDuplicates(value)

    fun setDownloadFileNameModules(value: List<String>) = settingsRepository.setDownloadFileNameModules(value)

    fun setDownloadFileNameSeparator(value: String) = settingsRepository.setDownloadFileNameSeparator(value)

    fun resetDownloadFileNameFormat() = settingsRepository.resetDownloadFileNameFormat()

    fun setDownloadMethod(value: String) = settingsRepository.setDownloadMethod(value)

    fun setAllSourcesSearch(value: Boolean) = settingsRepository.setAllSourcesSearch(value)

    fun setDownloadThreads(value: Int) = settingsRepository.setDownloadThreads(value)

    fun setDownloadConcurrentTasks(value: Int) = settingsRepository.setDownloadConcurrentTasks(value)

    fun setDownloadRoute(value: String) = settingsRepository.setDownloadRoute(value)

    fun setRelayConfig(baseUrl: String, secret: String) = settingsRepository.setRelayConfig(baseUrl, secret)

    fun setExternalDownloader(packageName: String, label: String) = settingsRepository.setExternalDownloader(packageName, label)

    fun clearExternalDownloader() = settingsRepository.clearExternalDownloader()

    fun backupJson(): String = app.backup.exportJson()

    fun summaryOf(json: String): com.olbyine.music.data.BackupSummary? = app.backup.summarize(json)

    fun uploadBackup(server: com.olbyine.music.data.WebDavServer, password: String) {
        if (_backupState.value.busy) return
        _backupState.value = _backupState.value.copy(busy = true, message = null)
        viewModelScope.launch {
            try {
                val url = app.backup.upload(server, password)
                _backupState.value = BackupUiState(
                    busy = false,
                    message = "已备份到 $url",
                    lastBackupAt = System.currentTimeMillis(),
                )
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                _backupState.value = _backupState.value.copy(busy = false, message = error.message ?: "备份失败")
            }
        }
    }

    fun restoreBackup(json: String, reload: () -> Unit) {
        if (_backupState.value.busy) return
        _backupState.value = _backupState.value.copy(busy = true, message = null)
        viewModelScope.launch {
            try {
                val summary = app.backup.restore(json)
                _backupState.value = BackupUiState(
                    busy = false,
                    message = "已恢复 ${summary.entries} 项（${summary.keys.size} 组）",
                    lastRestoreAt = System.currentTimeMillis(),
                )
                reload()
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                _backupState.value = _backupState.value.copy(busy = false, message = error.message ?: "恢复失败")
            }
        }
    }

    fun restoreBackupFromCloud(server: com.olbyine.music.data.WebDavServer, password: String, reload: () -> Unit) {
        if (_backupState.value.busy) return
        _backupState.value = _backupState.value.copy(busy = true, message = null)
        viewModelScope.launch {
            try {
                val json = app.backup.download(server, password)
                val summary = app.backup.restore(json)
                _backupState.value = BackupUiState(
                    busy = false,
                    message = "已从云端恢复 ${summary.entries} 项（${summary.keys.size} 组）",
                    lastRestoreAt = System.currentTimeMillis(),
                )
                reload()
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                _backupState.value = _backupState.value.copy(busy = false, message = error.message ?: "恢复失败")
            }
        }
    }

    fun clearBackupMessage() {
        _backupState.value = _backupState.value.copy(message = null)
    }

    fun reloadSettings() {
        settingsRepository.reload()
    }

    fun deleteDownload(record: com.olbyine.music.data.DownloadRecord, removeFile: Boolean) {
        if (!removeFile) {
            app.downloadRecords.remove(record.songId)
            _downloadRecords.value = app.downloadRecords.all()
            _neteaseDownloads.value = _neteaseDownloads.value - record.songId
            message.value = "已移除「${record.title}」的下载记录"
            return
        }
        viewModelScope.launch {
            val folderGone = withContext(Dispatchers.IO) {
                listOfNotNull(record.audioUri.takeIf(String::isNotBlank), record.lyricsUri, record.coverUri).forEach { uri ->
                    runCatching { app.contentResolver.delete(android.net.Uri.parse(uri), null, null) }
                }
                purgeDownloadFolder(record.folder)
            }
            app.downloadRecords.remove(record.songId)
            _downloadRecords.value = app.downloadRecords.all()
            _neteaseDownloads.value = _neteaseDownloads.value - record.songId
            message.value = if (folderGone) {
                "已删除「${record.title}」及其文件夹"
            } else {
                "已删除文件，但文件夹需要「所有文件访问权限」才能移除，可在设置 → 下载里授权"
            }
        }
    }

    fun clearDownloadRecords(removeFiles: Boolean) {
        val records = app.downloadRecords.all()
        viewModelScope.launch {
            var foldersLeft = 0
            if (removeFiles) {
                withContext(Dispatchers.IO) {
                    records.forEach { record ->
                        listOfNotNull(record.audioUri.takeIf(String::isNotBlank), record.lyricsUri, record.coverUri).forEach { uri ->
                            runCatching { app.contentResolver.delete(android.net.Uri.parse(uri), null, null) }
                        }
                        if (!purgeDownloadFolder(record.folder)) foldersLeft++
                    }
                }
            }
            app.downloadRecords.clear()
            _downloadRecords.value = emptyList()
            _neteaseDownloads.value = emptyMap()
            message.value = when {
                !removeFiles -> "已清空下载记录（文件保留）"
                foldersLeft > 0 -> "已删除 ${records.size} 个文件，$foldersLeft 个空文件夹需要「所有文件访问权限」才能移除"
                else -> "已清空下载记录并删除 ${records.size} 个文件"
            }
        }
    }

    fun refreshDownloadRecords() {
        _downloadRecords.value = app.downloadRecords.all()
    }

    private fun purgeDownloadFolder(folder: String): Boolean {
        if (folder.isBlank()) return true
        val path = if (folder.endsWith("/")) folder else "$folder/"
        val collections = listOf(
            android.provider.MediaStore.Files.getContentUri(android.provider.MediaStore.VOLUME_EXTERNAL_PRIMARY),
            android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI,
        )
        collections.forEach { collection ->
            runCatching {
                app.contentResolver.delete(
                    collection,
                    "${android.provider.MediaStore.MediaColumns.RELATIVE_PATH} = ?",
                    arrayOf(path),
                )
            }
        }
        runCatching {
            val cursor = app.contentResolver.query(
                android.provider.MediaStore.Files.getContentUri(android.provider.MediaStore.VOLUME_EXTERNAL_PRIMARY),
                arrayOf(android.provider.MediaStore.MediaColumns._ID),
                "${android.provider.MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?",
                arrayOf("$path%"),
                null,
            )
            cursor?.use { rows ->
                val ids = ArrayList<Long>()
                while (rows.moveToNext()) ids += rows.getLong(0)
                ids.forEach { id ->
                    runCatching {
                        app.contentResolver.delete(
                            android.provider.MediaStore.Files.getContentUri(android.provider.MediaStore.VOLUME_EXTERNAL_PRIMARY, id),
                            null,
                            null,
                        )
                    }
                }
            }
        }
        return deleteDirectoryOnDisk(folder)
    }

    private fun deleteDirectoryOnDisk(folder: String): Boolean {
        if (!canManageAllFiles()) return false
        val root = android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS)
        val target = java.io.File(root, folder.removePrefix("Download/").trim('/'))
        if (!target.exists()) return true
        return runCatching { target.deleteRecursively() }.getOrDefault(false)
    }

    fun canManageAllFiles(): Boolean {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R) return true
        return android.os.Environment.isExternalStorageManager()
    }

    fun hasFolderPermission(): Boolean = canManageAllFiles()

    private val downloadJobs = java.util.concurrent.ConcurrentHashMap<Long, kotlinx.coroutines.Job>()
    private val downloadSongs = java.util.concurrent.ConcurrentHashMap<Long, com.olbyine.music.data.NeteaseSong>()
    private val lxDownloadTasks = java.util.concurrent.ConcurrentHashMap<Long, com.olbyine.music.data.LxDownloadTask>()

    fun pauseDownload(songId: Long) {
        downloadJobs.remove(songId)?.cancel()
        _neteaseDownloads.update { map ->
            val current = map[songId] ?: return@update map
            if (current.done || current.failed) return@update map
            map + (songId to current.copy(paused = true))
        }
        val state = _neteaseDownloads.value[songId] ?: return
        app.downloadNotifier.paused(songId, state.title, state.bytes)
        message.value = "已暂停「${state.title}」"
    }

    fun resumeDownload(songId: Long) {
        val state = _neteaseDownloads.value[songId] ?: return
        if (state.done || state.failed || !state.paused) return
        val saved = directLinkResults[songId]
        if (saved != null) {
            actuallyStartDirectDownload(songId, saved.first, saved.second)
            message.value = "继续下载「${state.title}」"
            return
        }
        val song = downloadSongs[songId]
        if (song != null) {
            requestDownloadNetease(song)
            message.value = "继续查找「${state.title}」的最高音质并下载"
            return
        }
        val lxTask = lxDownloadTasks[songId] ?: return
        handleLinkRequest(LinkLookupContext(com.olbyine.music.data.LinkRequestKind.LX, task = lxTask))
        message.value = "继续查找「${state.title}」的最高音质并下载"
    }

    fun cancelDownload(songId: Long) {
        val job = downloadJobs.remove(songId)
        downloadSongs.remove(songId)
        lxDownloadTasks.remove(songId)
        val state = _neteaseDownloads.value[songId]
        _neteaseDownloads.update { it - songId }
        app.downloadNotifier.cancel(songId)
        viewModelScope.launch {
            runCatching { job?.cancelAndJoin() }
            app.neteaseDownloader.discard(songId)
        }
        if (state != null) message.value = "已取消「${state.title}」"
    }

    fun pauseAllDownloads() {
        val running = _neteaseDownloads.value.values.filter { !it.done && !it.failed && !it.paused }
        running.forEach { pauseDownload(it.songId) }
        if (running.isNotEmpty()) message.value = "已暂停 ${running.size} 个下载"
    }

    fun resumeAllDownloads() {
        val paused = _neteaseDownloads.value.values.filter { it.paused && !it.done && !it.failed }
        paused.forEach { resumeDownload(it.songId) }
        if (paused.isNotEmpty()) message.value = "继续 ${paused.size} 个下载"
    }

    /** 所有网易云下载入口（单曲/批量/旧弹窗）最终都收口到统一管线，不再按来源分叉。 */
    fun downloadNeteaseSong(song: com.olbyine.music.data.NeteaseSong, level: String) = requestDownloadNetease(song)

    private fun isDownloading(songId: Long): Boolean =
        _neteaseDownloads.value[songId]?.let { !it.done && !it.failed && !it.paused } == true

    /** 多选批量下载：逐首走统一 handleLinkRequest 管线（单音源或全音源找最高音质→加速直链→多线程→标签）。 */
    fun downloadNeteaseSongs(songs: List<com.olbyine.music.data.NeteaseSong>, level: String) {
        val fresh = songs.distinctBy { it.id }
            .filterNot { isDownloading(it.id) }
            .filterNot { queued -> unifiedNeteaseQueue.any { it.id == queued.id } || unifiedNeteaseCurrentKey == queued.id }
        if (fresh.isEmpty()) return
        unifiedNeteaseQueue.addAll(fresh)
        if (!unifiedNeteaseBatchActive) startNextUnifiedNeteaseBatch()
    }

    private fun startNextUnifiedNeteaseBatch() {
        val next = unifiedNeteaseQueue.removeFirstOrNull()
        if (next == null) {
            unifiedNeteaseBatchActive = false
            unifiedNeteaseCurrentKey = null
            return
        }
        unifiedNeteaseBatchActive = true
        unifiedNeteaseCurrentKey = next.id
        message.value = "批量下载：还剩 ${unifiedNeteaseQueue.size + 1} 首，正在统一管线查找「${next.title}」的最高音质…"
        requestDownloadNetease(next)
    }

    /** 当前这首批量任务走到终态（成功/失败/取消/无需下载）后，继续队列里的下一首。 */
    private fun finishUnifiedNeteaseBatchStep(songId: Long?) {
        if (songId == null || unifiedNeteaseCurrentKey != songId) return
        unifiedNeteaseCurrentKey = null
        viewModelScope.launch {
            kotlinx.coroutines.delay(150)
            startNextUnifiedNeteaseBatch()
        }
    }

    fun resolveDuplicateDownload(prompt: DuplicateDownloadPrompt, downloadAgain: Boolean) {
        if (prompt !in _duplicateDownloads.value) return
        _duplicateDownloads.update { it - prompt }
        val pending = pendingDirectDownload
        if (pending != null && prompt.songs.any { it.id == pending.key }) {
            pendingDirectDownload = null
            if (downloadAgain) actuallyStartDirectDownload(pending.key, pending.result, pending.context)
            else finishUnifiedNeteaseBatchStep(pending.context.song?.id)
            return
        }
        if (downloadAgain) prompt.songs.filterNot { isDownloading(it.id) }.forEach { requestDownloadNetease(it) }
        else prompt.songs.forEach { finishUnifiedNeteaseBatchStep(it.id) }
    }

    fun setLxDownloadQuality(value: String) = settingsRepository.setLxDownloadQuality(value)

    /** 洛雪 / 酷我歌曲列表里点下载：未匹配的曲目没有音源 ID，不能下载 */
    // 洛雪 / 酷我歌曲与网易云、播放器统一走 handleLinkRequest → BestLink 最高音质管线，不再保留第二套直下逻辑。
    fun downloadLxSong(song: com.olbyine.music.data.KuwoSong, @Suppress("UNUSED_PARAMETER") level: String = settingsRepository.settings.value.lxDownloadQuality) {
        requestDownloadLxSong(song)
    }

    /** 播放页菜单里的下载：支持 kw: 曲目和从洛雪歌单导入的网易云曲目 */
    fun downloadLxTrack(track: Track, @Suppress("UNUSED_PARAMETER") level: String = settingsRepository.settings.value.lxDownloadQuality) {
        requestDownloadTrack(track)
    }

    // ---------- 单曲下载：最佳音质直链查找、下载方式分流与外部下载器 ----------

    fun requestDownloadNetease(song: com.olbyine.music.data.NeteaseSong) {
        val task = com.olbyine.music.data.LxDownloadTask(
            key = com.olbyine.music.data.LxDownloads.keyOf("ncm:${song.id}"),
            mediaId = "ncm:${song.id}",
            source = "wy",
            songId = song.id,
            title = song.title,
            artist = song.artist,
            album = song.album,
            durationMs = song.durationMs,
            coverUrl = song.coverUrl,
        )
        handleLinkRequest(LinkLookupContext(com.olbyine.music.data.LinkRequestKind.NETEASE, song = song, task = task))
    }

    fun requestDownloadLxSong(song: com.olbyine.music.data.KuwoSong) {
        val task = com.olbyine.music.data.LxDownloads.taskOf(song)
        if (task == null) {
            message.value = "「${song.title}」还没有匹配到音源，暂时不能下载"
            return
        }
        handleLinkRequest(LinkLookupContext(com.olbyine.music.data.LinkRequestKind.LX, task = task))
    }

    fun requestDownloadTrack(track: Track) {
        when {
            track.id.startsWith("kw:") || track.uri.contains("lx=1") -> {
                val task = com.olbyine.music.data.LxDownloads.taskOfTrack(app, track)
                if (task == null) {
                    _bestLinkState.value = BestLinkUiState.Failed(track.title, "这首洛雪曲目缺少音源信息，暂时不能下载或生成直链。")
                    return
                }
                handleLinkRequest(LinkLookupContext(com.olbyine.music.data.LinkRequestKind.LX, task = task, track = track))
            }
            track.id.startsWith("ncm:") && track.uri.startsWith("ncm://") && !track.uri.contains("lx=1") -> {
                val id = track.id.removePrefix("ncm:").toLongOrNull()
                if (id == null) {
                    _bestLinkState.value = BestLinkUiState.Failed(track.title, "这首在线曲目缺少歌曲 ID，暂时不能获取直链。")
                    return
                }
                val artists = track.artist.split(Regex("[/、,，&＆]")).map { it.trim() }.filter { it.isNotEmpty() }
                    .ifEmpty { listOf(track.artist.ifBlank { "未知艺术家" }) }
                val song = com.olbyine.music.data.NeteaseSong(
                    id = id,
                    title = track.title,
                    artists = artists,
                    album = track.album,
                    durationMs = track.durationMs,
                    coverUrl = track.artworkUrl,
                    unavailable = false,
                )
                val task = com.olbyine.music.data.LxDownloadTask(
                    key = com.olbyine.music.data.LxDownloads.keyOf("ncm:$id"),
                    mediaId = "ncm:$id",
                    source = "wy",
                    songId = id,
                    title = track.title,
                    artist = track.artist,
                    album = track.album,
                    durationMs = track.durationMs,
                    coverUrl = track.artworkUrl ?: track.coverPath,
                    albumArtist = track.albumArtist.orEmpty(),
                    year = track.year,
                    trackNumber = track.trackNumber,
                )
                handleLinkRequest(LinkLookupContext(com.olbyine.music.data.LinkRequestKind.NETEASE, song = song, task = task, track = track))
            }
            isLocalTrack(track) -> {
                val rawUri = track.uri.ifBlank { track.displayName }
                val path = if (rawUri.startsWith("file://")) runCatching { Uri.parse(rawUri).path }.getOrNull() ?: rawUri else rawUri
                _bestLinkState.value = BestLinkUiState.LocalFile(track.title, track.artist, path)
                showMessage("「${track.title}」是本地歌曲，没有在线直链；可复制本地文件路径")
            }
            else -> {
                _bestLinkState.value = BestLinkUiState.Failed(
                    track.title,
                    "这首歌来自在线流媒体（SoundCloud / Navidrome / QQ / 酷狗等），当前版本暂不支持导出下载直链；请回到原来源页面下载。",
                )
            }
        }
    }

    private fun isLocalTrack(track: Track): Boolean {
        val uri = track.uri
        if (uri.startsWith("file://") || uri.startsWith("content://")) return true
        if (track.isOnline || uri.startsWith("http") || uri.startsWith("dav:")) return false
        if (track.id.startsWith("sc:") || track.id.startsWith("nd:") || track.id.startsWith("lxtx:") || track.id.startsWith("lxkg:")) return false
        if (uri.startsWith("lxtx://") || uri.startsWith("lxkg://") || uri.startsWith("sc://")) return false
        return true
    }

    private fun contextTitle(context: LinkLookupContext): String =
        context.song?.title ?: context.task?.title ?: context.track?.title ?: "这首歌"

    private fun handleLinkRequest(context: LinkLookupContext) {
        val settings = settingsRepository.settings.value
        val mode = com.olbyine.music.data.DownloadMethod.normalize(settings.downloadMethod)
        // 软件内下载也走同一套 BestLink 管线：找最高音质→加速直链→多线程→自动标签
        if (mode == com.olbyine.music.data.DownloadMethod.EXTERNAL) {
            val title = contextTitle(context)
            val pkg = settings.externalDownloaderPackage
            if (pkg.isBlank()) {
                showToolPicker(
                    "选择下载工具",
                    "当前下载方式是「唤醒外部下载器」，请先选择手机里已安装、能接收链接并下载的应用；选完会继续「$title」的下载。",
                    PendingToolResume(context = context),
                )
                return
            }
            if (!com.olbyine.music.data.ExternalDownloader.isInstalled(app, pkg)) {
                val label = settings.externalDownloaderLabel.ifBlank { pkg }
                showToolPicker(
                    "选择下载工具",
                    "之前选择的「$label」已卸载或不可用，请重新选择；选完会继续「$title」的下载。",
                    PendingToolResume(context = context),
                )
                return
            }
        }
        startBestLinkLookup(context)
    }

    private fun startBestLinkLookup(context: LinkLookupContext) {
        val task = context.task
        if (task == null) {
            _bestLinkState.value = BestLinkUiState.Failed(contextTitle(context), "这首歌缺少在线音源信息，暂时不能查找直链。")
            finishUnifiedNeteaseBatchStep(context.song?.id)
            return
        }
        bestLinkJob?.cancel()
        val generation = ++bestLinkGeneration
        currentLinkResult = null
        currentLinkContext = context
        val title = contextTitle(context)
        val startedAt = System.currentTimeMillis()
        com.olbyine.music.data.BestLinkTrace.emit("+0ms | click_received | title=$title")
        _bestLinkState.value = BestLinkUiState.Searching(title, "准备：读取已启用音源与平台清单…", startedAt)
        com.olbyine.music.data.BestLinkTrace.emit("+${System.currentTimeMillis() - startedAt}ms | dialog_state_set | dialog_shown")
        val job = viewModelScope.launch {
            val pick = try {
                withContext(Dispatchers.IO) {
                    com.olbyine.music.data.BestLinkTrace.emit("+${System.currentTimeMillis() - startedAt}ms | search_coroutine_start")
                    com.olbyine.music.data.LxBestSource.search(
                        app = app,
                        task = task,
                        quality = "master",
                        onProgress = { text ->
                            if (generation == bestLinkGeneration) {
                                _bestLinkState.update { state ->
                                    if (state is BestLinkUiState.Searching) state.copy(progress = text) else state
                                }
                            }
                        },
                        onCandidate = { list ->
                            if (generation == bestLinkGeneration) {
                                val preview = com.olbyine.music.data.BestLinkFormat.sortLx(list, task.durationMs).take(3).map { c ->
                                    val fmt = c.audioType.uppercase()
                                    val size = com.olbyine.music.data.BestLinkFormat.formatBytes(c.sizeBytes)
                                    "当前候选：${com.olbyine.music.data.BestLinkFormat.platformLabel(c.platform)} · " +
                                        "${com.olbyine.music.data.KuwoClient.qualityShortLabel(c.level)} · $fmt" +
                                        if (size.isNotBlank()) " · $size" else ""
                                }
                                _bestLinkState.update { state ->
                                    if (state is BestLinkUiState.Searching) state.copy(preview = preview) else state
                                }
                            }
                        },
                        isCancelled = { generation != bestLinkGeneration },
                        clickStartedAt = startedAt,
                    )
                }
            } catch (error: CancellationException) {
                return@launch
            } catch (error: Throwable) {
                if (generation == bestLinkGeneration) {
                    _bestLinkState.value = BestLinkUiState.Failed(title, "查找最佳直链失败：${error.message ?: "未知错误"}")
                    finishUnifiedNeteaseBatchStep(context.song?.id)
                }
                return@launch
            }
            if (generation != bestLinkGeneration) return@launch
            if (pick == null) {
                com.olbyine.music.data.BestLinkTrace.emit("+${System.currentTimeMillis() - startedAt}ms | search_finished_empty")
                _bestLinkState.value = BestLinkUiState.Failed(
                    title,
                    if (context.kind == com.olbyine.music.data.LinkRequestKind.NETEASE)
                        "没有找到网易云这首歌的同曲可用直链：可能是网易云独占、版权受限，或已导入音源未匹配到同一版本（已严格核对歌名、歌手、版本与时长，不混入翻唱/Live/Remix，也不拿错歌硬下）。\n可检查网络、音源登录/导入状态后重试。"
                    else "没有在已导入的音源里找到同一首歌的可用直链（已严格核对歌名、歌手、版本与时长，并排除验活失败或疑似假无损的链接）。\n可检查网络、音源登录 / 导入状态后重试。",
                )
                finishUnifiedNeteaseBatchStep(context.song?.id)
                return@launch
            }
            com.olbyine.music.data.BestLinkTrace.emit("+${System.currentTimeMillis() - startedAt}ms | results_built | candidates=${pick.all.size}")
            val result = buildBestLinkResult(context, pick)
            currentLinkResult = result
            currentLinkContext = context
            com.olbyine.music.data.BestLinkTrace.emit("+${System.currentTimeMillis() - startedAt}ms | deliver_found")
            deliverFound(result, context)
        }
        bestLinkJob = job
    }

    fun cancelBestLinkLookup() {
        finishUnifiedNeteaseBatchStep(currentLinkContext?.song?.id)
        bestLinkGeneration++
        bestLinkJob?.cancel()
        bestLinkJob = null
        pendingToolResume = null
        currentLinkResult = null
        currentLinkContext = null
        _bestLinkState.value = BestLinkUiState.Idle
        message.value = "已取消查找最佳直链"
    }

    fun dismissBestLink() {
        finishUnifiedNeteaseBatchStep(currentLinkContext?.song?.id)
        bestLinkGeneration++
        bestLinkJob?.cancel()
        bestLinkJob = null
        currentLinkResult = null
        currentLinkContext = null
        _bestLinkState.value = BestLinkUiState.Idle
    }

    fun retryBestLink() {
        val context = currentLinkContext ?: return
        startBestLinkLookup(context)
    }

    private fun buildBestLinkResult(
        context: LinkLookupContext,
        pick: com.olbyine.music.data.LxBestPick,
    ): com.olbyine.music.data.BestLinkSearchResult {
        val song = context.song
        val task = context.task
        val track = context.track
        val title = track?.title?.takeIf { it.isNotBlank() } ?: task?.title ?: song?.title ?: "未知歌曲"
        val artist = track?.artist?.takeIf { it.isNotBlank() } ?: task?.artist ?: song?.artist ?: "未知艺术家"
        val album = track?.album?.takeIf { it.isNotBlank() } ?: task?.album ?: song?.album ?: ""
        val albumArtist = task?.albumArtist?.takeIf { it.isNotBlank() }
            ?: track?.albumArtist?.takeIf { it.isNotBlank() }
            ?: song?.artists?.firstOrNull().orEmpty()
        val year = task?.year?.takeIf { it > 0 } ?: (track?.year ?: 0)
        val trackNumber = task?.trackNumber?.takeIf { it > 0 } ?: (track?.trackNumber ?: 0)
        val durationMs = task?.durationMs?.takeIf { it > 0 } ?: song?.durationMs?.takeIf { it > 0 } ?: (track?.durationMs ?: 0L)

        fun convert(candidate: com.olbyine.music.data.LxCandidate): com.olbyine.music.data.BestLinkCandidate {
            val honest = com.olbyine.music.data.LxBestSource.honestLevel(candidate.level, candidate, durationMs)
            val bitrate = candidate.bitrateKbps.takeIf { it > 0 }
                ?: com.olbyine.music.data.BestLinkFormat.averageBitrateKbps(candidate.sizeBytes, durationMs)
            return com.olbyine.music.data.BestLinkCandidate(
                url = candidate.url,
                level = honest,
                declaredLevel = candidate.level,
                origin = candidate.origin,
                format = candidate.audioType,
                sizeBytes = candidate.sizeBytes,
                sampleRateHz = candidate.sampleRateHz,
                bitrateKbps = bitrate,
                headers = com.olbyine.music.data.BestLinkFormat.normalizeHeaders(candidate.headers),
                platform = candidate.platform.ifEmpty {
                    com.olbyine.music.data.BestLinkFormat.platformKeyFromLabel(candidate.origin)
                },
                speedBytesPerSec = candidate.speedBytesPerSec,
                rangeSupported = candidate.rangeSupported,
                connectionsHint = guessConnections(candidate),
                scriptId = candidate.scriptId,
                sourceShortName = com.olbyine.music.data.SourceShortNames.resolve(app.lxScripts.all(), candidate.scriptId),
            )
        }

        val all = (pick.all.ifEmpty { listOf(pick.candidate) }).map(::convert)
        val best = convert(pick.candidate)
        val settings = settingsRepository.settings.value
        val config = com.olbyine.music.data.DownloadFileNameConfig(
            settings.downloadFileNameModules,
            settings.downloadFileNameSeparator,
        )
        val base = com.olbyine.music.data.BestLinkFormat.toSearchResult(
            title = title,
            artist = artist,
            album = album,
            albumArtist = albumArtist,
            year = year,
            trackNumber = trackNumber,
            durationMs = durationMs,
            bestCandidate = best,
            allCandidates = all,
            config = config,
            generatedAt = System.currentTimeMillis(),
            checkedSources = pick.checkedPlatforms,
            totalSources = pick.checkedPlatforms,
            platformCoverage = pick.coverage,
            checkedPlatforms = pick.checkedPlatforms,
            matchedPlatforms = pick.matchedPlatforms,
        )
        val settingsNow = settingsRepository.settings.value
        val relayUrl = com.olbyine.music.data.BestLinkRelay.acceleratedUrl(
            baseUrl = settingsNow.relayBaseUrl,
            secret = settingsNow.relaySecret,
            targetUrl = base.best.url,
            headers = base.best.headers,
            fileName = base.suggestedFileName,
        ).orEmpty()
        return if (relayUrl.isBlank()) base else base.copy(
            relayUrl = relayUrl,
            relayHasHeaders = com.olbyine.music.data.BestLinkFormat.needsHeaders(base.best),
        )
    }

    private fun guessConnections(candidate: com.olbyine.music.data.LxCandidate): Int =
        candidate.connectionsHint.takeIf { it > 1 }
            ?: if (candidate.rangeSupported == true) 8 else 1

    private fun deliverFound(result: com.olbyine.music.data.BestLinkSearchResult, context: LinkLookupContext) {
        currentLinkResult = result
        currentLinkContext = context
        val settings = settingsRepository.settings.value
        when (com.olbyine.music.data.DownloadMethod.normalize(settings.downloadMethod)) {
            com.olbyine.music.data.DownloadMethod.PERFECT -> {
                _bestLinkState.value = BestLinkUiState.Idle
                performDirectDownload(result, context)
            }
            com.olbyine.music.data.DownloadMethod.IN_APP -> {
                _bestLinkState.value = BestLinkUiState.Idle
                performDirectDownload(result, context)
            }
            com.olbyine.music.data.DownloadMethod.COPY_LINK -> {
                if (com.olbyine.music.data.BestLinkFormat.needsHeaders(result.best)) {
                    _bestLinkState.value = BestLinkUiState.Found(
                        result,
                        "此链接需要请求头（${com.olbyine.music.data.BestLinkFormat.headerNames(result.best)}），直接复制纯直链到外部工具可能无法下载；请用「复制给下载器」。",
                    )
                } else if (copyTextToClipboard(result.best.url, "最佳音质直链")) {
                    _bestLinkState.value = BestLinkUiState.Idle
                    currentLinkResult = null
                    currentLinkContext = null
                    message.value = "已复制「${result.title}」最佳直链（${com.olbyine.music.data.BestLinkFormat.qualityLabel(result.best.level)} · ${result.best.origin}）；直链可能过期，过期后请重新点下载生成。"
                    finishUnifiedNeteaseBatchStep(context.song?.id)
                } else {
                    _bestLinkState.value = BestLinkUiState.Found(result, "系统剪贴板不可用，请长按直链手动复制。")
                }
            }
            com.olbyine.music.data.DownloadMethod.EXTERNAL -> {
                val pkg = settings.externalDownloaderPackage
                val label = settings.externalDownloaderLabel.ifBlank {
                    if (pkg.isNotBlank()) com.olbyine.music.data.ExternalDownloader.labelOf(app, pkg).ifBlank { pkg } else ""
                }
                if (pkg.isBlank() || !com.olbyine.music.data.ExternalDownloader.isInstalled(app, pkg)) {
                    _bestLinkState.value = BestLinkUiState.Idle
                    val reason = if (pkg.isBlank()) "还没有选择外部下载工具，请选择要用来下载「${result.title}」的应用；选完会继续当前歌曲。"
                    else "之前选择的下载工具「${label.ifBlank { pkg }}」已卸载或不可用，请重新选择；选完会继续「${result.title}」的下载。"
                    showToolPicker("选择下载工具", reason, PendingToolResume(result = result, context = context))
                    return
                }
                if (com.olbyine.music.data.BestLinkFormat.needsHeaders(result.best)) {
                    _bestLinkState.value = BestLinkUiState.ConfirmWake(result, label.ifBlank { pkg })
                    return
                }
                launchExternalDownloader(result, context, pkg, label.ifBlank { pkg })
            }
            else -> _bestLinkState.value = BestLinkUiState.Found(result)
        }
    }

    private fun launchExternalDownloader(
        result: com.olbyine.music.data.BestLinkSearchResult,
        context: LinkLookupContext,
        packageName: String,
        label: String,
    ) = launchUrlToDownloader(result, context, packageName, label, result.best.url, accelerated = false)

    private fun launchUrlToDownloader(
        result: com.olbyine.music.data.BestLinkSearchResult,
        context: LinkLookupContext,
        packageName: String,
        label: String,
        url: String,
        accelerated: Boolean,
    ) {
        val launched = com.olbyine.music.data.ExternalDownloader.launch(
            context = app,
            packageName = packageName,
            url = url,
            fileName = result.suggestedFileName,
            title = "${result.title} - ${result.artist}",
        )
        if (launched.isSuccess) {
            registerExternalTagTask(result, context, accelerated)
            scheduleExternalTagPoll()
            finishUnifiedNeteaseBatchStep(context.song?.id)
            _bestLinkState.value = BestLinkUiState.Idle
            currentLinkResult = null
            currentLinkContext = null
            message.value = if (accelerated) {
                "已唤醒「$label」下载「${result.title}」的加速直链；建议下载器开 16-32 线程并在设置里调大分段大小，不要用 128 线程空耗额度"
            } else {
                "已唤醒「$label」下载「${result.title}」的原始直链（建议在下载器里开 16-32 线程分段）；直链可能过期，若对方未开始下载请重新点下载生成新链接"
            }
        } else {
            val reason = launched.exceptionOrNull()?.message ?: "唤醒「$label」失败"
            currentLinkResult = result
            currentLinkContext = context
            _bestLinkState.value = BestLinkUiState.Found(
                result,
                "$reason。可复制直链、换一个下载工具，或改用软件内下载。",
            )
        }
    }

    fun launchAcceleratedDownloader() {
        val result = currentLinkResult ?: return
        val context = currentLinkContext ?: return
        if (result.relayUrl.isBlank()) {
            message.value = "尚未配置加速中继地址与密钥，暂不能唤醒加速直链"
            return
        }
        val settings = settingsRepository.settings.value
        val pkg = settings.externalDownloaderPackage
        val label = settings.externalDownloaderLabel.ifBlank {
            if (pkg.isNotBlank()) com.olbyine.music.data.ExternalDownloader.labelOf(app, pkg).ifBlank { pkg } else ""
        }
        if (pkg.isBlank() || !com.olbyine.music.data.ExternalDownloader.isInstalled(app, pkg)) {
            _bestLinkState.value = BestLinkUiState.Idle
            showToolPicker(
                "选择下载工具",
                "请选择用来下载「${result.title}」加速直链的应用；选完会继续当前歌曲。",
                PendingToolResume(result, context, accelerated = true),
            )
            return
        }
        launchUrlToDownloader(result, context, pkg, label.ifBlank { pkg }, result.relayUrl, accelerated = true)
    }

    /** 外部下载器唤醒成功后登记“下载后补写标签”任务；补写只在手机本地完成，Worker 零额外请求。 */
    private fun registerExternalTagTask(
        result: com.olbyine.music.data.BestLinkSearchResult,
        context: LinkLookupContext,
        accelerated: Boolean,
    ) {
        if (result.best.sizeBytes <= 0L) return
        val song = context.song
        val task = context.task
        val track = context.track
        val albumArtist = task?.albumArtist?.takeIf { it.isNotBlank() }
            ?: track?.albumArtist?.takeIf { it.isNotBlank() }
            ?: song?.artists?.firstOrNull().orEmpty()
        val year = task?.year?.takeIf { it > 0 } ?: (track?.year ?: 0)
        val trackNumber = task?.trackNumber?.takeIf { it > 0 } ?: (track?.trackNumber ?: 0)
        val source = task?.source?.takeIf { it.isNotBlank() }.orEmpty()
        val songId = task?.songId?.takeIf { it > 0 } ?: song?.id ?: 0L
        val coverUrl = song?.coverUrl?.takeIf { it.isNotBlank() }
            ?: task?.coverUrl?.takeIf { it.isNotBlank() }
            ?: track?.artworkUrl.orEmpty()
        val item = com.olbyine.music.data.ExternalTagTask(
            fileName = result.suggestedFileName,
            sizeBytes = result.best.sizeBytes,
            createdAt = System.currentTimeMillis(),
            title = result.title,
            artist = result.artist,
            album = result.album,
            albumArtist = albumArtist,
            year = year,
            trackNumber = trackNumber,
            coverUrl = coverUrl,
            source = source,
            songId = songId,
            originPlatform = result.best.platform,
            level = result.best.level,
            accelerated = accelerated,
        )
        runCatching { com.olbyine.music.data.ExternalTagStore.add(app, item) }
        updateExternalTagNotice()
    }

    private fun updateExternalTagNotice(extra: String = "") {
        val pending = runCatching { com.olbyine.music.data.ExternalTagStore.all(app) }.getOrDefault(emptyList())
        val base = if (pending.isEmpty()) {
            extra
        } else {
            val head = "下载完成后补标签：待处理 ${pending.size} 个（${pending.joinToString("；") { it.fileName }}）。下载完成后回到应用自动扫描 Download/Music，按建议文件名+大小匹配后补写标签/封面/歌词；也可点「立即扫描补标签」。"
            if (extra.isBlank()) head else "$extra\n$head"
        }
        _externalTagNotice.value = base
    }

    private fun scheduleExternalTagPoll() {
        externalTagPollJob?.cancel()
        externalTagPollJob = viewModelScope.launch {
            repeat(300) {
                delay(3000L)
                val pending = runCatching { com.olbyine.music.data.ExternalTagStore.all(app) }.getOrDefault(emptyList())
                if (pending.isEmpty()) return@launch
                val left = scanPendingExternalTagsNowInternal(showMessage = false)
                if (left == 0) return@launch
            }
        }
    }

    /** 回到前台时调用：扫描外部下载器刚下完的文件并补写标签（手机本地完成）。 */
    fun scanPendingExternalTags(showMessage: Boolean = false) {
        if (externalTagScanJob?.isActive == true) return
        externalTagScanJob = viewModelScope.launch { scanPendingExternalTagsNowInternal(showMessage) }
    }

    /** 结果页「立即扫描补标签」按钮：明确提示补写结果或权限/匹配失败原因。 */
    fun scanPendingExternalTagsNow() { scanPendingExternalTags(showMessage = true) }

    private suspend fun scanPendingExternalTagsNowInternal(showMessage: Boolean): Int {
        val pending = withContext(Dispatchers.IO) {
            runCatching { com.olbyine.music.data.ExternalTagStore.all(app) }.getOrDefault(emptyList())
        }
        if (pending.isEmpty()) {
            if (showMessage) message.value = "没有待补标签的外部下载任务"
            updateExternalTagNotice()
            return 0
        }
        val lines = ArrayList<String>()
        var remaining = 0
        var completed = 0
        for (item in pending) {
            val match = withContext(Dispatchers.IO) {
                runCatching { com.olbyine.music.data.ExternalTagScanner.find(app, item) }
                    .getOrElse { com.olbyine.music.data.ExternalTagScanner.MatchResult(reason = "扫描失败：${it.message ?: "存储不可访问"}") }
            }
            if (match.ambiguous.isNotEmpty()) {
                remaining++
                lines += "未补写「${item.title}」：${match.reason}（${match.ambiguous.joinToString("、") { it.name }}），请保留一个或手动改名后重试"
                continue
            }
            val file = match.file
            if (file == null) {
                val expired = System.currentTimeMillis() - item.createdAt > 7L * 24 * 3600 * 1000
                if (expired) {
                    lines += "已过期移除「${item.title}」：${match.reason}"
                    runCatching { com.olbyine.music.data.ExternalTagStore.remove(app, item.id) }
                } else {
                    remaining++
                    lines += "待检测「${item.title}」：${match.reason}"
                }
                continue
            }
            val format = withContext(Dispatchers.IO) { com.olbyine.music.data.AudioFileTagWriter.detectFormat(file, file.extension) }
            if (!com.olbyine.music.data.AudioFileTagWriter.isSupported(format)) {
                val limitation = when (format) {
                    "ogg" -> "OGG/Opus 暂不支持写入标签（未修改原文件）；请改用软件内下载或转 FLAC/MP3 后再试"
                    "aiff" -> "AIFF 暂不支持写入标签（未修改原文件）"
                    else -> "格式 ${format.ifBlank { "未知" }} 暂不支持写入标签（未修改原文件）"
                }
                lines += "${item.title}（${file.name}）：$limitation"
                runCatching { com.olbyine.music.data.ExternalTagStore.remove(app, item.id) }
                continue
            }
            val cover = if (item.coverUrl.isNotBlank()) withContext(Dispatchers.IO) {
                runCatching { fetchExternalTagCover(item.coverUrl) }.getOrNull()
            } else null
            val lyrics = withContext(Dispatchers.IO) { runCatching { fetchExternalTagLyrics(item) }.getOrNull().orEmpty() }
            val values = com.olbyine.music.data.AudioFileTagValues(
                title = item.title,
                artist = item.artist,
                album = item.album,
                albumArtist = item.albumArtist,
                trackNumber = item.trackNumber,
                year = item.year,
                cover = cover,
                lyrics = lyrics,
            )
            val options = com.olbyine.music.data.AudioFileTagWriteOptions(
                writeText = true,
                writeCover = cover != null,
                writeLyrics = lyrics.isNotBlank(),
                overwriteTags = true,
                overwriteCover = cover != null,
                overwriteLyrics = lyrics.isNotBlank(),
            )
            val result = withContext(Dispatchers.IO) {
                runCatching { com.olbyine.music.data.AudioFileTagWriter.write(file, values, options) }
                    .getOrElse { com.olbyine.music.data.AudioFileTagWriteResult(false, "写入异常：${it.message ?: "未知错误"}；原文件未改动", format = format) }
            }
            if (!result.success) {
                remaining++
                lines += "补写失败「${item.title}」(${file.name})：${result.message}${if (!file.canWrite()) "（文件只读/未授权所有文件访问）" else ""}"
                continue
            }
            val snap = result.readback ?: withContext(Dispatchers.IO) { com.olbyine.music.data.AudioFileTagWriter.read(file) }
            val missing = ArrayList<String>()
            if (snap?.title.isNullOrBlank()) missing += "歌名"
            if (snap?.artist.isNullOrBlank()) missing += "歌手"
            if (cover != null && (snap?.coverBytes ?: 0) <= 0) missing += "封面"
            if (lyrics.isNotBlank() && snap?.lyrics.isNullOrBlank()) missing += "歌词"
            val detail = buildString {
                append("已补写（读回核对通过，音频 SHA-256 一致）：${file.name}；${format.uppercase()} 标题/歌手/专辑")
                if (cover != null) append("、封面 ${(snap?.coverBytes ?: 0) / 1024}KB") else append("；封面未取到")
                if (lyrics.isNotBlank()) append("、歌词 ${snap?.lyrics?.length ?: 0} 字${if (snap?.timedLyrics == true) "（带时间轴）" else ""}") else append("；无歌词（未阻塞）")
                if (missing.isNotEmpty()) append("；缺：${missing.joinToString("、")}")
            }
            completed++
            runCatching { com.olbyine.music.data.ExternalTagStore.remove(app, item.id) }
            lines += "「${item.title}」$detail"
        }
        updateExternalTagNotice(lines.joinToString("\n"))
        if (showMessage) {
            message.value = if (completed > 0) {
                lines.lastOrNull { it.contains("已补写") } ?: "已扫描：${lines.size} 项"
            } else {
                lines.firstOrNull() ?: "未发现可补写的下载文件"
            }
        }
        return remaining
    }

    private fun fetchExternalTagCover(url: String): ByteArray? {
        if (!url.startsWith("http")) return null
        val client = okhttp3.OkHttpClient.Builder()
            .connectTimeout(6, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(12, java.util.concurrent.TimeUnit.SECONDS)
            .callTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
        val request = okhttp3.Request.Builder().url(url)
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120.0 Mobile Safari/537.36")
            .build()
        return client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            val bytes = response.body?.bytes() ?: return null
            if (bytes.isEmpty() || bytes.size > 8 * 1024 * 1024) null else bytes
        }
    }

    private suspend fun fetchExternalTagLyrics(item: com.olbyine.music.data.ExternalTagTask): String {
        if (item.songId <= 0L) return ""
        val stored = runCatching {
            when {
                item.source == "kw" -> app.kuwo.lyrics(item.songId)
                else -> app.netease.lyrics(item.songId)
            }
        }.getOrNull() ?: return ""
        // 与软件内下载同一口径：带时间轴 LRC 优先、逐字转行级、翻译合并；无歌词不阻塞
        return com.olbyine.music.data.DownloadLyrics.format(stored)?.text.orEmpty()
    }

    fun copyBestUrl(): Boolean {
        val result = currentLinkResult ?: return false
        val ok = copyTextToClipboard(result.best.url, "最佳音质直链")
        message.value = if (ok) "已复制纯直链，可直接粘贴到下载工具" else "复制失败：系统剪贴板不可用"
        return ok
    }

    fun copyBestToDownloader(): Boolean {
        val result = currentLinkResult ?: return false
        val connections = 16
        val text = com.olbyine.music.data.BestLinkFormat.aria2Command(result.best, result.best.url, connections)
        val ok = copyTextToClipboard(text, "直链与请求头")
        message.value = if (ok) "已复制给下载器（aria2c 多线程命令，-x 16 -s 16，含必需请求头）" else "复制失败：系统剪贴板不可用"
        return ok
    }

    fun copyAcceleratedLink(): Boolean {
        val result = currentLinkResult ?: return false
        val url = result.relayUrl
        if (url.isBlank()) return false
        val ok = copyTextToClipboard(url, "加速直链")
        message.value = if (ok) "已复制加速直链（短时效签名，过期请重新生成）" else "复制失败：系统剪贴板不可用"
        return ok
    }

    fun copyAcceleratedToDownloader(): Boolean {
        val result = currentLinkResult ?: return false
        val url = result.relayUrl
        if (url.isBlank()) return false
        val text = com.olbyine.music.data.BestLinkFormat.aria2Command(
            result.best.copy(headers = emptyList()), url, 16,
        )
        val ok = copyTextToClipboard(text, "加速直链")
        message.value = if (ok) "已复制加速直链的 aria2c 命令（-x 16 -s 16，请求头由中继在服务端带上）" else "复制失败：系统剪贴板不可用"
        return ok
    }

    fun copyCandidateUrl(url: String) {
        val result = currentLinkResult
        val candidate = result?.otherCandidates?.firstOrNull { it.url == url } ?: result?.best?.takeIf { it.url == url }
        val ok = copyTextToClipboard(url, "候选直链")
        message.value = if (!ok) "复制失败：系统剪贴板不可用" else if (candidate != null) {
            "已复制候选直链（${com.olbyine.music.data.BestLinkFormat.qualityLabel(candidate.level)} · ${candidate.origin}）"
        } else "已复制候选直链"
    }

    fun copyLocalPath(path: String) {
        val ok = copyTextToClipboard(path, "本地文件路径")
        message.value = if (ok) "已复制本地文件路径" else "复制失败：系统剪贴板不可用"
    }

    private fun copyTextToClipboard(text: String, label: String): Boolean = runCatching {
        val clipboard = app.getSystemService(android.content.ClipboardManager::class.java) ?: return false
        clipboard.setPrimaryClip(android.content.ClipData.newPlainText(label, text))
        true
    }.getOrDefault(false)

    fun confirmWakeWithHeaders() {
        val result = currentLinkResult ?: return
        val context = currentLinkContext ?: return
        val settings = settingsRepository.settings.value
        val pkg = settings.externalDownloaderPackage
        val label = settings.externalDownloaderLabel.ifBlank {
            if (pkg.isNotBlank()) com.olbyine.music.data.ExternalDownloader.labelOf(app, pkg).ifBlank { pkg } else ""
        }
        if (pkg.isBlank() || !com.olbyine.music.data.ExternalDownloader.isInstalled(app, pkg)) {
            _bestLinkState.value = BestLinkUiState.Idle
            showToolPicker("选择下载工具", "之前选择的下载工具已失效，请重新选择；选完会继续「${result.title}」的下载。", PendingToolResume(result, context))
            return
        }
        launchExternalDownloader(result, context, pkg, label.ifBlank { pkg })
    }

    fun openToolPickerForCurrentResult() {
        val result = currentLinkResult ?: return
        val context = currentLinkContext ?: return
        _bestLinkState.value = BestLinkUiState.Idle
        showToolPicker("选择下载工具", "请选择用来下载「${result.title}」的应用；选完会继续当前歌曲。", PendingToolResume(result, context))
    }

    fun downloadCurrentBestLink() {
        val result = currentLinkResult ?: return
        val context = currentLinkContext ?: return
        dismissBestLink()
        performDirectDownload(result, context)
    }

    private fun showToolPicker(title: String, message: String, resume: PendingToolResume) {
        pendingToolResume = resume
        _toolPicker.value = ToolPickerUiState(title, message)
    }

    fun chooseExternalDownloaderFromPrompt(packageName: String, label: String) {
        settingsRepository.setExternalDownloader(packageName, label)
        _toolPicker.value = null
        val resume = pendingToolResume
        pendingToolResume = null
        if (resume == null) {
            message.value = "已选择外部下载工具：${label.ifBlank { packageName }}"
            return
        }
        val context = resume.context ?: return
        val result = resume.result
        if (result != null) {
            currentLinkResult = result
            currentLinkContext = context
            if (resume.accelerated && result.relayUrl.isNotBlank()) {
                launchUrlToDownloader(result, context, packageName, label.ifBlank { packageName }, result.relayUrl, accelerated = true)
            } else {
                deliverFound(result, context)
            }
        } else {
            handleLinkRequest(context)
        }
    }

    fun cancelToolPick() {
        _toolPicker.value = null
        val resume = pendingToolResume
        pendingToolResume = null
        val result = resume?.result
        val context = resume?.context
        if (result != null && context != null) {
            currentLinkResult = result
            currentLinkContext = context
            _bestLinkState.value = BestLinkUiState.Found(result, "已取消选择下载工具，仍可复制直链、改用软件内下载或重新选择工具。")
        } else {
            message.value = "已取消下载"
        }
    }

    /** 从直链结果页「仍用软件内下载」：直接用验活后的最佳直链落盘，完整保留文件名格式、标签、封面、歌词。 */
    private fun performDirectDownload(result: com.olbyine.music.data.BestLinkSearchResult, context: LinkLookupContext) {
        val key = if (context.kind == com.olbyine.music.data.LinkRequestKind.NETEASE && context.song != null) {
            context.song.id
        } else {
            context.task?.key ?: com.olbyine.music.data.LxDownloads.keyOf(context.track?.id ?: result.best.url)
        }
        if (isDownloading(key)) {
            message.value = "「${result.title}」正在下载中"
            finishUnifiedNeteaseBatchStep(context.song?.id)
            return
        }
        val settings = settingsRepository.settings.value
        val existing = _downloadRecords.value.any { it.songId == key && it.audioUri.isNotBlank() }
        if (existing) {
            if (settings.downloadSkipDuplicates) {
                message.value = "「${result.title}」已经下载过，已跳过"
                finishUnifiedNeteaseBatchStep(context.song?.id)
                return
            }
            if (settings.downloadAskDuplicates) {
                pendingDirectDownload = PendingDirectDownload(key, result, context)
                val pseudo = context.song ?: com.olbyine.music.data.NeteaseSong(
                    id = key,
                    title = result.title,
                    artists = listOf(result.artist),
                    album = result.album,
                    durationMs = 0L,
                    coverUrl = null,
                    unavailable = false,
                )
                _duplicateDownloads.update { it + DuplicateDownloadPrompt(listOf(pseudo), result.best.level) }
                return
            }
        }
        actuallyStartDirectDownload(key, result, context)
    }

    private fun actuallyStartDirectDownload(
        key: Long,
        result: com.olbyine.music.data.BestLinkSearchResult,
        context: LinkLookupContext,
    ) {
        val song = context.song
        val task = context.task
        val track = context.track
        val settings = settingsRepository.settings.value
        val saveLyrics = settings.neteaseDownloadLyrics
        val saveCover = settings.neteaseDownloadCover
        val embedLyrics = settings.downloadEmbedLyrics
        val fileNameConfig = com.olbyine.music.data.DownloadFileNameConfig(
            settings.downloadFileNameModules,
            settings.downloadFileNameSeparator,
        )
        directLinkResults[key] = result to context
        if (song != null) downloadSongs[key] = song
        if (task != null && song == null) lxDownloadTasks[key] = task
        val albumArtist = task?.albumArtist?.takeIf { it.isNotBlank() }
            ?: track?.albumArtist?.takeIf { it.isNotBlank() }
            ?: song?.artists?.firstOrNull().orEmpty()
        val year = task?.year?.takeIf { it > 0 } ?: (track?.year ?: 0)
        val trackNumber = task?.trackNumber?.takeIf { it > 0 } ?: (track?.trackNumber ?: 0)
        val durationMs = task?.durationMs?.takeIf { it > 0 } ?: song?.durationMs?.takeIf { it > 0 } ?: (track?.durationMs ?: 0L)
        val coverUrl = song?.coverUrl ?: task?.coverUrl ?: track?.artworkUrl.orEmpty()
        val relayUrl = result.relayUrl.orEmpty()
        val routePref = settings.downloadRoute
        val useRelay = relayUrl.isNotBlank() && (routePref == "relay" || (routePref == "auto" && result.best.rangeSupported != false))
        val downloadUrl = if (useRelay) relayUrl else result.best.url
        val routeLabel = if (useRelay) "加速直链（中继）" else "原始直连"
        val threadCount = settings.downloadThreads.coerceIn(1, 32)
        val existing = _neteaseDownloads.value[key]
        val resumeBytes = if (existing?.paused == true) existing.bytes else 0L
        _neteaseDownloads.update {
            it + (key to NeteaseDownloadState(
                songId = key,
                title = result.title,
                level = result.best.level,
                bytes = resumeBytes,
                threads = threadCount,
                route = routeLabel,
                stage = "生成加速链接" ,
            ))
        }
        app.downloadNotifier.progress(key, result.title, resumeBytes, 0L)
        downloadStartMs[key] = System.currentTimeMillis()
        val job = viewModelScope.launch {
            try {
                _neteaseDownloads.update { map -> map + (key to (map[key] ?: NeteaseDownloadState(key, result.title, result.best.level)).copy(stage = "下载中（$routeLabel · ${threadCount} 线程）", route = routeLabel, threads = threadCount)) }
                val lyrics = if (saveLyrics || embedLyrics) {
                    withContext(Dispatchers.IO) {
                        runCatching {
                            when {
                                task != null && song == null && task.source == "kw" -> app.kuwo.lyrics(task.songId)
                                song != null -> app.netease.lyrics(song.id)
                                task != null -> app.netease.lyrics(task.songId)
                                else -> null
                            }
                        }.getOrNull()
                    }
                } else null
                var lastReport = 0L
                val downloaded = app.neteaseDownloader.downloadStream(
                    com.olbyine.music.data.StreamDownloadRequest(
                        key = key,
                        title = result.title,
                        artist = result.artist,
                        album = result.album,
                        albumArtist = albumArtist,
                        durationMs = durationMs,
                        coverUrl = coverUrl,
                        url = downloadUrl,
                        level = result.best.level,
                        sizeBytes = result.best.sizeBytes,
                        type = result.best.format,
                        sourcePlatform = result.best.origin,
                        sourceShortName = result.best.sourceShortName,
                        year = year,
                        trackNumber = trackNumber,
                        sampleRateHz = result.best.sampleRateHz,
                        headers = result.best.headers,
                        rangeSupported = result.best.rangeSupported == true,
                        connectionsHint = result.best.connectionsHint,
                    ),
                    lyrics = lyrics,
                    saveLyrics = saveLyrics,
                    saveCover = saveCover,
                    embedLyrics = embedLyrics,
                    fileNameConfig = fileNameConfig,
                    threads = threadCount,
                    onStage = { stage ->
                        _neteaseDownloads.update { map ->
                            val current = map[key] ?: return@update map
                            map + (key to current.copy(stage = stage))
                        }
                    },
                ) { written, total ->
                    val now = System.currentTimeMillis()
                    if (now - lastReport < 350L && (total <= 0L || written < total)) return@downloadStream
                    lastReport = now
                    val fraction = if (total > 0L) (written.toFloat() / total).coerceIn(0f, 1f) else 0f
                    val nowMs = System.currentTimeMillis()
                    _neteaseDownloads.update { map ->
                        val current = map[key] ?: return@update map
                        val elapsed = ((nowMs - (downloadStartMs[key] ?: nowMs)).coerceAtLeast(1L)).toDouble() / 1000.0
                        val speed = if (written > 0) (written / elapsed).toLong() else current.speedBytesPerSec
                        val eta = if (speed > 0 && total > written) (total - written) / speed else 0L
                        map + (key to current.copy(progress = fraction, bytes = written, totalBytes = total, paused = false, speedBytesPerSec = speed, etaSeconds = eta, stage = "下载中（$routeLabel · ${threadCount} 线程）"))
                    }
                    app.downloadNotifier.progress(key, result.title, written, total)
                }
                app.downloadRecords.add(
                    com.olbyine.music.data.DownloadRecord(
                        songId = key,
                        title = result.title,
                        artist = result.artist,
                        album = result.album,
                        fileName = downloaded.fileName,
                        folder = downloaded.folder,
                        bytes = downloaded.bytes,
                        level = downloaded.level,
                        audioUri = downloaded.audioUri,
                        lyricsUri = downloaded.lyricsUri,
                        coverUri = downloaded.coverUri,
                        at = System.currentTimeMillis(),
                        tagged = downloaded.tagged,
                        coverEmbedded = downloaded.coverEmbedded,
                        lyricsEmbedded = downloaded.lyricsEmbedded,
                    ),
                )
                _downloadRecords.value = app.downloadRecords.all()
                _neteaseDownloads.update { map ->
                    val current = map[key] ?: NeteaseDownloadState(key, result.title, downloaded.level)
                    map + (key to current.copy(progress = 1f, done = true, fileName = downloaded.fileName, bytes = downloaded.bytes, stage = "完成", etaSeconds = 0L))
                }
                val summary = buildString {
                    append(com.olbyine.music.data.BestLinkFormat.qualityLabel(downloaded.level))
                    if (result.best.sizeBytes > 0L) append(" · ${com.olbyine.music.data.BestLinkFormat.formatBytes(result.best.sizeBytes)}")
                    append(" · ${result.best.origin}")
                    if (downloaded.tagged) append(" · 已写入标签")
                    if (downloaded.coverEmbedded) append("和封面")
                    if (downloaded.coverUri != null) append(" · 封面已单独保存")
                    if (downloaded.lyricsSaved) append(" · 另存 .lrc 歌词")
                    append(" · ${downloaded.lyricsSummary()}")
                }
                app.downloadNotifier.done(key, result.title, summary)
                message.value = "已下载「${result.title}」· $summary · ${downloaded.folder}"
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                _neteaseDownloads.update { map ->
                    val current = map[key] ?: NeteaseDownloadState(key, result.title, result.best.level)
                    map + (key to current.copy(failed = true))
                }
                val reason = error.message ?: "下载失败"
                app.downloadNotifier.failed(key, result.title, reason)
                message.value = reason
            } finally {
                downloadJobs.remove(key)
                finishUnifiedNeteaseBatchStep(context.song?.id)
            }
        }
        downloadJobs[key] = job
    }

    private fun isLxDownloading(key: Long): Boolean =
        _neteaseDownloads.value[key]?.let { !it.done && !it.failed && !it.paused } == true

    fun searchKuwo(query: String) {
        _kuwo.value = _kuwo.value.copy(query = query, searching = true, message = null)
        kuwoJob?.cancel()
        if (query.isBlank()) {
            _kuwo.value = _kuwo.value.copy(searching = false, results = emptyList())
            return
        }
        kuwoJob = viewModelScope.launch {
            try {
                val results = app.kuwo.search(query)
                _kuwo.value = _kuwo.value.copy(searching = false, results = results)
                if (results.isEmpty()) _kuwo.value = _kuwo.value.copy(message = "没有找到相关歌曲")
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                _kuwo.value = _kuwo.value.copy(searching = false, message = error.message ?: "搜索失败")
            }
        }
    }

    fun loadKuwoHot() {
        if (_kuwo.value.hot.isNotEmpty()) return
        viewModelScope.launch {
            val hot = runCatching { app.kuwo.hotSearch() }.getOrDefault(emptyList())
            _kuwo.value = _kuwo.value.copy(hot = hot)
        }
    }

    fun openKuwoBoard(id: String) {
        // R3-FIX15：点击即用本地榜单摘要铺页头并立刻启动 Hero，不等网络返回才推页；
        // 网络回来只替换曲目列表，展开动画不再因等待网络而整段卡住/内容 pop-in。
        val key = "kw:BOARD:$id"
        val board = _kuwo.value.boards.firstOrNull { it.id == id }
            ?: com.olbyine.music.data.KuwoClient.BOARDS.firstOrNull { it.id == id }
        val seed = com.olbyine.music.data.KuwoCollection(
            title = board?.name.orEmpty(),
            coverUrl = board?.coverUrl,
            songs = emptyList(),
            description = board?.info.orEmpty(),
        )
        _kuwo.value = _kuwo.value.copy(collection = seed, collectionId = key, loadingCollection = true, message = null)
        kuwoJob?.cancel()
        kuwoJob = viewModelScope.launch {
            try {
                val collection = app.kuwo.board(id)
                if (_kuwo.value.collectionId != key) return@launch
                _kuwo.value = _kuwo.value.copy(collection = collection, loadingCollection = false)
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                if (_kuwo.value.collectionId != key) return@launch
                _kuwo.value = _kuwo.value.copy(collection = null, collectionId = "", loadingCollection = false, message = error.message ?: "读取榜单失败")
            }
        }
    }

    fun openKuwoPlaylist(id: Long) {
        // R3-FIX15：先用推荐/搜索里的歌单摘要做首屏占位（标题+封面+空行）并立即把 collectionId 写入状态，
        // KuwoUi 的 LaunchedEffect 立刻 pushFromHero；网络返回后只替换曲目与描述，不再阻塞转场启动。
        val key = "kw:PLAYLIST:$id"
        val state = _kuwo.value
        val rec = state.recommend.firstOrNull { it.id == id }
        val search = state.playlists.firstOrNull { it.id == id }
        val lx = state.searchPlaylists.firstOrNull {
            it.platform == com.olbyine.music.data.LxPlatformSearch.KW && it.id == id.toString()
        }
        val seed = when {
            rec != null -> com.olbyine.music.data.KuwoCollection(
                title = rec.name,
                coverUrl = rec.coverUrl,
                songs = emptyList(),
                description = rec.description.ifBlank { rec.tags },
            )
            search != null -> com.olbyine.music.data.KuwoCollection(
                title = search.name,
                coverUrl = search.coverUrl,
                songs = emptyList(),
                description = search.description.ifBlank { search.tags },
            )
            lx != null -> com.olbyine.music.data.KuwoCollection(
                title = lx.name,
                coverUrl = lx.coverUrl,
                songs = emptyList(),
                description = lx.description,
            )
            else -> com.olbyine.music.data.KuwoCollection(
                title = "",
                coverUrl = null,
                songs = emptyList(),
                description = "",
            )
        }
        _kuwo.value = state.copy(collection = seed, collectionId = key, loadingCollection = true, message = null)
        kuwoJob?.cancel()
        kuwoJob = viewModelScope.launch {
            try {
                val collection = app.kuwo.playlist(id)
                if (_kuwo.value.collectionId != key) return@launch
                _kuwo.value = _kuwo.value.copy(collection = collection, loadingCollection = false)
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                if (_kuwo.value.collectionId != key) return@launch
                _kuwo.value = _kuwo.value.copy(collection = null, collectionId = "", loadingCollection = false, message = error.message ?: "读取歌单失败")
            }
        }
    }

    fun closeKuwoCollection() {
        _kuwo.value = _kuwo.value.copy(collection = null, collectionId = "")
    }

    /** 洛雪音源搜索：按平台（酷我 / 网易云 / QQ / 酷狗）和类型（歌曲 / 歌手 / 专辑 / 歌单）检索。 */
    fun searchLx(platform: String, type: String, query: String) {
        val word = query.trim()
        _kuwo.update {
            it.copy(
                query = word,
                searchPlatform = platform,
                searchType = type,
                searching = word.isNotBlank(),
                message = null,
                results = emptyList(),
                searchArtists = emptyList(),
                searchAlbums = emptyList(),
                searchPlaylists = emptyList(),
            )
        }
        kuwoJob?.cancel()
        if (word.isBlank()) return
        kuwoJob = viewModelScope.launch {
            try {
                val search = com.olbyine.music.data.LxPlatformSearch
                when (type) {
                    search.TYPE_ARTIST -> {
                        val list = search.searchArtists(app, platform, word)
                        _kuwo.update { it.copy(searching = false, searchArtists = list, message = if (list.isEmpty()) "没有找到相关歌手" else null) }
                    }
                    search.TYPE_ALBUM -> {
                        val list = search.searchAlbums(app, platform, word)
                        _kuwo.update { it.copy(searching = false, searchAlbums = list, message = if (list.isEmpty()) "没有找到相关专辑" else null) }
                    }
                    search.TYPE_PLAYLIST -> {
                        val list = search.searchPlaylists(app, platform, word)
                        _kuwo.update { it.copy(searching = false, searchPlaylists = list, message = if (list.isEmpty()) "没有找到相关歌单" else null) }
                    }
                    else -> {
                        val list = search.searchSongs(app, platform, word)
                        _kuwo.update { it.copy(searching = false, results = list, message = if (list.isEmpty()) "没有找到相关歌曲" else null) }
                    }
                }
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                _kuwo.update { it.copy(searching = false, message = error.message ?: "搜索失败") }
            }
        }
    }

    /** 打开洛雪搜索结果里的歌手 / 专辑 / 歌单，拉取该平台的曲目列表。 */
    fun openLxSearchCollection(platform: String, type: String, id: String, name: String, artist: String = "", cover: String? = null) {
        val search = com.olbyine.music.data.LxPlatformSearch
        val key = "lxsearch:$platform:$type:$id"
        val seedDescription = search.platformLabel(platform) + " · " + search.typeLabel(type)
        // R3-FIX15：搜索歌单/歌手/专辑同样先铺页头立即展开，网络曲目回来后再替换，不阻塞 Hero 启动。
        _kuwo.update {
            it.copy(
                loadingCollection = true,
                message = null,
                collection = com.olbyine.music.data.KuwoCollection(
                    title = name,
                    coverUrl = cover,
                    songs = emptyList(),
                    description = seedDescription,
                ),
                collectionId = key,
            )
        }
        kuwoJob?.cancel()
        kuwoJob = viewModelScope.launch {
            try {
                val songs = search.collectionSongs(app, platform, type, id, name, artist)
                if (_kuwo.value.collectionId != key) return@launch
                _kuwo.update {
                    it.copy(
                        loadingCollection = false,
                        collection = com.olbyine.music.data.KuwoCollection(
                            title = name,
                            coverUrl = cover,
                            songs = songs,
                            description = seedDescription,
                        ),
                    )
                }
                if (songs.isEmpty()) _kuwo.update { it.copy(message = "没有读取到相关曲目") }
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                if (_kuwo.value.collectionId != key) return@launch
                _kuwo.update { it.copy(collection = null, collectionId = "", loadingCollection = false, message = error.message ?: "读取曲目失败") }
            }
        }
    }

    fun searchKuwoPlaylists(query: String) {
        _kuwo.value = _kuwo.value.copy(query = query, searchingPlaylists = true, message = null)
        kuwoJob?.cancel()
        if (query.isBlank()) {
            _kuwo.value = _kuwo.value.copy(searchingPlaylists = false, playlists = emptyList())
            return
        }
        kuwoJob = viewModelScope.launch {
            try {
                val playlists = app.kuwo.searchPlaylists(query)
                _kuwo.value = _kuwo.value.copy(searchingPlaylists = false, playlists = playlists)
                if (playlists.isEmpty()) _kuwo.value = _kuwo.value.copy(message = "没有找到相关歌单")
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                _kuwo.value = _kuwo.value.copy(searchingPlaylists = false, message = error.message ?: "搜索歌单失败")
            }
        }
    }

    fun loadKuwoExplore() {
        if (_kuwo.value.loadingRecommend || _kuwo.value.loadingBoards) return
        if (_kuwo.value.recommend.isEmpty()) loadKuwoRecommend(_kuwo.value.recommendSort)
        if (_kuwo.value.boards.isEmpty()) loadKuwoBoards()
    }

    fun setKuwoRecommendSort(sort: String) {
        if (_kuwo.value.recommendSort == sort && _kuwo.value.recommend.isNotEmpty()) return
        _kuwo.value = _kuwo.value.copy(recommendSort = sort)
        loadKuwoRecommend(sort)
    }

    private fun loadKuwoRecommend(sort: String) {
        _kuwo.value = _kuwo.value.copy(loadingRecommend = true)
        viewModelScope.launch {
            val list = runCatching { app.kuwo.recommendPlaylists(sort) }.getOrDefault(emptyList())
            if (_kuwo.value.recommendSort != sort) return@launch
            _kuwo.value = _kuwo.value.copy(recommend = list, loadingRecommend = false)
        }
    }

    private fun loadKuwoBoards() {
        _kuwo.value = _kuwo.value.copy(loadingBoards = true)
        viewModelScope.launch {
            val list = runCatching { app.kuwo.leaderboards() }.getOrDefault(com.olbyine.music.data.KuwoClient.BOARDS)
            _kuwo.value = _kuwo.value.copy(boards = list, loadingBoards = false)
        }
    }

    private fun refreshLxFavorites() {
        _lxFavorites.value = runCatching { app.lxPlaylists.favoriteIds() }.getOrDefault(emptySet())
    }

    private val kuwoCoverCache = HashMap<Long, String?>()

    init {
        viewModelScope.launch {
            app.lxPlaylists.revision.drop(1).collect {                refreshLxFavorites()
                loadLxPlaylists()
            }
        }
    }

    suspend fun kuwoCover(songId: Long, title: String, artist: String): String? {
        if (songId <= 0L) return null
        kuwoCoverCache[songId]?.let { return it.ifBlank { null } }
        val url = runCatching { app.kuwo.coverFor(songId, title, artist) }.getOrNull()
        kuwoCoverCache[songId] = url.orEmpty()
        return url
    }

    fun toggleLxFavorite(song: com.olbyine.music.data.KuwoSong) {
        if (song.id <= 0L) return
        viewModelScope.launch {
            val enriched = if (song.source == "kw" && song.coverUrl.isNullOrBlank()) {
                val url = kuwoCover(song.id, song.title, song.artist)
                if (url.isNullOrBlank()) song else song.copy(coverUrl = url)
            } else {
                song
            }
            val added = runCatching { app.lxPlaylists.toggleFavorite(enriched) }.getOrNull() ?: return@launch
            message.value = if (added) "已加入「我的收藏」" else "已从「我的收藏」移除"
        }
    }

    fun loadLxPlaylists() {
        runCatching { app.lxPlaylists.ensureFavorites() }
        val playlists = app.lxPlaylists.all().sortedWith(
            compareByDescending<com.olbyine.music.data.LxPlaylist> { it.id == com.olbyine.music.data.LxPlaylistStore.FAVORITES_ID }
                .thenByDescending { it.createdAt },
        )
        _kuwo.value = _kuwo.value.copy(mine = playlists)
        refreshLxFavorites()
    }

    fun openLxMinePage() {
        _kuwo.value = _kuwo.value.copy(mineOpen = true)
        loadLxPlaylists()
    }

    fun closeLxMinePage() {
        _kuwo.value = _kuwo.value.copy(mineOpen = false)
    }

    fun openLxPlaylist(id: String) {
        val playlist = app.lxPlaylists.find(id) ?: return
        _kuwo.value = _kuwo.value.copy(collection = playlist.toCollection(), collectionId = "lx:$id")
        backfillLxCovers(id)
    }

    private fun backfillLxCovers(id: String) {
        val playlist = app.lxPlaylists.find(id) ?: return
        val missing = playlist.songs.count { it.coverUrl.isNullOrBlank() }
        if (missing == 0 || missing > 40) return
        viewModelScope.launch {
            var changed = false
            val patched = playlist.songs.map { song ->
                if (!song.isMatched || song.source != "kw" || !song.coverUrl.isNullOrBlank()) return@map song
                kotlinx.coroutines.delay(120L)
                val url = kuwoCover(song.id, song.title, song.artist)
                if (url.isNullOrBlank()) song else {
                    changed = true
                    song.copy(coverUrl = url)
                }
            }
            if (!changed) return@launch
            val covers = patched.filter { it.isMatched && !it.coverUrl.isNullOrBlank() }.associate { it.mediaId to it.coverUrl }
            val current = app.lxPlaylists.find(id) ?: return@launch
            app.lxPlaylists.add(current.copy(songs = current.songs.map { song ->
                if (song.coverUrl.isNullOrBlank()) song.copy(coverUrl = covers[song.mediaId]) else song
            }))
            loadLxPlaylists()
            if (_kuwo.value.collectionId == "lx:$id") {
                app.lxPlaylists.find(id)?.let { fresh -> _kuwo.value = _kuwo.value.copy(collection = fresh.toCollection()) }
            }
        }
    }

    fun deleteLxPlaylist(id: String) {
        if (id == com.olbyine.music.data.LxPlaylistStore.FAVORITES_ID) {
            message.value = "「我的收藏」不能删除"
            return
        }
        app.lxPlaylists.remove(id)
        loadLxPlaylists()
        if (_kuwo.value.collectionId == "lx:$id") {
            _kuwo.value = _kuwo.value.copy(collection = null, collectionId = "")
        }
        message.value = "已删除歌单"
    }

    /** 导入 .lxmc / .json 歌单文件；非酷我曲目按「歌名 + 歌手」在酷我匹配。 */
    fun importLxPlaylistFile(bytes: ByteArray, fallbackName: String = "导入的歌单") {
        val text = runCatching { com.olbyine.music.data.LxCodec.decode(bytes) }.getOrElse {
            message.value = "导入失败：${it.message ?: "文件无法读取"}"
            return
        }
        importLxPlaylist(text, fallbackName)
    }

    fun createLxPlaylist(name: String) {
        val playlist = app.lxPlaylists.create(name)
        loadLxPlaylists()
        message.value = "已新建歌单「${playlist.name}」"
    }

    fun renameLxPlaylist(id: String, name: String) {
        app.lxPlaylists.rename(id, name)
        loadLxPlaylists()
    }

    fun createLxPlaylistWithSongs(name: String, songs: List<com.olbyine.music.data.KuwoSong>) {
        val playlist = app.lxPlaylists.create(name)
        val added = app.lxPlaylists.addSongs(playlist.id, songs)
        loadLxPlaylists()
        message.value = if (added == 0) "已新建「${playlist.name}」" else "已新建「${playlist.name}」并添加 $added 首"
    }

    /** 播放页「加入歌单」对洛雪曲目走这里：把 Track 还原成 KuwoSong 再入库。 */
    fun addTrackToLxPlaylist(playlistId: String, track: Track) {
        val identity = com.olbyine.music.data.LxTrackRouting.favoriteId(track.id, track.uri) ?: return
        val songId = if (identity < 0L) -identity else identity
        val song = app.lxPlaylists.all().asSequence().flatMap { it.songs.asSequence() }.firstOrNull { it.mediaId == track.id }
            ?: (if (identity > 0L) app.kuwo.song(songId) else null) ?: com.olbyine.music.data.KuwoSong(
            id = songId,
            title = track.title,
            artist = track.artist,
            album = track.album,
            durationMs = track.durationMs,
            coverUrl = track.artworkUrl,
            source = if (identity < 0L) "wy" else "kw",
        )
        addSongsToLxPlaylist(playlistId, listOf(song))
    }

    fun createLxPlaylistWithTrack(name: String, track: Track) {
        val identity = com.olbyine.music.data.LxTrackRouting.favoriteId(track.id, track.uri) ?: return
        val songId = if (identity < 0L) -identity else identity
        val song = app.lxPlaylists.all().asSequence().flatMap { it.songs.asSequence() }.firstOrNull { it.mediaId == track.id }
            ?: (if (identity > 0L) app.kuwo.song(songId) else null) ?: com.olbyine.music.data.KuwoSong(
            id = songId,
            title = track.title,
            artist = track.artist,
            album = track.album,
            durationMs = track.durationMs,
            coverUrl = track.artworkUrl,
            source = if (identity < 0L) "wy" else "kw",
        )
        createLxPlaylistWithSongs(name, listOf(song))
    }

    fun addSongsToLxPlaylist(id: String, songs: List<com.olbyine.music.data.KuwoSong>) {
        if (songs.isEmpty()) return
        val added = app.lxPlaylists.addSongs(id, songs)
        loadLxPlaylists()
        val name = app.lxPlaylists.find(id)?.name.orEmpty()
        message.value = if (added == 0) "这些歌已经在「$name」里了" else "已添加 $added 首到「$name」"
    }

    fun removeSongFromLxPlaylistAt(id: String, index: Int) {
        val removed = app.lxPlaylists.removeSongAt(id, index)
        val playlist = app.lxPlaylists.find(id)
        loadLxPlaylists()
        if (playlist != null && _kuwo.value.collectionId == "lx:$id") {
            _kuwo.value = _kuwo.value.copy(collection = playlist.toCollection())
        }
        message.value = if (removed != null) "已从歌单移除「${removed.title}」" else "移除失败"
    }

    fun removeSongsFromLxPlaylistAt(id: String, indices: Collection<Int>) {
        val removed = app.lxPlaylists.removeSongsAt(id, indices)
        val playlist = app.lxPlaylists.find(id)
        loadLxPlaylists()
        if (playlist != null && _kuwo.value.collectionId == "lx:$id") {
            _kuwo.value = _kuwo.value.copy(collection = playlist.toCollection())
        }
        message.value = if (removed > 0) "已从歌单移除 $removed 首" else "移除失败"
    }

    fun removeSongFromLxPlaylist(id: String, songId: Long) {
        val title = app.lxPlaylists.find(id)?.songs?.firstOrNull { it.id == songId }?.title
        app.lxPlaylists.removeSong(id, songId)
        val playlist = app.lxPlaylists.find(id)
        loadLxPlaylists()
        if (playlist != null && _kuwo.value.collectionId == "lx:$id") {
            _kuwo.value = _kuwo.value.copy(collection = playlist.toCollection())
        }
        message.value = if (title != null) "已从歌单移除「$title」" else "已从歌单移除"
    }

    /** 导出成洛雪音乐可直接导入的 .lxmc 字节。 */
    fun exportLxPlaylist(id: String): ByteArray? {
        val playlist = app.lxPlaylists.find(id) ?: return null
        return runCatching { com.olbyine.music.data.LxCodec.encode(playlist) }.getOrElse {
            message.value = "导出失败：${it.message ?: "无法生成文件"}"
            null
        }
    }

    fun importLxPlaylist(text: String, fallbackName: String = "导入的歌单") {
        if (_kuwo.value.importing != null) return
        viewModelScope.launch {
            _kuwo.value = _kuwo.value.copy(importing = "正在解析…", message = null)
            try {
                val parsed = com.olbyine.music.data.LxPlaylistParser.parse(text, fallbackName)
                var total = 0
                var imported = 0
                var matched = 0
                parsed.forEach { playlist ->
                    val entries = playlist.entries
                    val songs = app.kuwo.matchEntries(entries) { completed, count ->
                        _kuwo.update { it.copy(importing = "正在匹配曲目 $completed/$count") }
                    }
                    if (songs.isNotEmpty()) {
                        app.lxPlaylists.add(
                            com.olbyine.music.data.LxPlaylist(
                                id = com.olbyine.music.data.LxPlaylistStore.newId(),
                                name = playlist.name,
                                songs = songs,
                                createdAt = System.currentTimeMillis(),
                                origin = "洛雪 lxmc",
                                rawName = playlist.rawName,
                                locationUpdateTime = playlist.locationUpdateTime,
                            ),
                        )
                        imported++
                    }
                    total += songs.size
                    matched += songs.count { it.isMatched }
                }
                loadLxPlaylists()
                _kuwo.value = _kuwo.value.copy(importing = null)
                message.value = if (imported == 0) {
                    "没有可播放的曲目（非酷我音源需要在酷我搜到同名歌曲）"
                } else {
                    "已导入 $imported 个歌单，共 $total 首 · 已匹配 $matched 首 · 待匹配 ${total - matched} 首"
                }
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                _kuwo.value = _kuwo.value.copy(importing = null)
                message.value = "导入失败：${error.message ?: "JSON 格式不正确"}"
            }
        }
    }

    fun retryLxMatches(id: String) {
        if (_kuwo.value.importing != null) return
        val playlist = app.lxPlaylists.find(id) ?: return
        val pending = playlist.songs.filter { !it.isMatched && it.original != null }
        if (pending.isEmpty()) return
        _kuwo.update { it.copy(importing = "正在重新匹配 0/${pending.size}") }
        viewModelScope.launch {
            try {
                val results = app.kuwo.matchEntries(pending.mapNotNull { it.original }) { completed, count ->
                    _kuwo.update { it.copy(importing = "正在重新匹配 $completed/$count") }
                }
                val current = app.lxPlaylists.find(id) ?: return@launch
                app.lxPlaylists.add(current.copy(songs = com.olbyine.music.data.LxPlaylistUpdates.applyMatches(current.songs, pending, results)))
                loadLxPlaylists()
                if (_kuwo.value.collectionId == "lx:$id") {
                    app.lxPlaylists.find(id)?.let { fresh -> _kuwo.update { it.copy(collection = fresh.toCollection()) } }
                }
                val matched = results.count { it.isMatched }
                message.value = "本次匹配 $matched 首 · 仍待匹配 ${results.size - matched} 首"
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                message.value = "重新匹配失败，原曲目已保留"
            } finally {
                _kuwo.update { it.copy(importing = null) }
            }
        }
    }

    fun playKuwo(songs: List<com.olbyine.music.data.KuwoSong>, index: Int, shuffle: Boolean = false) {
        if (songs.isEmpty()) return
        val selected = index.coerceIn(0, songs.lastIndex)
        if (!shuffle && !songs[selected].isMatched) {
            message.value = "这首歌尚未匹配，点击「重新匹配」重试"
            return
        }
        val playable = songs.filter { it.isMatched }
        if (playable.isEmpty()) {
            message.value = "暂无已匹配曲目，请先重新匹配"
            return
        }
        val queue = playable.map { it.toTrack() }
        onlineTracks.value = onlineTracks.value + queue.associateBy(Track::id)
        val start = songs.take(selected).count { it.isMatched }.coerceIn(0, queue.lastIndex)
        if (!shuffle && openPlayerIfCurrent(queue[start])) return
        if (shuffle && !uiState.value.playback.shuffleEnabled) playback.toggleShuffle()
        val key = _kuwo.value.collectionId
        setPlayOrigin(
            if (key.isBlank()) {
                null
            } else {
                val parts = key.split(":")
                PlayOrigin(
                    kind = parts.getOrNull(0) + ":" + parts.getOrNull(1),
                    id = parts.drop(2).joinToString(":"),
                    title = _kuwo.value.collection?.title.orEmpty(),
                    cover = _kuwo.value.collection?.coverUrl,
                )
            },
        )
        playback.playQueue(queue, if (shuffle) queue.indices.random() else start)
        openPlayerForPlayback()
    }

    fun setKuwoQualityWifi(value: String) = settingsRepository.setKuwoQualityWifi(value)

    fun setKuwoQualityMobile(value: String) = settingsRepository.setKuwoQualityMobile(value)

    fun setAutoUpdateCheck(value: Boolean) {
        settingsRepository.setAutoUpdateCheck(value)
        if (value) checkForUpdates()
    }

    fun dismissAppUpdate() {
        _appUpdate.value = null
    }

    fun checkForUpdates(manual: Boolean = false) {
        if (_updateChecking.value) return
        viewModelScope.launch {
            _updateChecking.value = true
            val result = runCatching { app.updateChecker.check() }
            _updateChecking.value = false
            result.onSuccess { update ->
                _appUpdate.value = update
                if (manual) message.value = if (update == null) "已是最新版本" else "发现新版本 ${update.version}"
            }.onFailure { error ->
                if (error is CancellationException) throw error
                if (manual) message.value = "检查更新失败：${error.message ?: "网络不可用"}"
            }
        }
    }

    fun switchNeteaseQuality(value: String) {
        if (com.olbyine.music.data.NetworkState.onCellular()) settingsRepository.setNeteaseQualityMobile(value)
        else settingsRepository.setNeteaseQualityWifi(value)
        if (uiState.value.currentTrack?.id?.startsWith("ncm:") == true) playback.reloadCurrent(value)
        message.value = "已切换为${com.olbyine.music.data.NeteaseClient.QUALITIES.firstOrNull { it.first == value }?.second ?: value}"
    }

    fun switchKuwoQuality(value: String) {
        if (com.olbyine.music.data.NetworkState.onCellular()) settingsRepository.setKuwoQualityMobile(value)
        else settingsRepository.setKuwoQualityWifi(value)
        if (uiState.value.currentTrack?.id?.startsWith("kw:") == true) playback.reloadCurrent(value)
        message.value = "洛雪音质已切换为" + (com.olbyine.music.data.KuwoClient.QUALITIES.firstOrNull { it.first == value }?.second ?: value)
    }

    fun setOutputMode(mode: OutputMode) {
        settingsRepository.setUsbDirectDriver(mode == OutputMode.USB_DRIVER)
        settingsRepository.setFloatOutput(mode == OutputMode.HI_RES)
    }

    fun setUsbVolume(value: Int) = com.olbyine.music.playback.usb.UsbAudioDriver.setVolume(value)

    fun retryUsbDriver() = com.olbyine.music.playback.usb.UsbAudioDriver.retry()

    val appleMusicSettings: StateFlow<AppleMusicSettings> = app.appleMusic.settings

    fun setAppleStorefront(value: String) = app.appleMusic.setStorefront(value)

    suspend fun verifyAppleToken(): String = app.appleMusic.verifyToken().fold(
        onSuccess = { "令牌有效 · 账号地区 ${it.storefront.uppercase()} · 语言 ${it.language}" },
        onFailure = { it.message ?: "验证失败" },
    )

    fun setAppleUserToken(value: String?) {
        app.appleMusic.setUserToken(value)
        message.value = if (value.isNullOrBlank()) "已移除 Apple Music 令牌" else "已保存 Apple Music 令牌"
    }

    private val motionRepository by lazy { MotionArtworkRepository(getApplication(), app.appleMusic) }

    private data class MotionQuery(val title: String, val artist: String, val album: String, val durationMs: Long)

    private data class MotionNow(val mediaId: String?, val title: String, val artist: String, val album: String, val durationMs: Long)

    @OptIn(ExperimentalCoroutinesApi::class)
    val motionArtwork: StateFlow<MotionArtwork?> = combine(
        library.tracks,
        playback.state
            .map { state ->
                // 切歌瞬间播放器里的时长可能还是上一首的，拿去匹配会把对的结果筛掉，所以这里不用（曲库里的歌仍用曲库时长）
                MotionNow(state.currentMediaId, state.currentTitle.orEmpty(), state.currentArtist.orEmpty(), state.currentAlbum.orEmpty(), 0L)
            }
            .distinctUntilChanged(),
        _externalLyrics,
        settingsRepository.settings,
    ) { tracks, now, external, settings ->
        if (!settings.motionCover && !settings.motionBackground) return@combine null
        if (external.visible) {
            external.nowPlaying?.let { MotionQuery(it.title, it.artist, it.album, it.durationMs) }
        } else {
            val fromLibrary = tracks.firstOrNull { it.id == now.mediaId }
            when {
                fromLibrary != null -> MotionQuery(
                    fromLibrary.title,
                    fromLibrary.artist.takeUnless { a -> a == "未知艺术家" }.orEmpty(),
                    fromLibrary.album.takeUnless { a -> a == "未知专辑" }.orEmpty(),
                    fromLibrary.durationMs,
                )
                now.title.isNotBlank() -> MotionQuery(
                    now.title,
                    now.artist.takeUnless { a -> a == "未知艺术家" }.orEmpty(),
                    now.album.takeUnless { a -> a == "未知专辑" }.orEmpty(),
                    now.durationMs,
                )
                else -> null
            }
        }
    }
        .distinctUntilChanged()
        .transformLatest { query ->
            emit(null)
            if (query != null) emit(runCatching { motionRepository.forTrack(query.title, query.artist, query.album, query.durationMs) }.getOrNull())
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), null)

    private val _playlistImport = MutableStateFlow(PlaylistImportUiState())
    val playlistImport: StateFlow<PlaylistImportUiState> = _playlistImport
    private var playlistImportJob: Job? = null

    private val spotify get() = app.spotify

    fun openPlaylistImport(source: PlaylistSource = PlaylistSource.NETEASE) {
        _playlistImport.value = PlaylistImportUiState(
            visible = true,
            source = source,
            spotifyConnected = spotify.connected.value,
            spotifyClientId = spotify.clientId,
        )
        if (source == PlaylistSource.SPOTIFY && spotify.connected.value) loadSpotifyPlaylists()
    }

    fun selectPlaylistSource(source: PlaylistSource) {
        playlistImportJob?.cancel()
        _playlistImport.value = _playlistImport.value.copy(source = source, playlist = null, matches = emptyMap(), message = null, loading = false)
        if (source == PlaylistSource.SPOTIFY && spotify.connected.value && _playlistImport.value.spotifyPlaylists.isEmpty()) loadSpotifyPlaylists()
    }

    fun spotifyLoginUrl(clientId: String): Uri? = try {
        spotify.authorizeUrl(clientId).also { _playlistImport.value = _playlistImport.value.copy(spotifyClientId = clientId.trim(), message = null) }
    } catch (error: IllegalArgumentException) {
        _playlistImport.value = _playlistImport.value.copy(message = error.message)
        null
    }

    fun completeSpotifyLogin(redirect: Uri) {
        viewModelScope.launch {
            try {
                spotify.completeLogin(redirect)
                message.value = "已连接 Spotify"
                openPlaylistImport(PlaylistSource.SPOTIFY)
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                message.value = error.message ?: "Spotify 连接失败"
            }
        }
    }

    fun logoutSpotify() {
        spotify.logout()
        _playlistImport.value = _playlistImport.value.copy(spotifyConnected = false, spotifyPlaylists = emptyList(), playlist = null, matches = emptyMap())
    }

    private fun loadSpotifyPlaylists() {
        playlistImportJob?.cancel()
        _playlistImport.value = _playlistImport.value.copy(loading = true, message = null)
        playlistImportJob = viewModelScope.launch {
            try {
                val lists = spotify.myPlaylists()
                _playlistImport.value = _playlistImport.value.copy(loading = false, spotifyPlaylists = lists, spotifyConnected = true)
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                _playlistImport.value = _playlistImport.value.copy(
                    loading = false,
                    spotifyConnected = spotify.connected.value,
                    message = error.message ?: "读取 Spotify 歌单失败",
                )
            }
        }
    }

    fun fetchNeteasePlaylist(input: String) {
        playlistImportJob?.cancel()
        _playlistImport.value = _playlistImport.value.copy(loading = true, message = null, playlist = null, matches = emptyMap())
        playlistImportJob = viewModelScope.launch {
            try {
                val playlist = when (_playlistImport.value.source) {
                    PlaylistSource.NETEASE -> metadataRepository.neteasePlaylist(input)
                    PlaylistSource.SPOTIFY -> spotify.playlist(input)
                }
                val matches = withContext(Dispatchers.Default) { matchSongs(playlist.songs, uiState.value.tracks) }
                _playlistImport.value = _playlistImport.value.copy(loading = false, playlist = playlist, matches = matches)
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                _playlistImport.value = _playlistImport.value.copy(
                    loading = false,
                    message = error.message?.takeIf { it.isNotBlank() && !it.startsWith("HTTP") } ?: "获取歌单失败，请检查链接与网络",
                )
            }
        }
    }

    fun confirmPlaylistImport() {
        val current = _playlistImport.value
        val playlist = current.playlist ?: return
        val ids = playlist.songs.mapNotNull { current.matches[it.id] }
        if (ids.isEmpty()) {
            _playlistImport.value = current.copy(message = "本地曲库里没有这个歌单的歌曲")
            return
        }
        viewModelScope.launch {
            try {
                library.createPlaylistWithTracks("${current.source.label} · ${playlist.name}".take(80), ids)
                _playlistImport.value = PlaylistImportUiState()
                message.value = "已导入歌单：${ids.distinct().size}/${playlist.songs.size} 首在本地找到"
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                _playlistImport.value = current.copy(message = "创建歌单失败：${error.message ?: "未知错误"}")
            }
        }
    }

    fun dismissPlaylistImport() {
        playlistImportJob?.cancel()
        _playlistImport.value = PlaylistImportUiState()
    }

    private fun matchSongs(songs: List<RemoteSong>, tracks: List<Track>): Map<String, String> {
        fun key(value: String) = OnlineMetadataRepository.normalize(value)
        val version = com.olbyine.music.data.SongVersion
        val byTitle = tracks.groupBy { version.bare(it.title) }
        val result = HashMap<String, String>()
        for (song in songs) {
            val artists = song.artists.map(::key).filter(String::isNotBlank)
            fun artistMatches(track: Track): Boolean {
                val local = key(track.artist)
                return local.isNotBlank() && artists.any { local.contains(it) || it.contains(local) }
            }
            // 先排除不是同一首的（版本不同、时长差太多、歌手不对），再从剩下的里挑最像的
            val best = byTitle[version.bare(song.title)].orEmpty()
                .filter { track ->
                    version.sameRecording(song.title, song.durationMs, track.title, track.durationMs) &&
                        (artists.isEmpty() || track.artist.isBlank() || track.artist == "未知艺术家" || artistMatches(track))
                }
                .maxByOrNull { track ->
                    var score = 0
                    if (key(track.title) == key(song.title)) score += 2
                    if (artistMatches(track)) score += 4
                    if (song.durationMs > 0 && abs(track.durationMs - song.durationMs) < 4_000) score += 1
                    score
                } ?: continue
            result[song.id] = best.id
        }
        return result
    }

    private val externalMonitor by lazy { ExternalMediaMonitor(getApplication()) }
    private var externalJob: Job? = null
    private var externalLyricsJob: Job? = null

    fun openExternalLyrics() {
        val access = externalMonitor.hasAccess()
        _externalLyrics.value = _externalLyrics.value.copy(visible = true, access = access)
        if (!access || externalJob?.isActive == true) return
        if (!externalMonitor.start()) {
            _externalLyrics.value = _externalLyrics.value.copy(access = false)
            return
        }
        externalJob = viewModelScope.launch {
            var lastKey: String? = null
            externalMonitor.state.collect { playing ->
                _externalLyrics.value = _externalLyrics.value.copy(nowPlaying = playing)
                val key = playing?.key
                if (key != lastKey) {
                    lastKey = key
                    loadExternalLyrics(playing)
                    findExternalCover(playing)
                }
            }
        }
    }

    fun refreshExternalAccess() {
        if (!_externalLyrics.value.visible) return
        if (externalMonitor.hasAccess() && externalJob?.isActive != true) openExternalLyrics()
        else _externalLyrics.value = _externalLyrics.value.copy(access = externalMonitor.hasAccess())
    }

    private var externalCoverJob: Job? = null

    private fun findExternalCover(playing: ExternalNowPlaying?) {
        externalCoverJob?.cancel()
        if (playing == null || playing.title.isBlank()) return
        externalCoverJob = viewModelScope.launch {
            delay(1_500)
            val current = _externalLyrics.value
            if (current.nowPlaying?.key != playing.key || current.artworkPath != null) return@launch
            val path = runCatching {
                withContext(Dispatchers.IO) {
                    val candidates = metadataRepository.search(playing.title, playing.artist, playing.album)
                    val best = candidates.firstOrNull { candidate ->
                        candidate.coverUrl != null &&
                            OnlineMetadataRepository.normalize(candidate.title) == OnlineMetadataRepository.normalize(playing.title)
                    } ?: candidates.firstOrNull { it.coverUrl != null } ?: return@withContext null
                    val bytes = metadataRepository.downloadCover(best)
                    val directory = File(getApplication<Application>().cacheDir, "external-covers").apply { mkdirs() }
                    directory.listFiles()?.sortedBy { it.lastModified() }?.dropLast(20)?.forEach { it.delete() }
                    File(directory, "cover-${OnlineMetadataRepository.hash(playing.key)}.jpg").apply { writeBytes(bytes) }.absolutePath
                }
            }.getOrNull() ?: return@launch
            if (_externalLyrics.value.nowPlaying?.key == playing.key) {
                _externalLyrics.value = _externalLyrics.value.copy(fallbackArtworkPath = path, fallbackKey = playing.key)
            }
        }
    }

    fun closeExternalLyrics() {
        externalJob?.cancel()
        externalLyricsJob?.cancel()
        externalCoverJob?.cancel()
        externalMonitor.stop()
        _externalLyrics.value = ExternalLyricsUiState()
    }

    override fun onCleared() {
        if (externalJob != null) externalMonitor.stop()
        // 倒计时跑在这个 ViewModel 里，它没了倒计时也就停了，通知不能留着
        sleepNotifier.release()
        super.onCleared()
    }

    fun externalTogglePlay() = externalMonitor.togglePlay()
    fun externalNext() { externalMonitor.next() }
    fun externalPrevious() { externalMonitor.previous() }
    fun externalSeek(positionMs: Long) { externalMonitor.seekTo(positionMs) }

    private fun loadExternalLyrics(playing: ExternalNowPlaying?) {
        externalLyricsJob?.cancel()
        if (playing == null || playing.title.isBlank()) {
            _externalLyrics.value = _externalLyrics.value.copy(document = LyricsDocument.Empty, searching = false, message = null)
            return
        }
        _externalLyrics.value = _externalLyrics.value.copy(document = LyricsDocument.Empty, searching = true, message = null)
        externalLyricsJob = viewModelScope.launch {
            try {
                val local = uiState.value.tracks.firstOrNull {
                    it.hasLyrics && it.title.equals(playing.title, ignoreCase = true) &&
                        (playing.artist.isBlank() || it.artist.contains(playing.artist.substringBefore('/').trim(), ignoreCase = true))
                }
                val document = if (local != null) {
                    val text = library.lyricsText(local.id)
                    text?.let {
                        withContext(Dispatchers.Default) {
                            LyricsParser.parseBundle(it.lines, it.words, it.translation, it.romanization)
                                .copy(rawTtml = listOfNotNull(it.words, it.lines).firstOrNull { raw -> TTML_ROOT.containsMatchIn(raw) })
                        }
                    }
                } else null
                val resolved = document ?: run {
                    val probe = externalProbeTrack(playing)
                    val candidate = onlineLyricsRepository.quickMatch(probe) ?: return@run null
                    val full = if (candidate.source == "amll-ttml" && candidate.wordLyrics.isBlank()) {
                        onlineLyricsRepository.downloadAmllCandidate(candidate)
                    } else candidate
                    withContext(Dispatchers.Default) {
                        LyricsParser.parseBundle(full.lyrics, full.wordLyrics, full.translationLyrics, full.romanLyrics)
                            .copy(rawTtml = listOf(full.wordLyrics, full.lyrics).firstOrNull { raw -> TTML_ROOT.containsMatchIn(raw) })
                    }
                }
                _externalLyrics.value = _externalLyrics.value.copy(
                    document = resolved?.copy(trackId = playing.key) ?: LyricsDocument.Empty,
                    searching = false,
                    message = if (resolved == null || resolved.lines.isEmpty()) "没有找到这首歌的歌词" else null,
                )
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                _externalLyrics.value = _externalLyrics.value.copy(searching = false, message = "歌词获取失败，请检查网络")
            }
        }
    }

    private fun externalProbeTrack(playing: ExternalNowPlaying) = Track(
        id = "external:${playing.key.hashCode()}",
        uri = "",
        title = playing.title,
        artist = playing.artist,
        album = playing.album,
        durationMs = playing.durationMs,
        displayName = playing.title,
        mimeType = null,
        sizeBytes = 0L,
        coverPath = null,
        lyrics = null,
        wordLyrics = null,
        translationLyrics = null,
        romanLyrics = null,
        lyricsSource = null,
        lyricsFormat = null,
        lyricsConfidence = null,
        lyricsInstrumental = false,
        lyricsLookupAt = 0L,
        lyricsLookupStatus = null,
        favorite = false,
        addedAt = 0L,
    )

    private val metadataRepository = app.onlineMetadata
    private val _metadataMatch = MutableStateFlow(MetadataMatchUiState())
    val metadataMatch: StateFlow<MetadataMatchUiState> = _metadataMatch
    private val _fileTagWrite = MutableStateFlow(FileTagWriteUiState())
    val fileTagWrite: StateFlow<FileTagWriteUiState> = _fileTagWrite
    private var fileTagJob: Job? = null
    private var fileTagTarget: LocalAudioFile? = null
    private var fileTagSourceFile: java.io.File? = null
    private var fileTagTrackUri: String? = null
    private var fileTagWorkDir: java.io.File? = null
    private var fileTagRetainWorkDir = false
    private var fileTagAuthToken = 0L
    private val fileTagRootDir by lazy { java.io.File(app.filesDir, "tag-write") }
    private val fileTagStore by lazy { FileTagWritePendingStore(fileTagRootDir) }
    private val fileTagLog by lazy { FileTagWriteLog(fileTagStore.logFile) }
    private val fileTagStageTrace = ArrayDeque<String>()
    private val fileTagStageLock = Any()
    private var fileTagPending: PendingFileTagWrite? = null
    private var fileTagAwaitingAuthKind: FileTagAuthorizationKind? = null
    private var fileTagLastLaunchedAuthId = 0L
    private var fileTagLaunchingRequest: FileTagAuthorizationRequest? = null

    init {
        restorePendingFileTagWriteOnStart()
    }
    val metadataRevision: StateFlow<Int> = metadataRepository.revision
    private var metadataJob: Job? = null

    private var metadataTarget: Track? = null

    fun matchMetadata(track: Track?, title: String? = null, artist: String? = null) {
        track ?: return
        metadataTarget = track
        metadataJob?.cancel()
        val queryTitle = title ?: track.title
        val queryArtist = artist ?: track.artist.takeUnless { it == "未知艺术家" }.orEmpty()
        _metadataMatch.value = MetadataMatchUiState(
            visible = true,
            trackId = track.id,
            queryTitle = queryTitle,
            queryArtist = queryArtist,
            searching = true,
        )
        metadataJob = viewModelScope.launch {
            val results = runCatching { metadataRepository.search(queryTitle, queryArtist, track.album) }
            _metadataMatch.value = _metadataMatch.value.copy(
                searching = false,
                candidates = results.getOrDefault(emptyList()),
                message = when {
                    results.isFailure -> "网络不可用，请稍后重试"
                    results.getOrThrow().isEmpty() -> "三个平台都没有找到匹配结果，试试修改关键词"
                    else -> null
                },
            )
        }
    }

    fun applyMetadata(candidate: MetadataCandidate, cover: Boolean, text: Boolean, details: Boolean) {
        val state = _metadataMatch.value
        val libraryTrack = uiState.value.tracks.firstOrNull { it.id == state.trackId }
        val track = libraryTrack ?: metadataTarget?.takeIf { it.id == state.trackId } ?: return
        @Suppress("NAME_SHADOWING") val text = text && libraryTrack != null
        @Suppress("NAME_SHADOWING") val cover = cover && libraryTrack != null
        metadataJob?.cancel()
        _metadataMatch.value = state.copy(applying = true, message = null)
        metadataJob = viewModelScope.launch {
            val errors = mutableListOf<String>()
            if (text) {
                runCatching { library.updateMetadata(track.id, candidate.title, candidate.artist, candidate.album, edited = true) }
                    .onFailure { errors += "信息" }
            }
            if (cover) {
                try {
                    library.setCover(track.id, metadataRepository.downloadCover(candidate), edited = true)
                } catch (error: Throwable) {
                    if (error is CancellationException) throw error
                    errors += "封面"
                }
            }
            if (details) {
                try {
                    metadataRepository.applyDetails(
                        candidate,
                        localArtist = if (text) candidate.artist else track.artist,
                        localAlbum = if (text) candidate.album else track.album,
                    )
                } catch (error: Throwable) {
                    if (error is CancellationException) throw error
                    errors += "歌手/专辑资料"
                }
            }
            _metadataMatch.value = MetadataMatchUiState()
            message.value = if (errors.isEmpty()) "已从${candidate.source.label}更新" else "部分内容更新失败：${errors.joinToString("、")}"
        }
    }

    fun openBatchTags(ids: Collection<String>) {
        val chosen = uiState.value.tracks.filter { it.id in ids }
        if (chosen.isEmpty()) { showMessage("没有选中可编辑的本地歌曲"); return }
        _batchTag.update { it.copy(visible = true, loading = true, report = null, undoReport = null, message = "正在读取 ${chosen.size} 首歌曲的标签…", preview = null) }
        viewModelScope.launch {
            val items = ArrayList<com.olbyine.music.data.BatchTagItem>()
            val skipped = ArrayList<String>()
            withContext(Dispatchers.IO) {
                chosen.forEach { track ->
                    val local = runCatching { LocalFileTagStorage.resolve(app, track.uri) }.getOrNull()
                    val file = local?.file?.takeIf { it.isFile && it.canRead() && it.canWrite() }
                    if (file == null) { skipped += "${track.title}（非可直写文件路径，请用单曲「写入文件标签」走授权）"; return@forEach }
                    val snap = runCatching { AudioFileTagWriter.read(file) }.getOrNull()
                    if (snap == null) { skipped += "${track.title}（${file.name}：格式不支持或读取失败）"; return@forEach }
                    items += com.olbyine.music.data.BatchTagItem(track.id, file, file.name, snap)
                }
            }
            batchTagItems = items
            batchTagMatches = emptyMap()
            val preview = com.olbyine.music.data.BatchTagEngine.preview(items)
            _batchTag.update { it.copy(loading = false, preview = preview, canUndo = batchTagUndo.isNotEmpty(),
                message = buildString {
                    append("可批量处理 ${items.size} 首；不支持的已跳过 ${skipped.size} 首")
                    if (skipped.isNotEmpty()) append("：").append(skipped.take(3).joinToString("；")).append(if (skipped.size > 3) "…" else "")
                }) }
        }
    }

    fun updateBatchCommon(album: String? = null, artist: String? = null, year: String? = null, genre: String? = null) {
        _batchTag.update { st ->
            val next = st.copy(commonAlbum = album ?: st.commonAlbum, commonArtist = artist ?: st.commonArtist, commonYear = year ?: st.commonYear, commonGenre = genre ?: st.commonGenre)
            next.copy(preview = com.olbyine.music.data.BatchTagEngine.preview(batchTagItems, batchTagCommon(next), batchTagMatches))
        }
    }

    private fun batchTagCommon(st: BatchTagUiState = _batchTag.value) = com.olbyine.music.data.BatchTagCommon(
        album = st.commonAlbum.trim(), artist = st.commonArtist.trim(), year = st.commonYear.toIntOrNull() ?: 0, genre = st.commonGenre.trim(),
    )

    fun scrapeBatchTags() {
        if (batchTagItems.isEmpty()) return
        _batchTag.update { it.copy(scraping = true, failedScrape = emptyList(), message = "正在逐首在线刮削 ${batchTagItems.size} 首（每首 6 秒超时，失败会列在结果里，可再次点批量刮削重试）…") }
        viewModelScope.launch {
            val matches = java.util.concurrent.ConcurrentHashMap<String, com.olbyine.music.data.AudioFileTagValues>()
            val failed = java.util.concurrent.CopyOnWriteArrayList<String>()
            coroutineScope {
                batchTagItems.forEach { item ->
                    launch(Dispatchers.IO) {
                        val old = item.snapshot
                        val title = old.title.trim().takeIf { it.isNotBlank() && !com.olbyine.music.data.FileTagGuard.isGarbageName(it) && !com.olbyine.music.data.FileTagGuard.isFileNameLike(it, item.fileName) }
                        if (title == null) { failed += "${item.fileName}（文件内无有效歌名，不拿乱码名匹配）"; return@launch }
                        val list = runCatching { withTimeoutOrNull(6_000L) { metadataRepository.search(title, old.artist, old.album) } }.getOrNull().orEmpty()
                        val cand = list.firstOrNull { cand ->
                            val a = com.olbyine.music.data.OnlineMetadataRepository.normalize(cand.title)
                            val b = com.olbyine.music.data.OnlineMetadataRepository.normalize(title)
                            a.isNotBlank() && (a == b || a.contains(b) || b.contains(a))
                        }
                        if (cand == null) { failed += "${item.fileName}（未匹配到同一首）"; return@launch }
                        val cover = runCatching { withTimeoutOrNull(4_000L) { metadataRepository.downloadCover(cand) } }.getOrNull()
                        matches[item.id] = com.olbyine.music.data.AudioFileTagValues(
                            title = cand.title, artist = cand.artist, album = cand.album,
                            year = Regex("\\d{4}").find(cand.releaseDate.orEmpty())?.value?.toIntOrNull() ?: 0,
                            genre = cand.genre.orEmpty(), cover = cover,
                        )
                    }
                }
            }
            batchTagMatches = matches.toMap()
            val preview = com.olbyine.music.data.BatchTagEngine.preview(batchTagItems, batchTagCommon(), batchTagMatches)
            _batchTag.update { it.copy(scraping = false, preview = preview, failedScrape = failed.toList(),
                message = "刮削完成：命中 ${matches.size}/${batchTagItems.size} 首；失败 ${failed.size} 首${if (failed.isEmpty()) "" else "（清单在下方，可再点批量刮削重试）"}") }
        }
    }

    fun applyBatchTags(renameByTags: Boolean = false) {
        val st = _batchTag.value
        if (st.loading || st.scraping) return
        val preview = st.preview ?: return
        val items = batchTagItems.toList()
        val matches = batchTagMatches.toMap()
        val common = batchTagCommon(st)
        val curSettings = settingsRepository.settings.value
        val cfg = com.olbyine.music.data.DownloadFileNameConfig(curSettings.downloadFileNameModules, curSettings.downloadFileNameSeparator)
        _batchTag.update { it.copy(loading = true, message = "正在批量写入，写前逐首保存原标签快照…") }
        viewModelScope.launch {
            val snaps = ArrayList<com.olbyine.music.data.BatchUndoSnapshot>()
            val report = withContext(Dispatchers.IO) {
                com.olbyine.music.data.BatchTagEngine.apply(
                    items, preview, common, matches,
                    renameByTags = renameByTags, fileNameConfig = cfg, extension = "", onSnapshot = { snaps += it },
                )
            }
            if (snaps.isNotEmpty()) batchTagUndo = snaps
            _batchTag.update { it.copy(loading = false, report = report, canUndo = batchTagUndo.isNotEmpty(),
                message = "批量写入完成：成功 ${report.okCount} 首，失败 ${report.failed} 首，跳过 ${report.skipped.size} 首") }
        }
    }

    fun undoLastBatchTags() {
        if (_batchTag.value.loading) return
        if (batchTagUndo.isEmpty()) { _batchTag.update { it.copy(message = "没有可撤销的批量写入") }; return }
        val snaps = batchTagUndo.toList()
        _batchTag.update { it.copy(loading = true, message = "正在恢复最近一次批量写入的原标签/封面/歌词…") }
        viewModelScope.launch {
            val report = withContext(Dispatchers.IO) { com.olbyine.music.data.BatchTagEngine.undo(snaps) }
            _batchTag.update { it.copy(loading = false, undoReport = report, canUndo = false, message = "撤销完成：恢复 ${report.okCount} 首，失败 ${report.failed} 首") }
            if (report.failed == 0) batchTagUndo = emptyList()
        }
    }

    fun closeBatchTags() { _batchTag.update { it.copy(visible = false) } }

    fun openFileTagWrite(track: Track?) {
        openFileTagWriteInternal(track)
    }

    fun writeMetadataCandidateToFile(candidate: MetadataCandidate) {
        val state = _metadataMatch.value
        val track = uiState.value.tracks.firstOrNull { it.id == state.trackId }
            ?: metadataTarget?.takeIf { it.id == state.trackId }
            ?: return
        openFileTagWriteInternal(
            track = track,
            titleOverride = candidate.title,
            artistOverride = candidate.artist,
            albumOverride = candidate.album,
            albumArtistOverride = candidate.artist,
            yearOverride = candidate.releaseDate?.let { Regex("\\d{4}").find(it)?.value?.toIntOrNull() },
            coverLoader = { metadataRepository.downloadCover(candidate) },
        )
    }

    fun writeLyricsCandidateToFile(candidate: LyricsCandidate) {
        val state = onlineLyrics.value
        val track = lyricsTrack(state.trackId) ?: return
        openFileTagWriteInternal(
            track = track,
            lyricsOverrideProvider = {
                val resolved = if (candidate.source == "amll-ttml" && candidate.lyrics.isBlank() && candidate.wordLyrics.isBlank()) {
                    onlineLyricsRepository.downloadAmllCandidate(candidate)
                } else candidate
                candidateToLrc(resolved)
            },
        )
    }

    private fun candidateToLrc(candidate: LyricsCandidate): String {
        val raw = candidate.lyrics.trim()
        if (Regex("\\[\\d{1,2}:\\d{2}(?:[.:]\\d{1,3})?]").containsMatchIn(raw)) return raw
        val doc = LyricsParser.parseBundle(candidate.lyrics, candidate.wordLyrics, candidate.translationLyrics, candidate.romanLyrics)
        if (doc.isSynchronized && doc.lines.isNotEmpty()) {
            return doc.lines.joinToString("\n") { line ->
                val time = "[%02d:%02d.%02d]".format(line.startMs / 60000, (line.startMs % 60000) / 1000, (line.startMs % 1000) / 10)
                buildString {
                    append(time).append(line.text.trim())
                    line.translation?.takeIf(String::isNotBlank)?.let { append("\n").append(time).append(it.trim()) }
                }
            }
        }
        return raw.ifBlank { candidate.wordLyrics.trim() }.ifBlank { doc.lines.joinToString("\n") { it.text.trim() } }
    }

    private fun trackLyricsForWrite(track: Track): String {
        val raw = track.lyrics?.trim().orEmpty()
        if (raw.isNotBlank() && Regex("\\[\\d{1,2}:\\d{2}(?:[.:]\\d{1,3})?]").containsMatchIn(raw)) return raw
        val doc = LyricsParser.parseBundle(track.lyrics, track.wordLyrics, track.translationLyrics, track.romanLyrics)
        if (doc.isSynchronized && doc.lines.isNotEmpty()) {
            return doc.lines.joinToString("\n") { line ->
                val time = "[%02d:%02d.%02d]".format(line.startMs / 60000, (line.startMs % 60000) / 1000, (line.startMs % 1000) / 10)
                buildString {
                    append(time).append(line.text.trim())
                    line.translation?.takeIf(String::isNotBlank)?.let { append("\n").append(time).append(it.trim()) }
                }
            }
        }
        return raw.ifBlank { doc.lines.joinToString("\n") { it.text.trim() } }
    }

private fun buildFileTagFieldRows(
        old: AudioFileTagSnapshot,
        values: AudioFileTagValues,
        fileName: String = "",
    ): List<FileTagFieldRow> {
        val fields = ArrayList<FileTagFieldRow>()
        fun add(label: String, oldValue: String, newValue: String) {
            val n = newValue.trim()
            if (n.isBlank() || n == oldValue.trim()) return
            // T19 防破坏：任何可疑新值都不进入“待写入字段”列表
            if (com.olbyine.music.data.FileTagGuard.suspiciousReplacement(label, oldValue, n, fileName) != null) return
            fields += FileTagFieldRow(label, oldValue.ifBlank { "（空）" }, n)
        }
        add("歌名", old.title, values.title)
        add("歌手", old.artist, values.artist)
        add("专辑", old.album, values.album)
        add("专辑艺人", old.albumArtist, values.albumArtist)
        add("作曲", old.composer, values.composer)
        add("作词", old.lyricist, values.lyricist)
        add("流派", old.genre, values.genre)
        if (values.trackNumber > 0) add("曲号", old.trackNumber.takeIf { it > 0 }?.toString().orEmpty(), values.trackNumber.toString())
        if (values.trackTotal > 0) add("总曲号", old.trackTotal.takeIf { it > 0 }?.toString().orEmpty(), values.trackTotal.toString())
        if (values.discNumber > 0) add("碟号", old.discNumber.takeIf { it > 0 }?.toString().orEmpty(), values.discNumber.toString())
        if (values.year > 0) add("年份", old.year.takeIf { it > 0 }?.toString().orEmpty(), values.year.toString())
        values.cover?.takeIf { it.isNotEmpty() }?.let { cover ->
            val same = old.coverBytes == cover.size && old.coverDigest.isNotBlank() && old.coverData?.contentEquals(cover) == true
            if (!same) fields += FileTagFieldRow(
                "封面",
                if (old.coverBytes > 0) "已有（${old.coverBytes / 1024} KB）" else "无",
                "嵌入新封面（${cover.size / 1024} KB）",
            )
        }
        values.lyrics.takeIf { it.isNotBlank() }?.let { lyrics ->
            if (lyrics.trim() != old.lyrics.trim()) fields += FileTagFieldRow(
                "歌词",
                if (old.lyrics.isNotBlank()) "已有（${old.lyrics.length} 字，${if (old.timedLyrics) "带时间轴" else "无时间轴"}）" else "无",
                "写入（${lyrics.length} 字，${if (Regex("\\[\\d{1,2}:\\d{2}").containsMatchIn(lyrics)) "带时间轴 LRC" else "纯文本"}）",
            )
        }
        return fields
    }

    fun editFileTagValues(next: AudioFileTagValues) {
        val st = _fileTagWrite.value
        val old = st.oldSnapshot ?: return
        val fileName = st.filePath.substringAfterLast('/')
        val warnings = ArrayList<String>()
        fun guard(label: String, oldV: String, newV: String): String {
            val why = com.olbyine.music.data.FileTagGuard.suspiciousReplacement(label, oldV, newV, fileName)
            if (why != null) { warnings += "$label 新值「$newV」可疑：$why；未采用"; return oldV }
            return newV
        }
        val clean = next.copy(
            title = guard("歌名", old.title, next.title),
            artist = guard("歌手", old.artist, next.artist),
            album = guard("专辑", old.album, next.album),
            albumArtist = guard("专辑艺人", old.albumArtist, next.albumArtist),
            composer = guard("作曲", old.composer, next.composer),
            lyricist = guard("作词", old.lyricist, next.lyricist),
            genre = guard("流派", old.genre, next.genre),
        )
        val fields = buildFileTagFieldRows(old, clean, fileName)
        val suggested = buildSuggestedTagFileName(clean, st.format)
        val warning = (st.guardWarning.lines().filter { it.isNotBlank() } + warnings).distinct().joinToString("\n")
        _fileTagWrite.update {
            it.copy(values = clean, fields = fields, guardWarning = warning, suggestedFileName = suggested,
                error = if (fields.isEmpty()) "没有需要写入的改动" else it.error)
        }
    }

    private fun buildSuggestedTagFileName(values: AudioFileTagValues, format: String): String {
        val curSettings = settingsRepository.settings.value
        val cfg = com.olbyine.music.data.DownloadFileNameConfig(curSettings.downloadFileNameModules, curSettings.downloadFileNameSeparator).normalized()
        val st = _fileTagWrite.value
        val ext = st.filePath.substringAfterLast('.', format).ifBlank { format }
        return runCatching {
            com.olbyine.music.data.DownloadFileNameFormat.buildFileName(
                com.olbyine.music.data.DownloadFileNameFormat.Fields(title = values.title, artist = values.artist, album = values.album,
                    albumArtist = values.albumArtist, year = values.year, trackNumber = values.trackNumber),
                cfg.modules, cfg.separator, ext,
            )
        }.getOrDefault("")
    }

    fun scrapeFileTags() {
        val st = _fileTagWrite.value
        val old = st.oldSnapshot ?: return
        val values = st.values ?: return
        val fileName = st.filePath.substringAfterLast('/')
        val queryTitle = values.title.trim().takeIf { it.isNotBlank() && com.olbyine.music.data.FileTagGuard.suspiciousReplacement("歌名", old.title, it, fileName) == null }
            ?: old.title.trim().takeIf { it.isNotBlank() && !com.olbyine.music.data.FileTagGuard.isGarbageName(it) }
        if (queryTitle == null) {
            _fileTagWrite.update { it.copy(scrapeMessage = "文件内没有可用歌名（乱码文件名不作歌名），请先手动填写或按文件名解析") }
            return
        }
        _fileTagWrite.update { it.copy(scraping = true, scrapeMessage = "正在按「$queryTitle」搜索候选…", scrapeCandidates = emptyList()) }
        viewModelScope.launch {
            val result = runCatching { withTimeoutOrNull(12_000) { metadataRepository.search(queryTitle, values.artist, values.album) } }.getOrNull().orEmpty()
            _fileTagWrite.update {
                it.copy(scraping = false, scrapeCandidates = result,
                    scrapeMessage = if (result.isEmpty()) "没有匹配到候选，可继续手动编辑" else "找到 ${result.size} 个候选，请勾选字段后应用")
            }
        }
    }

    fun applyFileTagCandidate(candidate: MetadataCandidate, cover: Boolean, text: Boolean, details: Boolean) {
        val st = _fileTagWrite.value
        val old = st.oldSnapshot ?: return
        val v = st.values ?: return
        var next = v
        if (text) next = next.copy(title = candidate.title.ifBlank { next.title }, artist = candidate.artist.ifBlank { next.artist }, album = candidate.album.ifBlank { next.album })
        if (details) {
            val year = Regex("\\d{4}").find(candidate.releaseDate.orEmpty())?.value?.toIntOrNull()
            if (year != null && year > 0) next = next.copy(year = year)
            if (!candidate.genre.isNullOrBlank()) next = next.copy(genre = candidate.genre)
        }
        _fileTagWrite.update { it.copy(values = next) }
        editFileTagValues(next)
        if (cover) {
            viewModelScope.launch {
                val bytes = runCatching { withTimeoutOrNull(10_000) { metadataRepository.downloadCover(candidate) } }.getOrNull()
                if (bytes != null && bytes.isNotEmpty()) {
                    _fileTagWrite.update { it.copy(values = (it.values ?: next).copy(cover = bytes)) }
                    editFileTagValues((_fileTagWrite.value.values ?: next).copy(cover = bytes))
                } else {
                    _fileTagWrite.update { it.copy(scrapeMessage = "封面下载失败，文字字段仍可写入") }
                }
            }
        }
    }

    fun renameFileTagBySuggested() {
        val st = _fileTagWrite.value
        val suggested = st.suggestedFileName.trim()
        if (suggested.isBlank()) { _fileTagWrite.update { it.copy(guardWarning = "没有可用标签，无法生成建议文件名") }; return }
        val srcFile = fileTagSourceFile
        val uri = fileTagTrackUri
        viewModelScope.launch {
            val ok = runCatching {
                withContext(Dispatchers.IO) {
                    when {
                        srcFile != null && srcFile.isFile -> {
                            val dest = File(srcFile.parentFile, suggested)
                            if (srcFile.name == suggested) return@withContext true
                            if (dest.exists()) return@withContext false
                            srcFile.renameTo(dest).also { if (it) { fileTagSourceFile = dest; fileTagTarget = fileTagTarget?.copy(file = dest, displayPath = dest.absolutePath, displayName = suggested) } }
                        }
                        uri != null -> {
                            val renamed = DocumentsContract.renameDocument(app.contentResolver, Uri.parse(uri), suggested)
                            if (renamed != null) { fileTagTrackUri = renamed.toString(); true } else false
                        }
                        else -> false
                    }
                }
            }.getOrDefault(false)
            _fileTagWrite.update {
                it.copy(
                    filePath = if (ok) it.filePath.substringBeforeLast('/') + "/" + suggested else it.filePath,
                    guardWarning = if (ok) "已按建议文件名重命名为：$suggested" else "重命名失败（可能已存在同名文件或无存储权限），原文件未改动",
                )
            }
        }
    }

    private fun resetFileTagStageTrace() {
        synchronized(fileTagStageLock) { fileTagStageTrace.clear() }
    }

    private fun recentFileTagStageTrace(maxLines: Int = 12): String =
        synchronized(fileTagStageLock) { fileTagStageTrace.takeLast(maxLines).joinToString("\n") }

    private fun logFileTagStage(stage: String, detail: String = ""): String {
        val line = fileTagLog.append(stage, detail)
        synchronized(fileTagStageLock) {
            fileTagStageTrace.addLast(line)
            while (fileTagStageTrace.size > 60) fileTagStageTrace.removeFirst()
        }
        val trace = recentFileTagStageTrace(20)
        _fileTagWrite.update { it.copy(stageLog = trace) }
        return line
    }

    private fun clearPendingMemoryOnly() {
        fileTagPending = null
        fileTagAwaitingAuthKind = null
        fileTagTarget = null
        fileTagTrackUri = null
        fileTagSourceFile = null
    }

    private fun cleanupFileTagSession(deleteFiles: Boolean = true) {
        fileTagAuthToken++
        val pending = fileTagPending
        val currentWorkDir = fileTagWorkDir
        val keepBackup = fileTagRetainWorkDir
        fileTagPending = null
        fileTagAwaitingAuthKind = null
        fileTagTarget = null
        fileTagTrackUri = null
        fileTagSourceFile = null
        runCatching { fileTagStore.clear() }
        val dirs = listOfNotNull(currentWorkDir, pending?.workDirPath?.takeIf { it.isNotBlank() }?.let { File(it) })
            .distinctBy { it.absolutePath }
        dirs.forEach { dir ->
            val keepThisDir = !deleteFiles || (keepBackup && currentWorkDir?.absolutePath == dir.absolutePath)
            if (!keepThisDir) LocalFileTagStorage.cleanupWorkDir(dir)
        }
        fileTagWorkDir = null
        fileTagRetainWorkDir = false
        logFileTagStage(
            FileTagWriteMessages.STAGE_CLEANUP,
            if (!deleteFiles || keepBackup) "保留备份目录：${currentWorkDir?.absolutePath ?: "无"}" else "已清理 App 私有临时文件与待写状态",
        )
    }

    private fun restorePendingFileTagWriteOnStart() {
        val pending = runCatching { fileTagStore.load() }.getOrNull() ?: return
        val workDir = File(pending.workDirPath)
        val temp = File(pending.tempFilePath)
        val backup = File(pending.backupFilePath)
        if (!workDir.exists() && !temp.exists() && !backup.exists()) {
            runCatching { fileTagStore.clear() }
            return
        }
        fileTagPending = pending
        fileTagWorkDir = workDir
        fileTagTrackUri = pending.trackUri
        fileTagAwaitingAuthKind = pending.authKind?.let { raw ->
            runCatching { FileTagAuthorizationKind.valueOf(raw) }.getOrNull()
        }
        logFileTagStage(
            FileTagWriteMessages.STAGE_RESTORE_STATE,
            "检测到进程重启后遗留的待写任务 id=${pending.id}；临时文件=${temp.exists()}（${temp.length()}B），备份=${backup.exists()}（${backup.length()}B），授权状态=${pending.authKind ?: "未申请"}",
        )
        val values = pending.values
        val fields = buildFileTagFieldRows(pending.old, values)
        _fileTagWrite.value = FileTagWriteUiState(
            visible = true,
            loading = false,
            writing = false,
            waitingAuthorization = false,
            authorizationRequest = null,
            trackId = pending.trackId,
            trackTitle = pending.trackTitle,
            filePath = pending.displayPath,
            format = pending.format,
            supported = true,
            error = "已恢复上次未完成的写入任务（临时文件与备份已保留）；如系统授权弹窗已返回会自动继续，否则点“确认写入”继续授权。",
            oldSnapshot = pending.old,
            values = values,
            fields = fields,
            hasNewCover = values.cover != null && pending.options.writeCover,
            hasNewLyrics = values.lyrics.isNotBlank() && pending.options.writeLyrics,
            overwriteTags = pending.options.overwriteTags,
            overwriteCover = pending.options.overwriteCover,
            overwriteLyrics = pending.options.overwriteLyrics,
            stageLog = recentFileTagStageTrace(20),
        )
    }

    private fun openFileTagWriteInternal(
        track: Track?,
        titleOverride: String? = null,
        artistOverride: String? = null,
        albumOverride: String? = null,
        albumArtistOverride: String? = null,
        trackNumberOverride: Int? = null,
        yearOverride: Int? = null,
        coverLoader: (suspend () -> ByteArray)? = null,
        lyricsOverrideProvider: (suspend () -> String)? = null,
    ) {
        track ?: return
        fileTagJob?.cancel()
        val hadPending = fileTagPending != null || runCatching { fileTagStore.stateFile.exists() }.getOrDefault(false)
        cleanupFileTagSession(deleteFiles = true)
        resetFileTagStageTrace()
        _fileTagWrite.value = FileTagWriteUiState(
            visible = true,
            loading = true,
            trackId = track.id,
            trackTitle = track.title,
            filePath = track.uri,
        )
        if (hadPending) {
            logFileTagStage(FileTagWriteMessages.STAGE_CONFIRM, "打开新的写入任务，已丢弃未完成的旧待写任务")
        }
        fileTagTrackUri = track.uri
        fileTagJob = viewModelScope.launch {
            try {
                val workDir = withContext(Dispatchers.IO) {
                    LocalFileTagStorage.createWorkDir(app).also { dir ->
                        fileTagWorkDir = dir
                    }
                }
                val local = withContext(Dispatchers.IO) { LocalFileTagStorage.resolve(app, track.uri) }
                val sourceFile = withContext(Dispatchers.IO) {
                    LocalFileTagStorage.readableSource(app, local, workDir)
                }
                if (sourceFile == null) {
                    logFileTagStage(
                        FileTagWriteMessages.STAGE_READ_SOURCE,
                        "读取原文件失败：${local.reason ?: "无法得到可读源文件"}",
                    )
                    _fileTagWrite.value = _fileTagWrite.value.copy(
                        loading = false,
                        filePath = local.displayPath,
                        error = local.reason ?: "读取本地文件失败，原文件未改动",
                        stageLog = recentFileTagStageTrace(20),
                    )
                    return@launch
                }
                fileTagSourceFile = sourceFile
                val extension = local.displayName.substringAfterLast('.', "")
                    .ifBlank { sourceFile.extension }
                val format = withContext(Dispatchers.IO) { AudioFileTagWriter.detectFormat(sourceFile, extension) }
                val supported = AudioFileTagWriter.isSupported(format)
                if (!supported) {
                    val reason = when (format) {
                        "ogg" -> "OGG/Opus 暂不支持写入标签（不会修改原文件）"
                        "aiff" -> "AIFF 暂不支持写入标签（不会修改原文件）"
                        else -> "格式 ${format.ifBlank { "未知" }} 暂不支持写入标签（不会修改原文件）"
                    }
                    logFileTagStage(FileTagWriteMessages.STAGE_READ_SOURCE, "格式不支持：$reason")
                    _fileTagWrite.value = _fileTagWrite.value.copy(
                        loading = false,
                        filePath = local.displayPath,
                        format = format,
                        supported = false,
                        error = reason,
                        stageLog = recentFileTagStageTrace(20),
                    )
                    return@launch
                }
                val old = withContext(Dispatchers.IO) { AudioFileTagWriter.read(sourceFile) }
                if (old == null) {
                    logFileTagStage(FileTagWriteMessages.STAGE_READ_SOURCE, "无法解析原文件标签")
                    _fileTagWrite.value = _fileTagWrite.value.copy(
                        loading = false,
                        filePath = local.displayPath,
                        format = format,
                        error = "读取当前文件标签失败，原文件未改动",
                        stageLog = recentFileTagStageTrace(20),
                    )
                    return@launch
                }
                val fileName = sourceFile.name.ifBlank { local.displayName }
                val warnings = ArrayList<String>()
                val explicitTitle = titleOverride?.trim()?.takeIf { it.isNotBlank() }
                val trackTitleLooksBad = track.title.isNotBlank() &&
                    com.olbyine.music.data.FileTagGuard.suspiciousReplacement("歌名", old.title, track.title, fileName) != null
                if (trackTitleLooksBad) {
                    warnings += "曲库当前标题「${track.title}」像乱码/文件名，不采用；已改用文件内已有标签" +
                        if (old.title.isNotBlank()) "「${old.title}」" else "（文件内无有效歌名）"
                }
                val oldTitle = old.title.trim().takeIf { it.isNotBlank() && !com.olbyine.music.data.FileTagGuard.isGarbageName(it) && !com.olbyine.music.data.FileTagGuard.isFileNameLike(it, fileName) }
                val oldArtist = old.artist.trim().takeIf { it.isNotBlank() && !com.olbyine.music.data.FileTagGuard.isGarbageName(it) }
                val oldAlbum = old.album.trim().takeIf { it.isNotBlank() && !com.olbyine.music.data.FileTagGuard.isGarbageName(it) }
                val seedTitle = explicitTitle ?: oldTitle
                    ?: track.title.trim().takeIf { it.isNotBlank() && !trackTitleLooksBad && it != "未知歌曲" }
                val seedArtist = artistOverride?.trim()?.takeIf { it.isNotBlank() } ?: oldArtist ?: track.artist.trim().takeIf { it.isNotBlank() && it != "未知艺术家" }.orEmpty()
                var matched: MetadataCandidate? = null
                if (titleOverride == null && seedTitle != null) {
                    matched = runCatching {
                        withTimeoutOrNull(6_000) { metadataRepository.search(seedTitle, seedArtist, "") }
                    }.getOrNull()?.firstOrNull { cand ->
                        val ct = OnlineMetadataRepository.normalize(cand.title)
                        val wanted = OnlineMetadataRepository.normalize(seedTitle)
                        ct.isNotBlank() && wanted.isNotBlank() && (ct == wanted || ct.contains(wanted) || wanted.contains(ct))
                    }
                }
                val pickTitle = explicitTitle ?: oldTitle ?: matched?.title?.trim()?.takeIf { it.isNotBlank() } ?: seedTitle.orEmpty()
                val pickArtist = artistOverride?.trim()?.takeIf { it.isNotBlank() } ?: oldArtist ?: matched?.artist?.trim()?.takeIf { it.isNotBlank() && oldArtist == null && track.artist.isBlank() } ?: seedArtist
                val pickAlbum = albumOverride?.trim()?.takeIf { it.isNotBlank() } ?: oldAlbum ?: matched?.album?.trim().orEmpty()
                fun safeText(label: String, oldValue: String, proposed: String): String {
                    val p = proposed.trim()
                    if (p.isBlank()) return oldValue.trim()
                    val why = com.olbyine.music.data.FileTagGuard.suspiciousReplacement(label, oldValue, p, fileName)
                    if (why != null) {
                        warnings += "$label 新值「$p」可疑：$why；已按防破坏护栏保留旧值"
                        return oldValue.trim()
                    }
                    return p
                }
                val safeTitle = safeText("歌名", old.title, pickTitle)
                val safeArtist = safeText("歌手", old.artist, pickArtist)
                val safeAlbum = safeText("专辑", old.album, pickAlbum)
                val safeAlbumArtist = safeText("专辑艺人", old.albumArtist, albumArtistOverride?.trim() ?: old.albumArtist.ifBlank { safeArtist })
                val newCover = runCatching {
                    coverLoader?.invoke() ?: track.coverPath?.let { path -> File(path).takeIf { it.isFile }?.readBytes() }
                }.getOrNull()?.takeIf { it.isNotEmpty() }
                val newLyrics = runCatching {
                    lyricsOverrideProvider?.invoke() ?: trackLyricsForWrite(track)
                }.getOrDefault("").trim()
                val values = AudioFileTagValues(
                    title = safeTitle,
                    artist = safeArtist,
                    album = safeAlbum,
                    albumArtist = safeAlbumArtist,
                    trackNumber = trackNumberOverride?.takeIf { it > 0 } ?: old.trackNumber.takeIf { it > 0 } ?: track.trackNumber,
                    year = yearOverride?.takeIf { it > 0 } ?: old.year.takeIf { it > 0 } ?: track.year,
                    cover = newCover,
                    lyrics = newLyrics,
                    composer = old.composer,
                    lyricist = old.lyricist,
                    genre = old.genre,
                    trackTotal = old.trackTotal,
                    discNumber = old.discNumber,
                )
                val fields = buildFileTagFieldRows(old, values, fileName)
                val suggestedExt = local.displayName.substringAfterLast('.', format).ifBlank { format }
                val curSettings = settingsRepository.settings.value
                val nameCfg = com.olbyine.music.data.DownloadFileNameConfig(curSettings.downloadFileNameModules, curSettings.downloadFileNameSeparator).normalized()
                val suggestedName = runCatching {
                    com.olbyine.music.data.DownloadFileNameFormat.buildFileName(
                        com.olbyine.music.data.DownloadFileNameFormat.Fields(
                            title = safeTitle,
                            artist = safeArtist,
                            album = safeAlbum,
                            albumArtist = safeAlbumArtist,
                            year = values.year,
                            trackNumber = values.trackNumber,
                        ),
                        nameCfg.modules, nameCfg.separator, suggestedExt,
                    )
                }.getOrDefault("")
                val guardWarning = warnings.distinct().joinToString("\n")
                fileTagTarget = local
                logFileTagStage(
                    FileTagWriteMessages.STAGE_READ_SOURCE,
                    "已读取原文件标签：格式=$format，路径=${local.displayPath}，可直写=${local.directWritable}，字段数=${fields.size}" +
                        if (guardWarning.isNotBlank()) "，护栏拦截=${warnings.size}项，默认不覆盖" else "",
                )
                _fileTagWrite.value = _fileTagWrite.value.copy(
                    loading = false,
                    filePath = local.displayPath,
                    format = format,
                    supported = true,
                    oldSnapshot = old,
                    values = values,
                    fields = fields,
                    hasNewCover = newCover != null,
                    hasNewLyrics = newLyrics.isNotBlank(),
                    overwriteTags = guardWarning.isBlank(),
                    overwriteCover = guardWarning.isBlank(),
                    overwriteLyrics = guardWarning.isBlank(),
                    guardWarning = guardWarning,
                    suggestedFileName = suggestedName,
                    error = when {
                        local.reason != null -> local.reason
                        fields.isEmpty() -> if (guardWarning.isBlank()) "没有可写入的新信息，请先匹配标签或歌词" else "没有通过护栏的可写入字段（已拦截可疑新值，原文件未改动）"
                        else -> null
                    },
                    stageLog = recentFileTagStageTrace(20),
                )
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                logFileTagStage(FileTagWriteMessages.STAGE_READ_SOURCE, "异常：${error.message ?: "未知错误"}")
                _fileTagWrite.value = _fileTagWrite.value.copy(
                    loading = false,
                    error = "读取本地文件失败：${error.message ?: "未知错误"}；原文件未改动",
                    stageLog = recentFileTagStageTrace(20),
                )
            }
        }
    }

    fun setFileTagWriteOverwrite(tags: Boolean? = null, cover: Boolean? = null, lyrics: Boolean? = null) {
        _fileTagWrite.value = _fileTagWrite.value.copy(
            overwriteTags = tags ?: _fileTagWrite.value.overwriteTags,
            overwriteCover = cover ?: _fileTagWrite.value.overwriteCover,
            overwriteLyrics = lyrics ?: _fileTagWrite.value.overwriteLyrics,
        )
    }

    private data class AuthorizedWriteOutcome(
        val success: Boolean,
        val stage: String,
        val message: String,
        val snapshot: AudioFileTagSnapshot? = null,
        val originalMayBeModified: Boolean = true,
    )

    private data class AuthorizedRestoreOutcome(
        val intact: Boolean,
        val wasAlreadyIntact: Boolean,
        val message: String,
        val actualDigest: String,
    )

    private fun currentFileTagOptions(state: FileTagWriteUiState) = AudioFileTagWriteOptions(
        writeText = true,
        writeCover = state.hasNewCover && state.values?.cover != null,
        writeLyrics = state.hasNewLyrics && state.values?.lyrics?.isNotBlank() == true,
        overwriteTags = state.overwriteTags,
        overwriteCover = state.overwriteCover,
        overwriteLyrics = state.overwriteLyrics,
    )

    fun onFileTagAuthorizationLaunchStarted(requestId: Long): Boolean {
        val request = _fileTagWrite.value.authorizationRequest ?: return false
        if (request.id != requestId || requestId == fileTagLastLaunchedAuthId) return false
        fileTagLastLaunchedAuthId = requestId
        fileTagLaunchingRequest = request
        return true
    }

    private fun emitFileTagAuthorizationRequest(
        kind: FileTagAuthorizationKind,
        permission: String? = null,
        intentSender: IntentSender? = null,
        initialTreeUri: Uri? = null,
    ) {
        val request = FileTagAuthorizationRequest(
            id = ++fileTagAuthToken,
            kind = kind,
            permission = permission,
            intentSender = intentSender,
            initialTreeUri = initialTreeUri,
        )
        _fileTagWrite.value = _fileTagWrite.value.copy(
            writing = true,
            waitingAuthorization = true,
            authorizationRequest = request,
            stageLog = recentFileTagStageTrace(20),
        )
    }

    private suspend fun persistPending(pending: PendingFileTagWrite): Boolean =
        withContext(Dispatchers.IO) { fileTagStore.save(pending) }

    private suspend fun currentPendingTask(): PendingFileTagWrite? {
        val memory = fileTagPending
        if (memory != null) return memory
        val loaded = withContext(Dispatchers.IO) { runCatching { fileTagStore.load() }.getOrNull() } ?: return null
        fileTagPending = loaded
        if (fileTagWorkDir == null && loaded.workDirPath.isNotBlank()) fileTagWorkDir = File(loaded.workDirPath)
        if (fileTagTrackUri.isNullOrBlank()) fileTagTrackUri = loaded.trackUri
        return loaded
    }

    fun confirmFileTagWrite() {
        val state = _fileTagWrite.value
        val values = state.values ?: return
        if (state.loading || state.writing || state.resultSuccess != null) return
        if (state.fields.isEmpty()) return
        _fileTagWrite.value = state.copy(
            writing = true,
            waitingAuthorization = false,
            authorizationRequest = null,
            resultSuccess = null,
            resultMessage = null,
            resultSnapshot = null,
            resultOriginalIntact = null,
            resultStage = null,
            error = null,
            stageLog = recentFileTagStageTrace(20),
        )
        fileTagJob?.cancel()
        logFileTagStage(
            FileTagWriteMessages.STAGE_CONFIRM,
            "用户点确认写入：${state.trackTitle}；格式=${state.format}；覆盖标签=${state.overwriteTags}/封面=${state.overwriteCover}/歌词=${state.overwriteLyrics}；新封面=${state.hasNewCover}；新歌词=${state.hasNewLyrics}",
        )
        fileTagJob = viewModelScope.launch {
            try {
                val existing = fileTagPending ?: withContext(Dispatchers.IO) { runCatching { fileTagStore.load() }.getOrNull() }
                if (existing != null && (state.trackId.isNullOrBlank() || existing.trackId == state.trackId)) {
                    fileTagPending = existing
                    if (fileTagWorkDir == null && existing.workDirPath.isNotBlank()) fileTagWorkDir = File(existing.workDirPath)
                    fileTagTrackUri = existing.trackUri
                    logFileTagStage(
                        FileTagWriteMessages.STAGE_RESTORE_STATE,
                        "确认时发现已落盘的待写任务 id=${existing.id}，直接恢复续写，不重新匹配",
                    )
                    resumePendingFileTagWrite(existing)
                } else {
                    val target = fileTagTarget ?: run {
                        finishFileTagFailure(
                            FileTagWriteMessages.STAGE_CONFIRM,
                            "找不到本地文件定位信息，请关闭弹层后重新打开；原文件未改动",
                            originalIntact = true,
                        )
                        return@launch
                    }
                    beginFileTagWrite(target)
                }
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                finishFileTagFailure(
                    FileTagWriteMessages.STAGE_CONFIRM,
                    "写入流程异常：${error.message ?: "未知错误"}；原文件未改动",
                    originalIntact = true,
                )
            }
        }
    }

    private suspend fun beginFileTagWrite(target: LocalAudioFile) {
        val state = _fileTagWrite.value
        val values = state.values ?: run {
            finishFileTagFailure(FileTagWriteMessages.STAGE_CONFIRM, "确认信息已失效，请关闭后重试；原文件未改动", originalIntact = true)
            return
        }
        val old = state.oldSnapshot ?: run {
            finishFileTagFailure(FileTagWriteMessages.STAGE_CONFIRM, "未读取到原文件标签信息，请关闭后重试；原文件未改动", originalIntact = true)
            return
        }
        val options = currentFileTagOptions(state)

        // 1) App 自己创建/确实可直写的文件：保留同目录临时文件 + 原子替换快路径。
        val directFile = target.file
        if (target.directWritable && directFile != null) {
            logFileTagStage(
                FileTagWriteMessages.STAGE_DIRECT_WRITE,
                "目标文件可直接写入，走同目录临时文件原子替换快路径：${directFile.absolutePath}",
            )
            val directResult = withContext(Dispatchers.IO) { AudioFileTagWriter.write(directFile, values, options) }
            if (directResult.success) {
                val snapshot = directResult.readback ?: withContext(Dispatchers.IO) { AudioFileTagWriter.read(directFile) }
                if (snapshot != null) {
                    val mismatch = FileTagWritePreparer.verifySnapshot(snapshot, values, options, old)
                    val decodable = withContext(Dispatchers.IO) { LocalFileTagStorage.isDecodable(app, directFile) }
                    if (mismatch == null && decodable) {
                        logFileTagStage(
                            FileTagWriteMessages.STAGE_DIRECT_VERIFY,
                            "直写后读回核对通过：封面=${snapshot.coverBytes}B，歌词=${snapshot.lyrics.length}字，带时间轴=${snapshot.timedLyrics}，解码=OK",
                        )
                        completeFileTagSuccess(
                            snapshot,
                            directFile,
                            null,
                            "已写入原文件（同目录临时文件原子替换），读回核对字段、封面、歌词和解码校验通过",
                        )
                        return
                    }
                    logFileTagStage(
                        FileTagWriteMessages.STAGE_DIRECT_VERIFY,
                        "直写后核对失败：${mismatch ?: "文件无法解码"}",
                    )
                    finishFileTagFailure(
                        FileTagWriteMessages.STAGE_DIRECT_VERIFY,
                        "直写完成但读回核对未通过：${mismatch ?: "文件无法解码"}；请检查原文件",
                        originalIntact = false,
                        snapshot = snapshot,
                    )
                    return
                }
                logFileTagStage(FileTagWriteMessages.STAGE_DIRECT_VERIFY, "直写后无法读回标签")
                finishFileTagFailure(FileTagWriteMessages.STAGE_DIRECT_VERIFY, "直写完成但无法读回文件标签核对；请检查原文件", originalIntact = false)
                return
            }
            logFileTagStage(FileTagWriteMessages.STAGE_DIRECT_WRITE, "直写失败：${directResult.message}；原文件未改动，检查是否有授权路径")
            // 直写被拒（可能是分区存储/只读属性）时进入系统授权路径；完全没有授权途径才直接报错。
            val canAuthorize = LocalFileTagStorage.isMediaStoreItem(target.mediaUri) ||
                target.safDocumentId != null ||
                target.originalUri?.scheme == "content" ||
                target.file != null
            if (!canAuthorize) {
                finishFileTagFailure(
                    FileTagWriteMessages.STAGE_DIRECT_WRITE,
                    "直写失败：${directResult.message}；原文件未改动",
                    originalIntact = true,
                )
                return
            }
        }

        // 2) 先在 App 私有 filesDir/tag-write/<id>/ 生成写好标签的临时文件并校验，同时保留原文件完整备份。
        val workDir = fileTagWorkDir ?: withContext(Dispatchers.IO) { LocalFileTagStorage.createWorkDir(app) }.also {
            fileTagWorkDir = it
        }
        var source = fileTagSourceFile?.takeIf { it.exists() && it.isFile && it.length() > 0L }
        if (source == null) {
            logFileTagStage(FileTagWriteMessages.STAGE_PREPARE, "私有源副本不在，尝试重新从原文件读取可写源")
            source = withContext(Dispatchers.IO) { LocalFileTagStorage.readableSource(app, target, workDir) }
                ?.also { fileTagSourceFile = it }
        }
        if (source == null) {
            logFileTagStage(FileTagWriteMessages.STAGE_PREPARE, "原文件不可读，无法生成临时文件")
            finishFileTagFailure(
                FileTagWriteMessages.STAGE_PREPARE,
                "原文件不可读，无法生成临时文件；原文件未改动",
                originalIntact = true,
            )
            return
        }
        logFileTagStage(
            FileTagWriteMessages.STAGE_PREPARE,
            "开始在 App 私有目录生成临时文件并备份：workDir=${workDir.absolutePath}，源=${source.absolutePath}",
        )
        val extension = target.displayName.substringAfterLast('.', "")
            .ifBlank { source.extension }
            .ifBlank { "bin" }
        val preparedResult = withContext(Dispatchers.IO) {
            FileTagWritePreparer.prepareFromSource(workDir, source, extension, values, options, old)
        }
        val prepared = preparedResult.first
        if (prepared == null) {
            val reason = preparedResult.second.ifBlank { "未知原因" }
            logFileTagStage(FileTagWriteMessages.STAGE_PREPARE, "生成临时文件失败：$reason")
            finishFileTagFailure(
                FileTagWriteMessages.STAGE_PREPARE,
                "准备临时文件失败：$reason；原文件未改动",
                originalIntact = true,
            )
            return
        }
        if (!withContext(Dispatchers.IO) { LocalFileTagStorage.isDecodable(app, prepared.tempFile) }) {
            logFileTagStage(FileTagWriteMessages.STAGE_PREPARE, "临时文件 MediaExtractor 解码校验失败：${prepared.tempFile.absolutePath}")
            finishFileTagFailure(
                FileTagWriteMessages.STAGE_PREPARE,
                "临时文件音频解码校验失败（MediaExtractor 未识别到音频轨道）；原文件未改动",
                originalIntact = true,
            )
            return
        }
        val pending = PendingFileTagWrite(
            id = UUID.randomUUID().toString(),
            trackId = state.trackId.orEmpty(),
            trackTitle = state.trackTitle,
            trackUri = fileTagTrackUri ?: target.originalUri?.toString().orEmpty(),
            displayPath = target.displayPath.ifBlank { state.filePath },
            displayName = target.displayName.ifBlank { File(prepared.tempFile.absolutePath).name },
            format = state.format,
            values = values,
            options = options,
            old = old,
            workDirPath = workDir.absolutePath,
            sourceFilePath = source.absolutePath,
            tempFilePath = prepared.tempFile.absolutePath,
            backupFilePath = prepared.backupFile.absolutePath,
            sourceDigest = prepared.sourceDigest,
            tempDigest = prepared.tempDigest,
            mediaUri = target.mediaUri?.toString(),
            safDocumentId = target.safDocumentId,
            safTreeUri = target.safTreeUri?.toString(),
            stage = "prepared",
        )
        val saved = persistPending(pending)
        if (!saved) {
            logFileTagStage(FileTagWriteMessages.STAGE_SAVE_STATE, "状态文件写入失败：${fileTagStore.stateFile.absolutePath}")
            finishFileTagFailure(
                FileTagWriteMessages.STAGE_SAVE_STATE,
                "待写状态落盘失败（${fileTagStore.stateFile.absolutePath}），未申请授权、未写入；原文件未改动",
                originalIntact = true,
            )
            return
        }
        fileTagPending = pending
        logFileTagStage(
            FileTagWriteMessages.STAGE_PREPARE,
            "临时文件生成并通过读回/解码校验：${prepared.tempFile.absolutePath}（${prepared.tempFile.length()}B，tempDigest=${prepared.tempDigest.take(12)}…）；备份：${prepared.backupFile.absolutePath}（sourceDigest=${prepared.sourceDigest.take(12)}…）；待写状态已落盘：${fileTagStore.stateFile.absolutePath}",
        )
        continuePendingAuthorization(pending, target)
    }

    private suspend fun resolveTargetForPending(pending: PendingFileTagWrite): LocalAudioFile? {
        val resolved = if (pending.trackUri.isNotBlank()) {
            withContext(Dispatchers.IO) {
                runCatching { LocalFileTagStorage.resolve(app, pending.trackUri) }.getOrNull()
            }
        } else null
        var target = resolved
        if (target == null) {
            val file = pending.displayPath.takeIf { it.startsWith("/") }?.let { File(it) }?.takeIf { it.exists() }
            val orig = pending.trackUri.takeIf { it.isNotBlank() }?.let { runCatching { Uri.parse(it) }.getOrNull() }
            val media = pending.mediaUri?.let { runCatching { Uri.parse(it) }.getOrNull() }
            if (file == null && orig == null && media == null && pending.safDocumentId == null) return null
            target = LocalAudioFile(
                file = file,
                originalUri = orig,
                mediaUri = media,
                safDocumentId = pending.safDocumentId,
                safTreeUri = pending.safTreeUri?.let { runCatching { Uri.parse(it) }.getOrNull() },
                displayPath = pending.displayPath,
                displayName = pending.displayName,
                directWritable = false,
                reason = null,
                requiresMediaReadPermission = false,
            )
        }
        val savedMedia = pending.mediaUri?.let { runCatching { Uri.parse(it) }.getOrNull() }
        if (target.mediaUri == null && savedMedia != null) {
            target = target.copy(mediaUri = savedMedia, reason = null, requiresMediaReadPermission = false)
        }
        if (target.safDocumentId == null && pending.safDocumentId != null) {
            target = target.copy(safDocumentId = pending.safDocumentId)
        }
        if (target.safTreeUri == null && pending.safTreeUri != null) {
            target = target.copy(safTreeUri = runCatching { Uri.parse(pending.safTreeUri) }.getOrNull())
        }
        if (target.displayPath.isBlank()) target = target.copy(displayPath = pending.displayPath)
        if (target.displayName.isBlank()) target = target.copy(displayName = pending.displayName)
        val hasRoute = target.mediaUri != null || target.safDocumentId != null ||
            target.originalUri?.scheme == "content" || target.file?.exists() == true
        return target.takeIf { hasRoute }
    }

    private suspend fun resumePendingFileTagWrite(pending: PendingFileTagWrite) {
        val target = resolveTargetForPending(pending)
        if (target == null) {
            logFileTagStage(FileTagWriteMessages.STAGE_RESTORE_STATE, "无法重新定位目标文件：${pending.trackUri}")
            finishFileTagFailure(
                FileTagWriteMessages.STAGE_RESTORE_STATE,
                "无法重新定位目标文件（URI=${pending.trackUri}），未写入；原文件未改动",
                originalIntact = true,
            )
            return
        }
        fileTagTarget = target
        fileTagTrackUri = pending.trackUri
        val (prepared, error) = ensurePreparedForPending(pending, target)
        if (prepared == null) {
            finishFileTagFailure(
                FileTagWriteMessages.STAGE_REGENERATE,
                error.ifBlank { "临时文件再生失败，未写入；原文件未改动" },
                originalIntact = true,
            )
            return
        }
        val now = fileTagPending ?: pending
        logFileTagStage(
            FileTagWriteMessages.STAGE_RESTORE_STATE,
            "待写任务已恢复：临时文件与备份校验通过，目标=${target.displayPath}，继续申请系统授权",
        )
        continuePendingAuthorization(now, target)
    }

    private suspend fun ensurePreparedForPending(
        pending: PendingFileTagWrite,
        target: LocalAudioFile?,
    ): Pair<FileTagWritePreparer.PreparedFiles?, String> {
        val workDir = pending.workDirPath.takeIf { it.isNotBlank() }?.let { File(it) }
            ?: fileTagWorkDir
            ?: return null to "待写任务缺少私有工作目录路径，无法检查/再生临时文件"
        if (fileTagWorkDir == null) fileTagWorkDir = workDir
        val backup = File(pending.backupFilePath)
        val temp = File(pending.tempFilePath)
        val backupValid = backup.exists() && backup.isFile && backup.length() > 0L &&
            (pending.sourceDigest.isBlank() || withContext(Dispatchers.IO) { LocalFileTagStorage.sha256(backup) == pending.sourceDigest })
        val tempValid = temp.exists() && temp.isFile && temp.length() > 0L &&
            (pending.tempDigest.isBlank() || withContext(Dispatchers.IO) { LocalFileTagStorage.sha256(temp) == pending.tempDigest })
        if (!backupValid || !tempValid) {
            logFileTagStage(
                FileTagWriteMessages.STAGE_REGENERATE,
                "检查到临时/备份文件缺失或摘要不一致（backupOk=$backupValid，tempOk=$tempValid，tempPath=${temp.absolutePath}），开始自动再生",
            )
        }
        var sourceCandidate = fileTagSourceFile?.takeIf { it.exists() && it.isFile && it.length() > 0L }
            ?: File(pending.sourceFilePath).takeIf { it.exists() && it.isFile && it.length() > 0L }
        if ((!backupValid || !tempValid) && sourceCandidate == null && target != null) {
            sourceCandidate = withContext(Dispatchers.IO) {
                LocalFileTagStorage.readableSource(app, target, workDir)
            }?.also { fileTagSourceFile = it }
        }
        val result = withContext(Dispatchers.IO) {
            FileTagWritePreparer.ensurePending(pending, sourceCandidate) { message ->
                logFileTagStage(FileTagWriteMessages.STAGE_REGENERATE, message)
            }
        }
        val ensured = result.first
        if (ensured == null) {
            val reason = result.second.ifBlank { "未知原因" }
            logFileTagStage(FileTagWriteMessages.STAGE_REGENERATE, "临时文件再生失败：$reason")
            return null to "临时文件缺失后自动再生失败：$reason；未写入；原文件未改动"
        }
        if (ensured.regenerated) {
            val detail = "已从备份/原文件重新生成临时文件并校验：${ensured.prepared.tempFile.absolutePath}（${ensured.prepared.tempFile.length()}B，tempDigest=${ensured.prepared.tempDigest.take(12)}…）"
            logFileTagStage(FileTagWriteMessages.STAGE_REGENERATE, detail)
        }
        if (!withContext(Dispatchers.IO) { LocalFileTagStorage.isDecodable(app, ensured.prepared.tempFile) }) {
            logFileTagStage(FileTagWriteMessages.STAGE_REGENERATE, "再生后临时文件 MediaExtractor 解码校验失败")
            return null to "临时文件音频解码校验失败（MediaExtractor 未识别到音频轨道），未写入；原文件未改动"
        }
        val updated = ensured.pending
        if (updated != pending) {
            if (!persistPending(updated)) {
                return null to "更新后的待写状态落盘失败（${fileTagStore.stateFile.absolutePath}），未写入；原文件未改动"
            }
            fileTagPending = updated
        }
        if (ensured.regenerated) {
            logFileTagStage(FileTagWriteMessages.STAGE_REGENERATE, "再生校验完成，继续本次写入")
        }
        return ensured.prepared to ""
    }

    private suspend fun continuePendingAuthorization(pending: PendingFileTagWrite, target: LocalAudioFile) {
        // 查询 MediaStore 条目需要读取媒体库权限（Android 11+）。授权后回来继续。
        if (target.requiresMediaReadPermission && !LocalFileTagStorage.hasAudioReadPermission(app)) {
            val updated = pending.copy(authKind = FileTagAuthorizationKind.MEDIA_READ_PERMISSION.name, stage = "awaiting_media_read")
            if (!persistPending(updated)) {
                finishFileTagFailure(
                    FileTagWriteMessages.STAGE_SAVE_STATE,
                    "待写状态落盘失败（${fileTagStore.stateFile.absolutePath}），未申请授权、未写入；原文件未改动",
                    originalIntact = true,
                )
                return
            }
            fileTagPending = updated
            fileTagAwaitingAuthKind = FileTagAuthorizationKind.MEDIA_READ_PERMISSION
            logFileTagStage(FileTagWriteMessages.STAGE_AUTH, "申请媒体读取权限：${LocalFileTagStorage.audioReadPermission()}，授权回调后自动继续")
            emitFileTagAuthorizationRequest(
                kind = FileTagAuthorizationKind.MEDIA_READ_PERMISSION,
                permission = LocalFileTagStorage.audioReadPermission(),
            )
            return
        }

        // 优先 MediaStore.createWriteRequest 单首写授权（Android 11+）。
        val mediaUri = target.mediaUri ?: pending.mediaUri?.let { runCatching { Uri.parse(it) }.getOrNull() }
        if (mediaUri != null && LocalFileTagStorage.isMediaStoreItem(mediaUri)) {
            val sender = LocalFileTagStorage.createMediaStoreWriteRequest(app, mediaUri)
            if (sender != null) {
                val updated = pending.copy(
                    authKind = FileTagAuthorizationKind.MEDIASTORE_WRITE.name,
                    mediaUri = mediaUri.toString(),
                    stage = "awaiting_mediastore_write",
                )
                if (!persistPending(updated)) {
                    finishFileTagFailure(
                        FileTagWriteMessages.STAGE_SAVE_STATE,
                        "待写状态落盘失败（${fileTagStore.stateFile.absolutePath}），未申请授权、未写入；原文件未改动",
                        originalIntact = true,
                    )
                    return
                }
                fileTagPending = updated
                fileTagAwaitingAuthKind = FileTagAuthorizationKind.MEDIASTORE_WRITE
                logFileTagStage(
                    FileTagWriteMessages.STAGE_AUTH,
                    "发起 MediaStore.createWriteRequest 单首写授权，URI=$mediaUri；临时文件已保留在 ${updated.tempFilePath}",
                )
                emitFileTagAuthorizationRequest(
                    kind = FileTagAuthorizationKind.MEDIASTORE_WRITE,
                    intentSender = sender,
                )
                return
            }
            logFileTagStage(FileTagWriteMessages.STAGE_AUTH, "createWriteRequest 返回空，回退 SAF 文件夹授权")
        }

        // 回退 SAF：选择包含该歌曲的文件夹并申请持久读写授权。
        val canSaf = target.safDocumentId != null || target.file != null ||
            target.originalUri?.scheme == "content" || pending.safDocumentId != null ||
            pending.trackUri.startsWith("content://")
        if (canSaf) {
            val treeUri = target.safTreeUri ?: pending.safTreeUri?.let { runCatching { Uri.parse(it) }.getOrNull() }
            val updated = pending.copy(
                authKind = FileTagAuthorizationKind.SAF_TREE.name,
                safDocumentId = target.safDocumentId ?: pending.safDocumentId,
                safTreeUri = treeUri?.toString(),
                stage = "awaiting_saf_tree",
            )
            if (!persistPending(updated)) {
                finishFileTagFailure(
                    FileTagWriteMessages.STAGE_SAVE_STATE,
                    "待写状态落盘失败（${fileTagStore.stateFile.absolutePath}），未申请授权、未写入；原文件未改动",
                    originalIntact = true,
                )
                return
            }
            fileTagPending = updated
            fileTagAwaitingAuthKind = FileTagAuthorizationKind.SAF_TREE
            logFileTagStage(
                FileTagWriteMessages.STAGE_AUTH,
                "发起 SAF 文件夹授权选择，初始目录=${treeUri ?: "未指定"}；授权后自动匹配这首歌并续写",
            )
            emitFileTagAuthorizationRequest(
                kind = FileTagAuthorizationKind.SAF_TREE,
                initialTreeUri = treeUri,
            )
            return
        }
        finishFileTagFailure(
            FileTagWriteMessages.STAGE_AUTH,
            "无法申请系统写权限：没有可用的 MediaStore 条目或文档授权路径；原文件未改动",
            originalIntact = true,
        )
    }

    private suspend fun completeFileTagSuccess(
        snapshot: AudioFileTagSnapshot,
        localFile: File?,
        changedUri: Uri?,
        message: String,
    ) {
        val state = _fileTagWrite.value
        if (!state.trackId.isNullOrBlank()) {
            runCatching { library.refreshAfterFileTagWrite(state.trackId, snapshot) }
            if (changedUri != null) LocalFileTagStorage.notifyMediaChanged(app, changedUri)
            LocalFileTagStorage.scanMedia(app, localFile)
        }
        cleanupFileTagSession(deleteFiles = true)
        _fileTagWrite.value = state.copy(
            writing = false,
            waitingAuthorization = false,
            authorizationRequest = null,
            resultSuccess = true,
            resultMessage = message,
            resultSnapshot = snapshot,
            error = null,
            resultOriginalIntact = true,
            resultStage = null,
            stageLog = recentFileTagStageTrace(20),
        )
    }

    private fun finishFileTagFailure(
        stage: String,
        message: String,
        originalIntact: Boolean,
        retainBackup: Boolean = false,
        snapshot: AudioFileTagSnapshot? = null,
        clearPending: Boolean = false,
    ) {
        if (retainBackup) fileTagRetainWorkDir = true
        logFileTagStage(stage, "失败：$message")
        if (clearPending) {
            cleanupFileTagSession(deleteFiles = true)
        } else {
            fileTagAwaitingAuthKind = null
            fileTagTarget = null
            fileTagSourceFile = null
        }
        _fileTagWrite.value = _fileTagWrite.value.copy(
            writing = false,
            waitingAuthorization = false,
            authorizationRequest = null,
            resultSuccess = false,
            resultMessage = message,
            resultSnapshot = snapshot,
            error = message,
            resultOriginalIntact = originalIntact,
            resultStage = stage,
            stageLog = recentFileTagStageTrace(20),
        )
    }

    private fun effectiveAuthKind(state: FileTagWriteUiState): FileTagAuthorizationKind? =
        state.authorizationRequest?.kind ?: fileTagAwaitingAuthKind

    fun onFileTagMediaReadPermissionResult(granted: Boolean) {
        fileTagLaunchingRequest = null
        val state = _fileTagWrite.value
        val expected = effectiveAuthKind(state)
        if (expected != FileTagAuthorizationKind.MEDIA_READ_PERMISSION) return
        _fileTagWrite.value = state.copy(authorizationRequest = null, waitingAuthorization = false)
        fileTagAwaitingAuthKind = null
        if (!granted) {
            logFileTagStage(FileTagWriteMessages.STAGE_AUTH_CALLBACK, "用户在系统权限弹窗拒绝 READ_MEDIA_AUDIO/READ_EXTERNAL_STORAGE")
            finishFileTagFailure(
                FileTagWriteMessages.STAGE_AUTH_CALLBACK,
                FileTagWriteMessages.mediaPermissionDenied(),
                originalIntact = true,
                clearPending = true,
            )
            return
        }
        fileTagJob?.cancel()
        fileTagJob = viewModelScope.launch {
            try {
                logFileTagStage(FileTagWriteMessages.STAGE_AUTH_CALLBACK, "媒体读取权限已允许，自动继续")
                val pending = currentPendingTask() ?: run {
                    finishFileTagFailure(
                        FileTagWriteMessages.STAGE_AUTH_CALLBACK,
                        "媒体权限已允许，但未找到待写任务状态，未写入；原文件未改动",
                        originalIntact = true,
                    )
                    return@launch
                }
                val target = resolveTargetForPending(pending) ?: run {
                    finishFileTagFailure(
                        FileTagWriteMessages.STAGE_RESTORE_STATE,
                        "媒体权限已允许，但无法重新定位目标文件（URI=${pending.trackUri}），未写入；原文件未改动",
                        originalIntact = true,
                    )
                    return@launch
                }
                fileTagTarget = target
                val updated = pending.copy(
                    mediaUri = target.mediaUri?.toString() ?: pending.mediaUri,
                    safDocumentId = target.safDocumentId ?: pending.safDocumentId,
                    safTreeUri = target.safTreeUri?.toString() ?: pending.safTreeUri,
                    authKind = null,
                )
                if (!persistPending(updated)) {
                    finishFileTagFailure(
                        FileTagWriteMessages.STAGE_SAVE_STATE,
                        "待写状态落盘失败（${fileTagStore.stateFile.absolutePath}），未写入；原文件未改动",
                        originalIntact = true,
                    )
                    return@launch
                }
                fileTagPending = updated
                _fileTagWrite.value = _fileTagWrite.value.copy(
                    filePath = target.displayPath,
                    writing = true,
                    waitingAuthorization = false,
                )
                resumePendingFileTagWrite(updated)
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                finishFileTagFailure(
                    FileTagWriteMessages.STAGE_AUTH_CALLBACK,
                    "读取本地文件失败：${error.message ?: "未知错误"}；原文件未改动",
                    originalIntact = true,
                )
            }
        }
    }

    fun onFileTagWriteRequestResult(granted: Boolean) {
        fileTagLaunchingRequest = null
        val state = _fileTagWrite.value
        val expected = effectiveAuthKind(state)
        if (expected != FileTagAuthorizationKind.MEDIASTORE_WRITE) return
        _fileTagWrite.value = state.copy(authorizationRequest = null, waitingAuthorization = false)
        fileTagAwaitingAuthKind = null
        if (!granted) {
            logFileTagStage(FileTagWriteMessages.STAGE_AUTH_CALLBACK, "用户在 MediaStore 写授权弹窗点拒绝")
            finishFileTagFailure(
                FileTagWriteMessages.STAGE_AUTH_CALLBACK,
                FileTagWriteMessages.mediaStoreWriteDenied(),
                originalIntact = true,
                clearPending = true,
            )
            return
        }
        fileTagJob?.cancel()
        fileTagJob = viewModelScope.launch {
            try {
                logFileTagStage(FileTagWriteMessages.STAGE_AUTH_CALLBACK, "MediaStore 写授权已允许，自动继续写入")
                val current = currentPendingTask() ?: run {
                    finishFileTagFailure(
                        FileTagWriteMessages.STAGE_AUTH_CALLBACK,
                        "系统授权已允许，但待写任务状态丢失（App 私有状态文件与内存均不存在），未写入；原文件未改动",
                        originalIntact = true,
                    )
                    return@launch
                }
                val target = resolveTargetForPending(current) ?: run {
                    finishFileTagFailure(
                        FileTagWriteMessages.STAGE_RESTORE_STATE,
                        "系统授权已允许，但无法重新定位目标文件（URI=${current.trackUri}），未写入；原文件未改动",
                        originalIntact = true,
                    )
                    return@launch
                }
                fileTagTarget = target
                val uri = target.mediaUri ?: current.mediaUri?.let { runCatching { Uri.parse(it) }.getOrNull() }
                if (uri == null) {
                    finishFileTagFailure(
                        FileTagWriteMessages.STAGE_AUTH_CALLBACK,
                        "MediaStore 授权回调缺少目标 URI，未写入；原文件未改动",
                        originalIntact = true,
                    )
                    return@launch
                }
                _fileTagWrite.value = _fileTagWrite.value.copy(writing = true, waitingAuthorization = false)
                performAuthorizedTransfer(uri, target, current)
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                finishFileTagFailure(
                    FileTagWriteMessages.STAGE_STREAM_WRITE,
                    "写入过程异常：${error.message ?: "未知错误"}；原文件未改动",
                    originalIntact = true,
                )
            }
        }
    }

    fun onFileTagWriteTreeResult(treeUri: Uri?) {
        fileTagLaunchingRequest = null
        val state = _fileTagWrite.value
        val expected = effectiveAuthKind(state)
        if (expected != FileTagAuthorizationKind.SAF_TREE) return
        _fileTagWrite.value = state.copy(authorizationRequest = null, waitingAuthorization = false)
        fileTagAwaitingAuthKind = null
        if (treeUri == null) {
            logFileTagStage(FileTagWriteMessages.STAGE_AUTH_CALLBACK, "用户取消 SAF 文件夹授权选择")
            finishFileTagFailure(
                FileTagWriteMessages.STAGE_AUTH_CALLBACK,
                FileTagWriteMessages.safTreeDenied(),
                originalIntact = true,
                clearPending = true,
            )
            return
        }
        fileTagJob?.cancel()
        fileTagJob = viewModelScope.launch {
            try {
                logFileTagStage(FileTagWriteMessages.STAGE_AUTH_CALLBACK, "SAF 已选择文件夹：$treeUri")
                val current = currentPendingTask() ?: run {
                    finishFileTagFailure(
                        FileTagWriteMessages.STAGE_AUTH_CALLBACK,
                        "已选择文件夹，但待写任务状态丢失，未写入；原文件未改动",
                        originalIntact = true,
                    )
                    return@launch
                }
                val target = resolveTargetForPending(current) ?: run {
                    finishFileTagFailure(
                        FileTagWriteMessages.STAGE_RESTORE_STATE,
                        "已选择文件夹，但无法重新定位目标文件（URI=${current.trackUri}），未写入；原文件未改动",
                        originalIntact = true,
                    )
                    return@launch
                }
                fileTagTarget = target
                val persisted = withContext(Dispatchers.IO) {
                    LocalFileTagStorage.persistTreeWritePermission(app, treeUri)
                }
                val docUri = withContext(Dispatchers.IO) {
                    LocalFileTagStorage.resolveDocumentUriInTree(treeUri, target)
                }
                if (docUri == null) {
                    logFileTagStage(FileTagWriteMessages.STAGE_AUTH_CALLBACK, "所选文件夹不包含目标歌曲：tree=$treeUri，path=${target.displayPath}")
                    finishFileTagFailure(
                        FileTagWriteMessages.STAGE_AUTH_CALLBACK,
                        "所选文件夹不包含这首歌（请选择包含该歌曲的 Music 或上级文件夹），未写入；原文件未改动",
                        originalIntact = true,
                    )
                    return@launch
                }
                if (!persisted) {
                    logFileTagStage(FileTagWriteMessages.STAGE_AUTH, "文件夹授权未能持久化（少数 provider 限制），本次仍尝试写入")
                }
                _fileTagWrite.value = _fileTagWrite.value.copy(writing = true, waitingAuthorization = false)
                performAuthorizedTransfer(docUri, target, current)
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                finishFileTagFailure(
                    FileTagWriteMessages.STAGE_STREAM_WRITE,
                    "写入过程异常：${error.message ?: "未知错误"}；原文件未改动",
                    originalIntact = true,
                )
            }
        }
    }

    fun onFileTagAuthorizationLaunchFailed() {
        val state = _fileTagWrite.value
        val request = state.authorizationRequest ?: fileTagLaunchingRequest ?: return
        fileTagLaunchingRequest = null
        _fileTagWrite.value = state.copy(authorizationRequest = null, waitingAuthorization = false)
        fileTagJob?.cancel()
        fileTagJob = viewModelScope.launch {
            try {
                logFileTagStage(FileTagWriteMessages.STAGE_AUTH, "无法启动系统授权界面：kind=${request.kind}")
                val pending = currentPendingTask()
                val target = pending?.let { resolveTargetForPending(it) } ?: fileTagTarget
                val canSaf = target != null && (
                    target.safDocumentId != null || target.file != null ||
                        target.originalUri?.scheme == "content" || pending?.safDocumentId != null ||
                        pending?.trackUri?.startsWith("content://") == true
                    )
                when (request.kind) {
                    FileTagAuthorizationKind.MEDIASTORE_WRITE,
                    FileTagAuthorizationKind.MEDIA_READ_PERMISSION,
                    -> {
                        val canFallback = request.kind == FileTagAuthorizationKind.MEDIASTORE_WRITE || canSaf
                        if (canFallback && canSaf && pending != null) {
                            val treeUri = target?.safTreeUri ?: pending.safTreeUri?.let { runCatching { Uri.parse(it) }.getOrNull() }
                            val updated = pending.copy(
                                authKind = FileTagAuthorizationKind.SAF_TREE.name,
                                safDocumentId = target?.safDocumentId ?: pending.safDocumentId,
                                safTreeUri = treeUri?.toString(),
                                stage = "awaiting_saf_tree",
                            )
                            if (persistPending(updated)) {
                                fileTagPending = updated
                                fileTagAwaitingAuthKind = FileTagAuthorizationKind.SAF_TREE
                                logFileTagStage(FileTagWriteMessages.STAGE_AUTH, "自动回退 SAF 文件夹授权，初始目录=${treeUri ?: "未指定"}")
                                emitFileTagAuthorizationRequest(
                                    kind = FileTagAuthorizationKind.SAF_TREE,
                                    initialTreeUri = treeUri,
                                )
                                return@launch
                            }
                        }
                        finishFileTagFailure(
                            FileTagWriteMessages.STAGE_AUTH,
                            if (request.kind == FileTagAuthorizationKind.MEDIA_READ_PERMISSION) {
                                "无法发起系统媒体权限请求，且没有可用的文件夹授权路径，未写入；原文件未改动"
                            } else {
                                "无法发起系统写权限弹窗，且没有可用的文件夹授权路径，未写入；原文件未改动。请确认系统文件选择器可用后重试"
                            },
                            originalIntact = true,
                        )
                    }
                    FileTagAuthorizationKind.SAF_TREE -> finishFileTagFailure(
                        FileTagWriteMessages.STAGE_AUTH,
                        "无法发起系统文件夹授权选择器，未写入；原文件未改动。请确认系统文件选择器可用后重试",
                        originalIntact = true,
                    )
                }
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                finishFileTagFailure(
                    FileTagWriteMessages.STAGE_AUTH,
                    "发起系统授权异常：${error.message ?: "未知错误"}；原文件未改动",
                    originalIntact = true,
                )
            }
        }
    }

    private suspend fun performAuthorizedTransfer(uri: Uri, target: LocalAudioFile, pendingArg: PendingFileTagWrite?) {
        val pending = pendingArg ?: currentPendingTask() ?: run {
            finishFileTagFailure(
                FileTagWriteMessages.STAGE_STREAM_WRITE,
                "找不到待写任务状态（临时文件路径/匹配字段均未恢复），未写入；原文件未改动",
                originalIntact = true,
            )
            return
        }
        fileTagPending = pending
        val workDir = pending.workDirPath.takeIf { it.isNotBlank() }?.let { File(it) } ?: fileTagWorkDir
        if (workDir == null) {
            finishFileTagFailure(
                FileTagWriteMessages.STAGE_STREAM_WRITE,
                "待写任务缺少私有工作目录，未写入；原文件未改动",
                originalIntact = true,
            )
            return
        }
        fileTagWorkDir = workDir

        // 授权回调进来先检查/再生临时文件；即使授权期间临时文件被清理也能从备份或原文件恢复后继续。
        val (prepared, prepareError) = ensurePreparedForPending(pending, target)
        if (prepared == null) {
            finishFileTagFailure(
                FileTagWriteMessages.STAGE_REGENERATE,
                prepareError.ifBlank { "临时文件缺失且自动再生失败，未写入；原文件未改动" },
                originalIntact = true,
            )
            return
        }
        val pendingNow = fileTagPending ?: pending
        _fileTagWrite.value = _fileTagWrite.value.copy(writing = true, waitingAuthorization = false)
        logFileTagStage(
            FileTagWriteMessages.STAGE_STREAM_WRITE,
            "临时文件就绪：${prepared.tempFile.absolutePath}（${prepared.tempFile.length()}B）；开始截断流式写入授权 URI=$uri",
        )
        val extension = prepared.tempFile.extension.ifBlank { "bin" }
        val outcome = withContext(Dispatchers.IO) {
            val written = LocalFileTagStorage.writeBytesToUri(app, uri, prepared.tempFile)
            if (!written.success) {
                logFileTagStage(FileTagWriteMessages.STAGE_STREAM_WRITE, "流式写入失败：${written.message}")
                return@withContext AuthorizedWriteOutcome(
                    false,
                    FileTagWriteMessages.STAGE_STREAM_WRITE,
                    "写入授权 URI 失败：${written.message.ifBlank { "未知 I/O 错误" }}",
                    originalMayBeModified = written.modified,
                )
            }
            logFileTagStage(FileTagWriteMessages.STAGE_STREAM_WRITE, "流式写入完成，开始读回核对")
            val verifyFile = File(workDir, "verify.$extension")
            if (!LocalFileTagStorage.copyUriToFile(app, uri, verifyFile)) {
                logFileTagStage(FileTagWriteMessages.STAGE_VERIFY, "写入后无法读回文件进行核对")
                return@withContext AuthorizedWriteOutcome(
                    false,
                    FileTagWriteMessages.STAGE_VERIFY,
                    "写入后无法读回文件进行核对",
                )
            }
            if (verifyFile.length() != prepared.tempFile.length()) {
                val msg = "写入后文件大小不一致（应为 ${prepared.tempFile.length()} 字节，实际 ${verifyFile.length()} 字节）"
                logFileTagStage(FileTagWriteMessages.STAGE_VERIFY, msg)
                return@withContext AuthorizedWriteOutcome(false, FileTagWriteMessages.STAGE_VERIFY, msg)
            }
            val snapshot = AudioFileTagWriter.read(verifyFile)
            if (snapshot == null) {
                logFileTagStage(FileTagWriteMessages.STAGE_VERIFY, "写入后无法解析文件标签")
                return@withContext AuthorizedWriteOutcome(
                    false,
                    FileTagWriteMessages.STAGE_VERIFY,
                    "写入后无法解析文件标签",
                )
            }
            val mismatch = FileTagWritePreparer.verifySnapshot(snapshot, pendingNow.values, pendingNow.options, pendingNow.old)
            if (mismatch != null) {
                val msg = "写入后读回核对失败：$mismatch"
                logFileTagStage(FileTagWriteMessages.STAGE_VERIFY, msg)
                return@withContext AuthorizedWriteOutcome(false, FileTagWriteMessages.STAGE_VERIFY, msg, snapshot)
            }
            if (!LocalFileTagStorage.isDecodable(app, verifyFile)) {
                logFileTagStage(FileTagWriteMessages.STAGE_VERIFY, "写入后音频解码校验失败")
                return@withContext AuthorizedWriteOutcome(
                    false,
                    FileTagWriteMessages.STAGE_VERIFY,
                    "写入后音频解码校验失败",
                    snapshot,
                )
            }
            logFileTagStage(
                FileTagWriteMessages.STAGE_VERIFY,
                "读回核对通过：字段/封面=${snapshot.coverBytes}B/歌词=${snapshot.lyrics.length}字（时间轴=${snapshot.timedLyrics}）/大小=${verifyFile.length()}B/解码=OK",
            )
            AuthorizedWriteOutcome(true, FileTagWriteMessages.STAGE_VERIFY, "", snapshot)
        }
        if (outcome.success && outcome.snapshot != null) {
            logFileTagStage(
                FileTagWriteMessages.STAGE_VERIFY,
                "写入成功，刷新本地曲库与 MediaStore",
            )
            completeFileTagSuccess(
                outcome.snapshot,
                target.file,
                uri,
                "已通过系统授权写入原文件，读回核对字段、封面、歌词和解码校验通过",
            )
            return
        }

        if (!outcome.originalMayBeModified) {
            logFileTagStage(
                FileTagWriteMessages.STAGE_RESTORE_BACKUP,
                "写入在打开输出流/截断之前就失败，原文件未发生改动，无需恢复",
            )
            finishFileTagFailure(
                outcome.stage,
                "${outcome.message}；原文件未被改动",
                originalIntact = true,
                snapshot = outcome.snapshot,
            )
            return
        }

        // 写入阶段可能已经动过原文件：先核对当前 URI 内容的 SHA-256；不一致再用完整备份恢复并复核。
        logFileTagStage(
            FileTagWriteMessages.STAGE_RESTORE_BACKUP,
            "写入/核对失败（${outcome.stage}：${outcome.message}），开始核对原文件 SHA-256，必要时用备份恢复",
        )
        val restore = withContext(Dispatchers.IO) {
            val preCheckFile = File(workDir, "pre-restore-check.$extension")
            val copiedBefore = LocalFileTagStorage.copyUriToFile(app, uri, preCheckFile)
            val beforeDigest = if (copiedBefore) LocalFileTagStorage.sha256(preCheckFile) else ""
            if (copiedBefore && beforeDigest == pendingNow.sourceDigest) {
                logFileTagStage(FileTagWriteMessages.STAGE_RESTORE_BACKUP, "当前原文件 SHA-256 已与写入前一致，无需重写备份")
                return@withContext AuthorizedRestoreOutcome(true, true, "", beforeDigest)
            }
            val restoreAttempt = LocalFileTagStorage.writeBytesToUri(app, uri, prepared.backupFile)
            val checkFile = File(workDir, "restore-verify.$extension")
            val copied = LocalFileTagStorage.copyUriToFile(app, uri, checkFile)
            val actualDigest = if (copied) LocalFileTagStorage.sha256(checkFile) else ""
            val digestOk = copied && actualDigest == pendingNow.sourceDigest
            AuthorizedRestoreOutcome(
                intact = digestOk,
                wasAlreadyIntact = false,
                message = restoreAttempt.message,
                actualDigest = actualDigest,
            )
        }
        if (restore.intact) {
            if (restore.wasAlreadyIntact) {
                logFileTagStage(FileTagWriteMessages.STAGE_RESTORE_BACKUP, "原文件当前内容与写入前一致，未被修改")
                finishFileTagFailure(
                    outcome.stage,
                    "${outcome.message}；原文件 SHA-256 与写入前一致，未被修改",
                    originalIntact = true,
                    snapshot = outcome.snapshot,
                )
            } else {
                logFileTagStage(FileTagWriteMessages.STAGE_RESTORE_BACKUP, "备份恢复完成，恢复后 SHA-256 与写入前一致")
                finishFileTagFailure(
                    outcome.stage,
                    "${outcome.message}；已用备份恢复原文件（SHA-256 与写入前一致），原文件完好",
                    originalIntact = true,
                    snapshot = outcome.snapshot,
                )
            }
        } else {
            logFileTagStage(
                FileTagWriteMessages.STAGE_RESTORE_BACKUP,
                "恢复失败：${restore.message.ifBlank { "恢复后 SHA-256 不一致（实际=${restore.actualDigest.take(12)}…，应为=${pendingNow.sourceDigest.take(12)}…）" }}",
            )
            val backupPath = prepared.backupFile.absolutePath
            finishFileTagFailure(
                FileTagWriteMessages.STAGE_RESTORE_BACKUP,
                "${outcome.message}；且自动恢复原文件失败（${restore.message.ifBlank { "恢复后校验不一致" }}；当前 SHA-256=${restore.actualDigest.take(12)}…，应为=${pendingNow.sourceDigest.take(12)}…）。原文件备份保留在应用私有目录：$backupPath；请从备份恢复或重新导入该文件",
                originalIntact = false,
                retainBackup = true,
                snapshot = outcome.snapshot,
            )
        }
    }

    fun dismissFileTagWrite() {
        fileTagJob?.cancel()
        logFileTagStage(FileTagWriteMessages.STAGE_CLEANUP, "用户关闭写入弹窗/取消本次待写任务，清理私有临时文件与状态")
        cleanupFileTagSession(deleteFiles = true)
        _fileTagWrite.value = FileTagWriteUiState()
    }

    fun dismissMetadataMatch() {
        metadataJob?.cancel()
        _metadataMatch.value = MetadataMatchUiState()
    }

    suspend fun artistInfo(name: String): ArtistInfo? = withContext(Dispatchers.IO) { metadataRepository.artist(name) }

    suspend fun ensureArtistInfo(name: String): ArtistInfo? = withContext(Dispatchers.IO) { metadataRepository.ensureArtist(name) }

    suspend fun neteaseArtistIdFor(track: Track, name: String): Long? {
        val songId = track.id.removePrefix("ncm:").toLongOrNull()?.takeIf { track.id.startsWith("ncm:") } ?: return null
        val song = runCatching { netease.song(songId) }.getOrNull() ?: return null
        val index = song.artists.indexOfFirst { it.trim().equals(name.trim(), ignoreCase = true) }
        return if (index >= 0) song.artistIds.getOrNull(index) else song.artistIds.firstOrNull()
    }

    suspend fun albumInfo(title: String, artist: String): AlbumInfo? =
        withContext(Dispatchers.IO) { metadataRepository.album(title, artist) }

    fun saveArtistInfo(name: String, bio: String, image: Uri?) {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val current = metadataRepository.artist(name)
                    val path = image?.let { metadataRepository.saveImage("artist", name, readImage(it)) } ?: current?.imagePath
                    metadataRepository.saveArtist(ArtistInfo(name, path, bio.trim(), MetadataSource.LOCAL, edited = true))
                }
                message.value = "已保存歌手资料"
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                message.value = "保存失败：图片无效或无法读取"
            }
        }
    }

    fun saveAlbumInfo(title: String, artist: String, description: String, releaseDate: String, image: Uri?) {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val current = metadataRepository.album(title, artist)
                    val path = image?.let { metadataRepository.saveImage("album", "$artist\u0000$title", readImage(it)) } ?: current?.coverPath
                    metadataRepository.saveAlbum(
                        AlbumInfo(
                            title = title,
                            artist = artist,
                            coverPath = path,
                            description = description.trim(),
                            releaseDate = releaseDate.trim(),
                            genre = current?.genre.orEmpty(),
                            source = MetadataSource.LOCAL,
                            edited = true,
                        ),
                    )
                }
                message.value = "已保存专辑资料"
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                message.value = "保存失败：图片无效或无法读取"
            }
        }
    }

    private fun readImage(uri: Uri): ByteArray {
        val resolver = getApplication<Application>().contentResolver
        val source = android.graphics.ImageDecoder.createSource(resolver, uri)
        val bitmap = android.graphics.ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val longest = maxOf(info.size.width, info.size.height).coerceAtLeast(1)
            val scale = (1400f / longest).coerceAtMost(1f)
            decoder.setTargetSize((info.size.width * scale).toInt().coerceAtLeast(1), (info.size.height * scale).toInt().coerceAtLeast(1))
            decoder.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
        }
        return java.io.ByteArrayOutputStream().use { out ->
            bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, out)
            bitmap.recycle()
            out.toByteArray()
        }
    }

    fun retryPlayback() = playback.retryCurrent()

    fun importCustomFont(uri: Uri) {
        if (fontImportJob?.isActive == true) return
        fontImportJob = viewModelScope.launch {
            try {
                val font = withContext(Dispatchers.IO) { copyFont(uri) }
                val previous = settingsRepository.settings.value.lyricFontPath
                settingsRepository.setLyricFontPath(font.absolutePath)
                if (previous != null && previous != font.absolutePath) {
                    withContext(Dispatchers.IO) { privateFont(previous)?.delete() }
                }
                message.value = "已导入字体"
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                message.value = when {
                    error.message?.contains("256 MB", ignoreCase = true) == true -> "字体文件超过 256 MB"
                    error.message?.contains("Android 版本", ignoreCase = true) == true -> "当前系统不支持该字体格式"
                    else -> "字体导入失败：字体文件无效或无法读取"
                }
            }
        }
    }

    fun clearCustomFont() {
        val previous = settingsRepository.settings.value.lyricFontPath ?: return
        settingsRepository.setLyricFontPath(null)
        viewModelScope.launch(Dispatchers.IO) { privateFont(previous)?.delete() }
        message.value = "已恢复默认字体"
    }

    private fun privateFont(path: String): File? {
        val directory = File(getApplication<Application>().filesDir, "fonts").canonicalFile
        return File(path).canonicalFile.takeIf { it.parentFile == directory }
    }

    private fun copyFont(uri: Uri): File {
        val context = getApplication<Application>()
        val directory = File(context.filesDir, "fonts").apply { mkdirs() }
        val temporary = File.createTempFile("import-", ".tmp", directory)
        try {
            val input = context.contentResolver.openInputStream(uri) ?: error("无法打开字体文件")
            input.use { source -> temporary.outputStream().use { target ->
                val buffer = ByteArray(8 * 1024)
                var count = 0L
                while (true) {
                    val read = source.read(buffer)
                    if (read < 0) break
                    count += read
                    require(count <= MAX_FONT_BYTES) { "字体文件超过 256 MB" }
                    target.write(buffer, 0, read)
                }
                require(count >= 4) { "字体文件为空" }
            } }
            val header = ByteArray(4)
            DataInputStream(FileInputStream(temporary)).use { it.readFully(header) }
            val type = when {
                header.contentEquals(byteArrayOf(0, 1, 0, 0)) -> "ttf"
                header.decodeToString() == "OTTO" -> "otf"
                header.decodeToString() == "wOFF" -> "woff"
                header.decodeToString() == "wOF2" -> "woff2"
                header.decodeToString() == "ttcf" -> "ttc"
                else -> error("字体文件无效")
            }
            if (type == "ttc" && android.os.Build.VERSION.SDK_INT < 26) {
                error("当前 Android 版本无法读取 TTC 字体")
            }
            if (type in setOf("ttf", "otf", "ttc")) {
                if (android.os.Build.VERSION.SDK_INT >= 26) {
                    android.graphics.Typeface.Builder(temporary)
                        .setTtcIndex(0)
                        .build()
                } else {
                    android.graphics.Typeface.createFromFile(temporary)
                }
            }
            val destination = File(directory, "custom-${UUID.randomUUID()}.$type")
            check(temporary.renameTo(destination)) { "无法保存字体文件" }
            return destination
        } finally {
            temporary.delete()
        }
    }

    fun showLyrics(show: Boolean) {
        lyricsVisible.value = show
        if (show && destination.value != AppDestination.NOW_PLAYING) navigateTo(AppDestination.NOW_PLAYING)
    }


    private fun openPlayerIfCurrent(track: Track): Boolean {
        if (listenTogether.state.value.room != null) return false
        val current = playback.state.value
        if (!com.olbyine.music.data.LxTrackRouting.sameRoute(track.id, track.uri, current.currentMediaId, current.currentUri)) return false
        if (settingsRepository.settings.value.openPlayerOnPlay) navigateTo(AppDestination.NOW_PLAYING)
        return true
    }

    private fun openPlayerForPlayback() {
        if (settingsRepository.settings.value.openPlayerOnPlay) navigateTo(AppDestination.NOW_PLAYING)
    }

    fun setOpenPlayerOnPlay(value: Boolean) = settingsRepository.setOpenPlayerOnPlay(value)

    fun playTrack(track: Track) {
        if (listenTogether.state.value.room != null) {
            val visible = uiState.value.visibleTracks.ifEmpty { uiState.value.tracks }.toList()
            val queue = visible.takeIf { items -> items.any { it.id == track.id && it.uri == track.uri } } ?: listOf(track)
            val index = queue.indexOfFirst { it.id == track.id && it.uri == track.uri }
            val origin = _playOrigin.value
            if (listenTogether.requestPlayback(track) { playTracksUnchecked(queue, index, origin) }) return
        }
        if (openPlayerIfCurrent(track)) return
        playTrackUnchecked(track)
    }

    private fun playTrackUnchecked(track: Track) {
        val queue = uiState.value.visibleTracks.ifEmpty { uiState.value.tracks }
        val index = queue.indexOfFirst { it.id == track.id }.takeIf { it >= 0 } ?: 0
        playback.playQueue(queue, index)
        openPlayerForPlayback()
    }

    fun playTracks(tracks: List<Track>, index: Int, origin: PlayOrigin? = null) {
        if (tracks.isEmpty() || index !in tracks.indices) return
        val snapshot = tracks.toList()
        if (listenTogether.requestPlayback(snapshot[index]) { playTracksUnchecked(snapshot, index, origin) }) return
        if (openPlayerIfCurrent(tracks[index])) return
        playTracksUnchecked(tracks, index, origin)
    }

    private fun playTracksUnchecked(tracks: List<Track>, index: Int, origin: PlayOrigin?) {
        val currentKind = _playOrigin.value?.kind
        if (origin != null || currentKind == "folder" || currentKind == "playlist" || currentKind == "album") {
            setPlayOrigin(origin)
        }
        playback.playQueue(tracks, index)
        openPlayerForPlayback()
    }

    fun togglePlayPause() = playback.togglePlayPause()
    fun skipNext() = playback.skipNext()
    fun skipPrevious() = playback.skipPrevious()
    fun playQueueIndex(index: Int) = playback.playQueueIndex(index)
    fun removeQueueIndex(index: Int) = playback.removeQueueIndex(index)
    fun moveQueueItem(from: Int, to: Int) = playback.moveQueueItem(from, to)

    /** 队列面板拖动排序：位置按「播放顺序」计（随机模式下只改随机顺序）。 */
    fun moveQueueInPlayOrder(from: Int, to: Int) = playback.moveInPlayOrder(from, to)

    fun playNext(tracks: List<Track>) {
        if (listenTogether.state.value.room != null && tracks.firstOrNull()?.let { selected -> listenTogether.requestPlayback(selected) { playNext(tracks) } } == true) return
        onlineTracks.value = onlineTracks.value + tracks.filter(Track::isOnline).associateBy(Track::id)
        playback.insertNext(tracks)
        showMessage(if (tracks.size == 1) "将在下一首播放" else "${tracks.size} 首将在接下来播放")
    }

    fun enqueue(tracks: List<Track>) {
        if (listenTogether.state.value.room != null && tracks.firstOrNull()?.let { selected -> listenTogether.requestPlayback(selected) { enqueue(tracks) } } == true) return
        onlineTracks.value = onlineTracks.value + tracks.filter(Track::isOnline).associateBy(Track::id)
        playback.enqueue(tracks)
        showMessage(if (tracks.size == 1) "已加入播放列表" else "已加入 ${tracks.size} 首")
    }
    fun seekTo(positionMs: Long) = playback.seekTo(positionMs)
    fun cycleRepeatMode() = playback.cycleRepeatMode()
    fun toggleShuffle() = playback.toggleShuffle()
    fun setPlaybackSpeed(speed: Float) = playback.setPlaybackSpeed(speed)

    private fun importOptions(): com.olbyine.music.data.ImportOptions {
        val settings = settingsRepository.settings.value
        return com.olbyine.music.data.ImportOptions(
            minDurationMs = settings.importMinDurationSec * 1_000L,
            skipDuplicates = settings.importSkipDuplicates,
        )
    }

    fun importAudio(uris: List<Uri>) {
        if (uris.isEmpty() || importing.value) return
        viewModelScope.launch {
            importing.value = true
            library.loaded.first { it }
            val existingTrackIds = library.tracks.value.mapTo(mutableSetOf()) { it.id }
            val app = getApplication<Application>()
            val names = uris.associateWith { displayNameOf(it) }
            val ncm = uris.filter { names[it].orEmpty().endsWith(".ncm", ignoreCase = true) }
            val plain = uris.filterNot { names[it].orEmpty().endsWith(".ncm", ignoreCase = true) }
            val converted = mutableListOf<Uri>()
            var failed = 0
            ncm.forEachIndexed { index, uri ->
                message.value = "正在转换 NCM ${index + 1}/${ncm.size}"
                val produced = withContext(Dispatchers.IO) { convertNcm(app, uri) }
                if (produced == null) failed += 1 else converted += produced
            }
            val report = library.importAudio(plain + converted, importOptions())
            importing.value = false
            message.value = when {
                ncm.isEmpty() -> report.message + report.errors.firstOrNull()?.let { "：$it" }.orEmpty()
                failed > 0 -> "已转换 ${converted.size} 首 NCM（$failed 首失败）· ${report.message}"
                else -> "已转换 ${converted.size} 首 NCM 到 Download/Olbyine · ${report.message}"
            }
            viewModelScope.launch { enqueueAutomaticLyrics(existingTrackIds) }
            completeMetadata(report.importedIds)
        }
    }

    private fun displayNameOf(uri: Uri): String = runCatching {
        getApplication<Application>().contentResolver
            .query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
    }.getOrNull().orEmpty()

    fun importFolder(uri: Uri?) {
        if (uri == null || importing.value) return
        viewModelScope.launch {
            importing.value = true
            library.loaded.first { it }
            val existingTrackIds = library.tracks.value.mapTo(mutableSetOf()) { it.id }
            val report = library.importFolder(uri, importOptions())
            importing.value = false
            message.value = report.message + report.errors.firstOrNull()?.let { "：$it" }.orEmpty()
            viewModelScope.launch { enqueueAutomaticLyrics(existingTrackIds) }
            completeMetadata(report.importedIds)
        }
    }

    private val _scanFolders = MutableStateFlow<List<com.olbyine.music.data.MusicLibraryRepository.ScanFolder>>(emptyList())

    val scanFolders: StateFlow<List<com.olbyine.music.data.MusicLibraryRepository.ScanFolder>> = _scanFolders

    fun refreshScanFolders() {
        viewModelScope.launch(Dispatchers.IO) { _scanFolders.value = library.grantedFolders() }
    }

    fun addScanFolder(uri: Uri?) {
        uri ?: return
        viewModelScope.launch(Dispatchers.IO) {
            library.grantFolder(uri)
            _scanFolders.value = library.grantedFolders()
        }
    }

    fun removeScanFolder(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            library.removeFolder(uri)
            _scanFolders.value = library.grantedFolders()
        }
    }

    suspend fun subfolders(treeUri: Uri, documentId: String?) = library.subfolders(treeUri, documentId)

    fun importFolders(targets: List<com.olbyine.music.data.MusicLibraryRepository.ScanTarget>) {
        if (targets.isEmpty() || importing.value) return
        viewModelScope.launch {
            importing.value = true
            library.loaded.first { it }
            val existingTrackIds = library.tracks.value.mapTo(mutableSetOf()) { it.id }
            val report = library.importFolders(targets, importOptions())
            importing.value = false
            message.value = report.message.ifBlank { "没有导入新歌曲" } + report.errors.firstOrNull()?.let { "：$it" }.orEmpty()
            viewModelScope.launch { enqueueAutomaticLyrics(existingTrackIds) }
            completeMetadata(report.importedIds)
        }
    }

    val webDav: com.olbyine.music.data.WebDavRepository get() = app.webDav

    fun importWebDav(server: com.olbyine.music.data.WebDavServer, folderUrl: String) {
        if (importing.value) return
        viewModelScope.launch {
            importing.value = true
            library.loaded.first { it }
            val existingTrackIds = library.tracks.value.mapTo(mutableSetOf()) { it.id }
            val report = library.importWebDav({ onFound -> app.webDav.collectAudio(server, folderUrl, onFound = onFound) }, importOptions())
            importing.value = false
            message.value = report.message.ifBlank { "没有导入新歌曲" } + report.errors.firstOrNull()?.let { "：$it" }.orEmpty()
            viewModelScope.launch { enqueueAutomaticLyrics(existingTrackIds) }
            completeMetadata(report.importedIds)
        }
    }

    fun playWebDav(server: com.olbyine.music.data.WebDavServer, entries: List<com.olbyine.music.data.WebDavEntry>, index: Int) {
        val known = library.tracks.value.associateBy(Track::uri)
        val tracks = entries.map { entry ->
            known[entry.url] ?: run {
                val base = entry.name.substringBeforeLast('.')
                val parts = base.split(Regex("\\s+[-–—]\\s+"), limit = 2)
                Track(
                    id = "dav:" + entry.url.hashCode().toUInt().toString(16) + entry.size.toString(16),
                    uri = entry.url,
                    title = if (parts.size == 2) parts[1].trim() else base,
                    artist = if (parts.size == 2) parts[0].trim() else server.name,
                    album = "WebDAV",
                    durationMs = 0L,
                    displayName = entry.name,
                    mimeType = entry.contentType,
                    sizeBytes = entry.size,
                    coverPath = null,
                    lyrics = null,
                    wordLyrics = null,
                    translationLyrics = null,
                    romanLyrics = null,
                    lyricsSource = null,
                    lyricsFormat = null,
                    lyricsConfidence = null,
                    lyricsInstrumental = false,
                    lyricsLookupAt = 0L,
                    lyricsLookupStatus = null,
                    favorite = false,
                    addedAt = 0L,
                )
            }
        }
        onlineTracks.value = onlineTracks.value + tracks.filter { it.id.startsWith("dav:") }.associateBy(Track::id)
        playTracks(tracks, index)
    }

    private fun cacheDirectories(): List<File> {
        val app = getApplication<Application>()
        return listOf(
            File(app.cacheDir, "external-covers"),
            File(app.cacheDir, "remote-art"),
            File(app.cacheDir, "ncm-lists"),
            File(app.filesDir, "meta"),
            File(app.filesDir, "nim"),
        )
    }

    private fun readableSize(bytes: Long): String {
        if (bytes < 1024) return "$bytes B"
        val units = listOf("KB", "MB", "GB")
        var value = bytes / 1024.0
        var index = 0
        while (value >= 1024 && index < units.lastIndex) {
            value /= 1024
            index++
        }
        return "%.1f %s".format(value, units[index])
    }

    suspend fun storedCoverBytes(): Long = withContext(Dispatchers.IO) {
        (getApplication<Application>() as OlbyineApplication).musicLibrary.storedCoverBytes()
    }

    fun clearCopiedCovers(onFreed: (Long) -> Unit) {
        viewModelScope.launch {
            val freed = (getApplication<Application>() as OlbyineApplication).musicLibrary.dropStoredCovers()
            onFreed(freed)
        }
    }

    suspend fun cacheUsageBytes(): Long = withContext(Dispatchers.IO) {
        val motion = runCatching { (getApplication<Application>() as OlbyineApplication).motionCache.cacheSpace }.getOrDefault(0L)
        motion + cacheDirectories().sumOf { dir -> dir.walkTopDown().filter { it.isFile }.sumOf { it.length() } }
    }

    fun clearCaches() {
        viewModelScope.launch(Dispatchers.IO) {
            val motionFreed = runCatching {
                val cache = (getApplication<Application>() as OlbyineApplication).motionCache
                val before = cache.cacheSpace
                cache.keys.toList().forEach { key -> runCatching { cache.removeResource(key) } }
                (before - cache.cacheSpace).coerceAtLeast(0L)
            }.getOrDefault(0L)
            var freed = motionFreed
            cacheDirectories().forEach { dir ->
                freed += dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
                runCatching { dir.deleteRecursively() }
            }
            val text = if (freed > 0L) "已清理 ${readableSize(freed)} 缓存" else "没有需要清理的缓存"
            withContext(Dispatchers.Main) { message.value = text }
        }
    }

    fun rescanLibraryTags() {
        if (importing.value) return
        viewModelScope.launch {
            importing.value = true
            val count = runCatching { library.rescanTags(onlyMissing = false) }.getOrDefault(0)
            runCatching { library.repairMisreadTags() }
            importing.value = false
            message.value = "已重新扫描 $count 首歌曲的曲目信息"
        }
    }

    private var completionJob: Job? = null
    private val completionQueue = java.util.concurrent.ConcurrentLinkedDeque<String>()

    private fun completeMetadata(ids: List<String>, force: Boolean = false) {
        if (ids.isEmpty() || (!force && !settingsRepository.settings.value.autoCompleteMetadata)) return
        completionQueue.addAll(ids)
        if (completionJob?.isActive == true) return
        completionJob = viewModelScope.launch(Dispatchers.IO) {
            val seenArtists = HashSet<String>()
            while (true) {
                val id = completionQueue.pollFirst() ?: break
                val track = library.tracks.value.firstOrNull { it.id == id } ?: continue
                runCatching { completeOne(track, seenArtists) }
                delay(600)
            }
        }
    }

    private suspend fun completeOne(track: Track, seenArtists: MutableSet<String>) {
        val unknownArtist = track.artist.isBlank() || track.artist == "未知艺术家"
        val unknownAlbum = track.album.isBlank() || track.album == "未知专辑"
        val artistKey = track.artist.split(" / ", "/", "、", ";", "&").first().trim()
        val needsArtistInfo = !unknownArtist && artistKey !in seenArtists && metadataRepository.artist(artistKey) == null
        if (track.coverPath != null && !unknownArtist && !unknownAlbum && !needsArtistInfo) return
        val candidates = metadataRepository.search(track.title, track.artist.takeUnless { unknownArtist }.orEmpty(), track.album.takeUnless { unknownAlbum }.orEmpty())
        fun agrees(candidate: MetadataCandidate) = candidateAgrees(track, candidate)
        val best = listOf(MetadataSource.NETEASE, MetadataSource.APPLE, MetadataSource.QQ)
            .firstNotNullOfOrNull { source -> candidates.firstOrNull { it.source == source && agrees(it) } } ?: return
        if (track.coverPath == null && best.coverUrl != null) {
            runCatching { library.setCover(track.id, metadataRepository.downloadCover(best)) }
        }
        if (unknownArtist || unknownAlbum) {
            library.updateMetadata(
                track.id,
                track.title,
                if (unknownArtist) best.artist.ifBlank { track.artist } else track.artist,
                if (unknownAlbum) best.album.ifBlank { track.album } else track.album,
            )
        }
        if (needsArtistInfo || unknownArtist) {
            seenArtists += artistKey
            runCatching {
                metadataRepository.applyDetails(
                    best,
                    localArtist = if (unknownArtist) best.artist else track.artist,
                    localAlbum = if (unknownAlbum) best.album else track.album,
                )
            }
        }
    }

    private fun candidateAgrees(track: Track, candidate: MetadataCandidate): Boolean {
        val n = OnlineMetadataRepository::normalize
        val unknownArtist = track.artist.isBlank() || track.artist == "未知艺术家"
        if (n(candidate.title) != n(track.title) &&
            n(candidate.title.replace(Regex("[(（\\[【].*?[)）\\]】]"), "")) != n(track.title.replace(Regex("[(（\\[【].*?[)）\\]】]"), ""))
        ) return false
        if (!unknownArtist) {
            val local = n(track.artist)
            val remote = n(candidate.artist)
            if (local.isNotBlank() && remote.isNotBlank() && !local.contains(remote) && !remote.contains(local) &&
                candidate.artist.split(" / ", "/", "、", ",").none { local.contains(n(it)) && n(it).length >= 2 }
            ) return false
        }
        val duration = candidate.durationMs
        return duration == null || track.durationMs <= 0 || abs(duration - track.durationMs) <= 8_000
    }

    private val autoDetailsTried = HashSet<String>()

    fun autoDetails(track: Track) {
        if (!autoDetailsTried.add(track.id)) return
        viewModelScope.launch(Dispatchers.IO) {
            val songId = track.id.removePrefix("ncm:").toLongOrNull()?.takeIf { track.id.startsWith("ncm:") }
            if (songId != null) {
                runCatching {
                    val song = netease.song(songId) ?: return@runCatching
                    val candidate = MetadataCandidate(
                        source = MetadataSource.NETEASE,
                        title = song.title,
                        artist = song.artist,
                        album = song.album,
                        coverUrl = song.coverUrl,
                        artistId = song.artistIds.firstOrNull()?.toString(),
                        albumId = song.albumId.takeIf { it > 0 }?.toString(),
                        durationMs = song.durationMs,
                    )
                    metadataRepository.applyDetails(candidate, localArtist = track.artist, localAlbum = track.album)
                }
                return@launch
            }
            runCatching {
                val unknownArtist = track.artist.isBlank() || track.artist == "未知艺术家"
                val unknownAlbum = track.album.isBlank() || track.album == "未知专辑"
                val artistKey = track.artist.split(" / ", "/", "、", ";", "&").first().trim()
                val needArtist = !unknownArtist && metadataRepository.artist(artistKey) == null
                val needAlbum = !unknownAlbum && metadataRepository.album(track.album, track.artist).let { it == null || (it.coverPath == null && it.description.isBlank()) }
                val needCover = !track.isOnline && track.uri.isNotBlank() && track.coverPath == null
                if (!needArtist && !needAlbum && !needCover) return@runCatching
                val candidates = metadataRepository.search(track.title, track.artist.takeUnless { unknownArtist }.orEmpty(), track.album.takeUnless { unknownAlbum }.orEmpty())
                val best = listOf(MetadataSource.NETEASE, MetadataSource.APPLE, MetadataSource.QQ)
                    .firstNotNullOfOrNull { source -> candidates.firstOrNull { it.source == source && candidateAgrees(track, it) } } ?: return@runCatching
                if (needCover && best.coverUrl != null) runCatching { library.setCover(track.id, metadataRepository.downloadCover(best)) }
                if (needArtist || needAlbum) metadataRepository.applyDetails(best, localArtist = track.artist, localAlbum = track.album)
            }
        }
    }
    fun completeLibraryMetadata() {
        val ids = library.tracks.value.filter {
            it.coverPath == null || it.artist == "未知艺术家" || it.album == "未知专辑"
        }.map { it.id }
        if (ids.isEmpty()) {
            message.value = "所有歌曲都有封面和信息"
            return
        }
        message.value = "正在为 ${ids.size} 首歌曲补全封面与信息…"
        completeMetadata(ids, force = true)
    }

    private val _albumRequest = MutableStateFlow<String?>(null)
    val albumRequest: StateFlow<String?> = _albumRequest

    fun openAlbumOf(track: Track) {
        // 专辑会按专辑名合并，key 不一定等于这首歌自己的「专辑名 + 专辑艺术家」，直接找它所在的那张
        _albumRequest.value = buildAlbums(library.tracks.value).firstOrNull { album -> album.tracks.any { it.id == track.id } }?.key
            ?: (OnlineMetadataRepository.normalize(track.album) + "\u0000" + OnlineMetadataRepository.normalize(track.albumOwner))
        collapseNowPlaying()
        navigateTo(AppDestination.LIBRARY)
    }

    fun consumeAlbumRequest() {
        _albumRequest.value = null
    }

    private val _composerRequest = MutableStateFlow<String?>(null)
    val composerRequest: StateFlow<String?> = _composerRequest

    fun openComposerOf(track: Track) {
        openComposerNamed(com.olbyine.music.data.ComposerTags.split(track.composer).firstOrNull().orEmpty())
    }

    fun openComposerNamed(name: String) {
        val composer = name.trim()
        if (composer.isEmpty()) {
            message.value = "这首歌没有作曲人信息"
            return
        }
        _composerRequest.value = composer
        collapseNowPlaying()
        navigateTo(AppDestination.LIBRARY)
    }

    fun consumeComposerRequest() {
        _composerRequest.value = null
    }

    fun deleteTracks(ids: Collection<String>) {
        if (ids.isEmpty()) return
        viewModelScope.launch {
            ids.forEach { playback.removeTrack(it) }
            library.deleteMany(ids)
            message.value = "已从音乐库移除 ${ids.size} 首歌曲"
        }
    }

    fun addTracksToPlaylist(playlistId: String, ids: List<String>) = libraryAction {
        ids.forEach { library.addToPlaylist(playlistId, it) }
        message.value = "已加入歌单（${ids.size} 首）"
    }

    fun importLyrics(uris: List<Uri>, trackId: String? = null) {
        if (uris.isEmpty() || importing.value) return
        viewModelScope.launch {
            importing.value = true
            val report = library.importLyrics(uris, trackId)
            importing.value = false
            message.value = report.message + report.errors.firstOrNull()?.let { "：$it" }.orEmpty()
        }
    }

    fun searchOnlineLyrics(track: Track?) = searchOnlineLyrics(track, LyricsSearchSource.ALL)

    fun searchOnlineLyrics(track: Track?, source: LyricsSearchSource) {
        if (track == null) return
        val query = LyricsMatcher.prepare(track)
        startManualLyricsSearch(track, source, query.title, query.artist)
    }

    fun updateOnlineLyricsQuery(title: String, artist: String) {
        val current = onlineLyrics.value
        if (!current.visible) return
        cancelManualLyricsSearch()
        onlineLyrics.value = current.copy(
            queryTitle = title,
            queryArtist = artist,
            searching = false,
            downloading = false,
            candidates = emptyList(),
            message = null,
        )
    }

    private var lyricsSearchTrack: Track? = null

    private fun lyricsTrack(id: String?): Track? =
        library.tracks.value.firstOrNull { it.id == id } ?: lyricsSearchTrack?.takeIf { it.id == id }

    private fun startManualLyricsSearch(track: Track, source: LyricsSearchSource, title: String, artist: String) {
        cancelManualLyricsSearch()
        lyricsSearchTrack = track
        val request = manualLyricsRequest
        onlineLyrics.value = OnlineLyricsUiState(
            trackId = track.id,
            visible = true,
            selectedSource = source,
            queryTitle = title,
            queryArtist = artist,
            searching = title.trim().isNotBlank(),
            message = if (title.trim().isBlank()) "请输入歌曲名后搜索" else null,
        )
        if (title.trim().isBlank()) return
        manualLyricsJob = viewModelScope.launch {
            try {
                val result = onlineLyricsRepository.match(
                    track = track,
                    includeCandidates = true,
                    forceSearch = true,
                    source = source,
                    searchTitle = title,
                    searchArtist = artist,
                )
                if (!isCurrentManualLyricsRequest(request, track.id, source)) return@launch
                if (source == LyricsSearchSource.ALL && library.tracks.value.any { it.id == track.id }) {
                    library.markLyricsLookup(track.id, result.status.storageValue)
                    if (!isCurrentManualLyricsRequest(request, track.id, source)) return@launch
                }
                val choices = (listOfNotNull(result.selected) + result.candidates)
                    .distinctBy(LyricsCandidate::id)
                val statusMessage = when {
                    choices.isNotEmpty() -> null
                    result.status == LyricsMatchStatus.UPSTREAM_ERROR && source == LyricsSearchSource.AMLL ->
                        "AMLL 歌词库暂时不可用，请稍后重试"
                    result.status == LyricsMatchStatus.UPSTREAM_ERROR && source == LyricsSearchSource.UNILYRIC ->
                        "UniLyric 歌词源暂时不可用，请检查网络后重试"
                    result.status == LyricsMatchStatus.UPSTREAM_ERROR ->
                        "歌词服务暂时不可用，请检查网络后重试"
                    source == LyricsSearchSource.AMLL -> "AMLL 歌词库没有找到结果，可修改歌曲名重试"
                    source == LyricsSearchSource.UNILYRIC -> "UniLyric 支持的歌词源没有找到结果，可修改歌曲名重试"
                    source == LyricsSearchSource.APPLE_MUSIC && !app.appleMusic.settings.value.hasUserToken ->
                        "需要先在 设置 → Apple Music 里填写 media-user-token（需要有效订阅）"
                    source == LyricsSearchSource.APPLE_MUSIC -> "Apple Music 没有这首歌的歌词"
                    source == LyricsSearchSource.QQ_MUSIC -> "QQ 音乐没有找到这首歌的歌词，可修改歌曲名重试"
                    source == LyricsSearchSource.NETEASE -> "网易云没有找到这首歌的歌词，可修改歌曲名重试"
                    source == LyricsSearchSource.KUGOU -> "酷狗没有找到这首歌的歌词，可修改歌曲名重试"
                    else -> "没有找到匹配度足够的歌词"
                }
                onlineLyrics.value = onlineLyrics.value.copy(
                    searching = false,
                    candidates = choices,
                    message = statusMessage,
                )
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                if (!isCurrentManualLyricsRequest(request, track.id, source)) return@launch
                onlineLyrics.value = onlineLyrics.value.copy(
                    searching = false,
                    candidates = emptyList(),
                    message = when (source) {
                        LyricsSearchSource.AMLL -> "AMLL 歌词库搜索失败：${error.message ?: "网络错误"}"
                        LyricsSearchSource.UNILYRIC -> "UniLyric 搜索失败：${error.message ?: "网络错误"}"
                        LyricsSearchSource.ALL -> "在线歌词搜索失败：${error.message ?: "网络错误"}"
                        LyricsSearchSource.APPLE_MUSIC -> "Apple Music 歌词获取失败：${error.message ?: "网络错误"}"
                        LyricsSearchSource.QQ_MUSIC -> "QQ 音乐搜索失败：${error.message ?: "网络错误"}"
                        LyricsSearchSource.NETEASE -> "网易云搜索失败：${error.message ?: "网络错误"}"
                        LyricsSearchSource.KUGOU -> "酷狗搜索失败：${error.message ?: "网络错误"}"
                    },
                )
            }
        }
    }

    fun selectOnlineLyricsSource(source: LyricsSearchSource) {
        val current = onlineLyrics.value
        if (!current.visible || current.selectedSource == source) return
        val track = lyricsTrack(current.trackId)
        if (track != null) startManualLyricsSearch(track, source, current.queryTitle, current.queryArtist)
        else {
            cancelManualLyricsSearch()
            onlineLyrics.value = current.copy(
                selectedSource = source,
                searching = false,
                candidates = emptyList(),
                message = "歌曲已从音乐库移除",
            )
        }
    }

    fun retryOnlineLyrics() {
        val current = onlineLyrics.value
        val track = lyricsTrack(current.trackId)
        if (track != null) startManualLyricsSearch(track, current.selectedSource, current.queryTitle, current.queryArtist)
        else if (current.visible) onlineLyrics.value = current.copy(
            searching = false,
            candidates = emptyList(),
            message = "歌曲已从音乐库移除",
        )
    }

    fun applyOnlineLyrics(candidate: LyricsCandidate) {
        val current = onlineLyrics.value
        val trackId = current.trackId ?: return
        if (!current.visible || current.searching || current.downloading ||
            current.candidates.none { it.id == candidate.id }
        ) return
        cancelManualLyricsSearch()
        val request = manualLyricsRequest
        onlineLyrics.value = current.copy(downloading = true, message = "正在下载歌词…")
        manualDownloadJob = viewModelScope.launch {
            try {
                val resolved = if (candidate.source == "amll-ttml" && candidate.wordLyrics.isBlank()) {
                    onlineLyricsRepository.downloadAmllCandidate(candidate)
                } else candidate
                if (!isCurrentManualLyricsRequest(request, trackId, current.selectedSource)) return@launch
                if (library.tracks.value.any { it.id == trackId }) {
                    library.storeLyrics(trackId, resolved.toStoredLyrics())
                } else if (_externalLyrics.value.nowPlaying?.key == trackId) {
                    val document = withContext(Dispatchers.Default) {
                        LyricsParser.parseBundle(resolved.lyrics, resolved.wordLyrics, resolved.translationLyrics, resolved.romanLyrics)
                            .copy(rawTtml = listOf(resolved.wordLyrics, resolved.lyrics).firstOrNull { TTML_ROOT.containsMatchIn(it) }, trackId = trackId)
                    }
                    _externalLyrics.value = _externalLyrics.value.copy(document = document, searching = false, message = null)
                } else {
                    app.lyricsHub.setOverride(trackId, resolved.toStoredLyrics())
                }
                if (!isCurrentManualLyricsRequest(request, trackId, current.selectedSource)) return@launch
                onlineLyrics.value = OnlineLyricsUiState()
                message.value = "已使用${candidate.source.displaySource()}歌词"
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                if (!isCurrentManualLyricsRequest(request, trackId, current.selectedSource)) return@launch
                onlineLyrics.value = onlineLyrics.value.copy(
                    downloading = false,
                    message = "歌词下载或保存失败：${error.message ?: "网络错误"}，可重试或选择其他结果",
                )
            }
        }
    }

    fun dismissOnlineLyricsCandidates() {
        cancelManualLyricsSearch()
        onlineLyrics.value = OnlineLyricsUiState()
    }

    private fun cancelManualLyricsSearch() {
        manualLyricsRequest++
        manualLyricsJob?.cancel()
        manualLyricsJob = null
        manualDownloadJob?.cancel()
        manualDownloadJob = null
    }

    private fun isCurrentManualLyricsRequest(request: Long, trackId: String, source: LyricsSearchSource): Boolean {
        val current = onlineLyrics.value
        return request == manualLyricsRequest && current.visible && current.trackId == trackId &&
            current.selectedSource == source
    }

    val navidrome: com.olbyine.music.data.NavidromeClient get() = app.navidrome

    fun playNavidrome(
        songs: List<com.olbyine.music.data.NdSong>,
        index: Int,
        shuffle: Boolean,
        origin: PlayOrigin? = null,
    ) {
        if (songs.isEmpty()) return
        setPlayOrigin(origin)
        val tracks = runCatching { songs.map(app.navidrome::toTrack) }.getOrElse {
            showMessage(it.message ?: "无法播放")
            return
        }
        onlineTracks.value = onlineTracks.value + tracks.associateBy(Track::id)
        if (!shuffle && tracks.getOrNull(index)?.let { openPlayerIfCurrent(it) } == true) return
        if (shuffle) playback.setPlayMode(true, playback.state.value.repeatMode)
        playback.playQueue(tracks, if (shuffle) tracks.indices.random() else index)
    }

    fun toggleFavorite(track: Track) {
        val lxFavoriteId = com.olbyine.music.data.LxTrackRouting.favoriteId(track.id, track.uri)
        if (lxFavoriteId != null) {
            val source = if (lxFavoriteId < 0L) "wy" else "kw"
            val songId = if (lxFavoriteId < 0L) -lxFavoriteId else lxFavoriteId
            val known = _kuwo.value.results.firstOrNull { it.mediaId == track.id }
                ?: _kuwo.value.collection?.songs?.firstOrNull { it.mediaId == track.id }
                ?: _kuwo.value.mine.asSequence().flatMap { it.songs.asSequence() }.firstOrNull { it.mediaId == track.id }
            val song = known ?: com.olbyine.music.data.KuwoSong(
                id = songId,
                title = track.title,
                artist = track.artist,
                album = track.album,
                durationMs = track.durationMs,
                coverUrl = track.artworkUrl ?: track.coverPath,
                albumId = 0L,
                source = source,
            )
            toggleLxFavorite(song)
            return
        }
        if (track.id.startsWith("nd:")) {
            val flipped = track.copy(favorite = !track.favorite)
            onlineTracks.value = onlineTracks.value + (track.id to flipped)
            viewModelScope.launch {
                runCatching { app.navidrome.setStarred(track.id.removePrefix("nd:"), flipped.favorite) }.onFailure {
                    onlineTracks.value = onlineTracks.value + (track.id to track)
                    showMessage(it.message ?: "收藏失败")
                }
            }
            return
        }
        if (track.id.startsWith("sc:")) {
            track.id.removePrefix("sc:").toLongOrNull()?.let { id -> toggleSoundCloudLike(id) }
            return
        }
        if (track.isOnline) {
            track.id.removePrefix("ncm:").toLongOrNull()?.let { id -> toggleNeteaseLike(id) }
            return
        }
        viewModelScope.launch { library.setFavorite(track.id, !track.favorite) }
    }

    private val netease get() = app.netease
    private var neteaseJob: Job? = null
    private var loginJob: Job? = null

    init {
        viewModelScope.launch {
            netease.account.collect { account -> _netease.value = _netease.value.copy(account = account) }
        }
        viewModelScope.launch {
            netease.liked.collect { liked -> _netease.value = _netease.value.copy(liked = liked) }
        }
        if (netease.signedIn) viewModelScope.launch {
            runCatching { netease.refreshAccount() }
            loadNeteasePlaylists()
        }
    }

    fun loadNeteasePlaylists() {
        if (!netease.signedIn) return
        neteaseJob?.cancel()
        _netease.value = _netease.value.copy(loading = true, message = null)
        neteaseJob = viewModelScope.launch {
            try {
                val lists = netease.playlists()
                val liked = runCatching { netease.likedIds() }.getOrDefault(_netease.value.liked)
                _netease.value = _netease.value.copy(loading = false, playlists = lists, liked = liked)
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                _netease.value = _netease.value.copy(loading = false, message = error.message ?: "读取歌单失败，请检查网络")
            }
        }
    }

    val soundCloud: com.olbyine.music.data.SoundCloudClient get() = app.soundCloud

    fun playSoundCloud(
        tracks: List<com.olbyine.music.data.ScTrack>,
        index: Int,
        shuffle: Boolean = false,
        origin: PlayOrigin? = null,
    ) {
        setPlayOrigin(origin)
        val chosen = tracks.getOrNull(index)
        val playable = tracks.filter { it.streamable }
        if (playable.isEmpty()) {
            message.value = "这些曲目在 SoundCloud 上不能播放"
            return
        }
        val ordered = if (shuffle) playable.shuffled() else playable
        val queue = ordered.map { it.toTrack() }
        onlineTracks.value = onlineTracks.value + queue.associateBy(Track::id)
        val start = if (shuffle) 0 else chosen?.let { pick -> ordered.indexOfFirst { it.id == pick.id } }?.coerceAtLeast(0) ?: 0
        playTracks(queue, start)
    }
    val neteaseClient: com.olbyine.music.data.NeteaseClient get() = app.netease

    fun openNeteasePlaylist(playlist: com.olbyine.music.data.NeteasePlaylistSummary) {
        val cached = playlist.kind == com.olbyine.music.data.NeteaseCollectionKind.PLAYLIST ||
            playlist.kind == com.olbyine.music.data.NeteaseCollectionKind.CHART
        openNeteaseCollection(playlist, cached)
    }

    private val neteasePrefetchPolicy = com.olbyine.music.ui.motion.PrefetchPolicy()

    /** M2（规划A）：按下歌单卡即预热 500 封面 + 记策略槽（15s 过期、最多 2 条）。 */
    fun prefetchNeteaseCollection(playlist: com.olbyine.music.data.NeteasePlaylistSummary) {
        if (!com.olbyine.music.ui.motion.SilkTuning.PREFETCH_ON_PRESS) return
        val key = "ncm-${playlist.kind.name}-${playlist.id}"
        if (!neteasePrefetchPolicy.shouldStart(key)) return
        neteasePrefetchPolicy.mark(key)
        val url = playlist.coverUrl?.let { "$it?param=500y500" }
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            // R3-FIX3：与 UrlImage 默认 SMALL_COVER_EDGE=256 对齐，开卡命中同一缓存键。
            runCatching { com.olbyine.music.ui.prefetchUrlImage(url, 256) }
        }
    }

    fun openNeteaseCollection(
        playlist: com.olbyine.music.data.NeteasePlaylistSummary,
        cached: Boolean = false,
    ) {
        val warm = emptyList<com.olbyine.music.data.NeteaseSong>()
        _netease.value = _netease.value.copy(openPlaylist = playlist, songs = warm, songsLoading = true, songsPartial = false, message = null, localMatches = emptyMap())
        neteaseJob?.cancel()
        neteaseJob = viewModelScope.launch {
            neteasePlaylistPage(playlist, cached).collect { page ->
                val now = _netease.value
                if (now.openPlaylist?.id != playlist.id) return@collect
                _netease.value = now.copy(
                    openPlaylist = page.openPlaylist,
                    songs = page.songs,
                    songsLoading = page.songsLoading,
                    songsPartial = page.songsPartial,
                    localMatches = page.localMatches,
                    message = page.message ?: now.message,
                )
            }
        }
    }

    /** 歌单内容：先出缓存，再逐批读在线的，同时匹配本地已有的歌。流媒体主页和「歌单管理」打开的歌单共用这一份 */
    fun neteasePlaylistPage(
        playlist: com.olbyine.music.data.NeteasePlaylistSummary,
        cached: Boolean = true,
    ): kotlinx.coroutines.flow.Flow<NeteaseUiState> {
        var page = NeteaseUiState(openPlaylist = playlist, songsLoading = true)
        return kotlinx.coroutines.flow.flow {
            page = NeteaseUiState(openPlaylist = playlist, songsLoading = true)
            emit(page)
            val matched = HashMap<Long, String>()
            suspend fun match(songs: List<com.olbyine.music.data.NeteaseSong>): Map<Long, String> {
                val fresh = songs.filter { it.id !in matched }
                if (fresh.isNotEmpty()) {
                    val more = withContext(Dispatchers.Default) {
                        matchSongs(fresh.map { RemoteSong(it.id.toString(), it.title, it.artists, it.album, it.durationMs, it.coverUrl) }, library.tracks.value)
                            .mapKeys { it.key.toLong() }
                    }
                    matched.putAll(more)
                }
                return songs.mapNotNull { song -> matched[song.id]?.let { song.id to it } }.toMap()
            }
            val saved = if (cached) netease.cachedSongs(playlist.id) else null
            if (!saved.isNullOrEmpty()) {
                page = page.copy(songs = saved, songsLoading = false, localMatches = match(saved))
                emit(page)
            }
            var best = saved.orEmpty()
            netease.collectionStream(playlist).collect { batch ->
                if (!batch.complete && batch.songs.size < best.size) return@collect
                best = batch.songs
                val summary = batch.summary.copy(
                    kind = playlist.kind,
                    liked = playlist.liked || batch.summary.liked,
                    own = playlist.own,
                    name = batch.summary.name.ifBlank { playlist.name },
                    coverUrl = batch.summary.coverUrl ?: playlist.coverUrl,
                )
                page = page.copy(
                    openPlaylist = summary,
                    songs = batch.songs,
                    songsLoading = false,
                    songsPartial = batch.songs.size < summary.trackCount,
                    localMatches = match(batch.songs),
                )
                emit(page)
            }
            page = page.copy(songsPartial = false)
            emit(page)
        }.catch { error ->
            emit(page.copy(songsLoading = false, songsPartial = false, message = error.message ?: "读取歌单失败"))
        }
    }

    /** 从歌单移出后，当前打开的列表里也跟着去掉 */
    fun dropNeteaseSongs(ids: List<Long>) {
        val gone = ids.toHashSet()
        _netease.value = _netease.value.let { now -> now.copy(songs = now.songs.filter { it.id !in gone }) }
    }

    fun pausePlayback() = playback.pause()

    private fun convertNcm(app: Application, source: Uri): Uri? {
        val resolver = app.contentResolver
        val temp = File(app.cacheDir, "ncm-${UUID.randomUUID()}.tmp")
        val display = runCatching {
            resolver.query(source, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull().orEmpty()
        return try {
            val result = temp.outputStream().use { out ->
                resolver.openInputStream(source)?.use { input -> com.olbyine.music.data.NcmDecoder.decode(input, out) }
                    ?: return null
            }
            val extension = if (result.format == "mp3") "mp3" else "flac"
            val mime = if (extension == "mp3") "audio/mpeg" else "audio/flac"
            com.olbyine.music.data.AudioTagWriter.write(
                temp,
                extension,
                com.olbyine.music.data.AudioTags(
                    title = result.title,
                    artist = result.artist,
                    album = result.album,
                    albumArtist = result.albumArtist,
                    trackNumber = result.trackNumber,
                    year = result.year,
                    cover = result.cover,
                ),
            )
            val baseName = buildString {
                val title = result.title.trim()
                val artist = result.artist.trim()
                if (title.isNotEmpty()) {
                    append(title)
                    if (artist.isNotEmpty()) append(" - ").append(artist)
                } else {
                    append(display.removeSuffix(".ncm").ifBlank { "Olbyine" })
                }
            }.replace(Regex("[\\\\/:*?\"<>|]"), "_").take(120).ifBlank { "Olbyine" }
            val values = android.content.ContentValues().apply {
                put(android.provider.MediaStore.Downloads.DISPLAY_NAME, "$baseName.$extension")
                put(android.provider.MediaStore.Downloads.MIME_TYPE, mime)
                put(android.provider.MediaStore.Downloads.RELATIVE_PATH, "Download/Olbyine")
                put(android.provider.MediaStore.Downloads.IS_PENDING, 1)
            }
            val expectedBytes = temp.length()
            val target = resolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
            val written = runCatching {
                resolver.openOutputStream(target)?.use { out -> temp.inputStream().use { it.copyTo(out, 128 * 1024) } } ?: 0L
            }.getOrDefault(0L)
            values.clear()
            values.put(android.provider.MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(target, values, null, null)
            if (written <= 0L || written != expectedBytes) {
                runCatching { resolver.delete(target, null, null) }
                null
            } else {
                target
            }
        } catch (error: Throwable) {
            null
        } finally {
            temp.delete()
        }
    }

    data class SleepTimerUiState(
        val open: Boolean = false,
        val remainingMs: Long = 0L,
        val minutes: Int = 0,
        val customSeconds: Long = 0L,
        val endOfTrack: Boolean = false,
    ) {
        val active: Boolean get() = remainingMs > 0L || endOfTrack
    }

    private val _sleepTimer = MutableStateFlow(SleepTimerUiState())
    val sleepTimer: StateFlow<SleepTimerUiState> = _sleepTimer
    private var sleepJob: Job? = null
    private val sleepNotifier = com.olbyine.music.playback.SleepTimerNotifier(application.applicationContext).also {
        it.onCancel { if (_sleepTimer.value.active) clearSleepTimer() }
    }

    fun openSleepTimer() {
        _sleepTimer.value = _sleepTimer.value.copy(open = true)
    }

    fun closeSleepTimer() {
        _sleepTimer.value = _sleepTimer.value.copy(open = false)
    }

    fun setSleepTimer(minutes: Int) = setSleepTimer(minutes * 60L)

    fun setSleepTimer(totalSeconds: Long) {
        val seconds = totalSeconds.coerceAtLeast(1L)
        sleepJob?.cancel()
        val total = seconds * 1000L
        val endsAt = System.currentTimeMillis() + total
        val preset = if (seconds % 60L == 0L) (seconds / 60L).toInt() else 0
        _sleepTimer.value = SleepTimerUiState(
            open = true,
            remainingMs = total,
            minutes = preset.takeIf { it in listOf(15, 30, 45, 60, 90) } ?: 0,
            customSeconds = if (preset == 0) seconds else 0L,
        )
        sleepJob = viewModelScope.launch {
            while (true) {
                val left = endsAt - System.currentTimeMillis()
                if (left <= 0L) break
                _sleepTimer.value = _sleepTimer.value.copy(remainingMs = left)
                delay(1000L)
            }
            _sleepTimer.value = SleepTimerUiState()
            sleepNotifier.hide()
            playback.pause()
            message.value = "定时关闭：已暂停播放"
        }
        sleepNotifier.showCountdown(endsAt)
        message.value = "将在 ${sleepLabel(seconds)} 后暂停播放"
    }

    private fun sleepLabel(seconds: Long): String {
        val h = seconds / 3600L
        val m = seconds % 3600L / 60L
        val s = seconds % 60L
        return buildList {
            if (h > 0L) add("$h 小时")
            if (m > 0L) add("$m 分钟")
            if (s > 0L) add("$s 秒")
        }.joinToString(" ")
    }

    fun setSleepTimerEndOfTrack() {
        sleepJob?.cancel()
        val startId = uiState.value.currentTrack?.id
        _sleepTimer.value = SleepTimerUiState(open = true, endOfTrack = true)
        sleepNotifier.showEndOfTrack(uiState.value.currentTrack?.title)
        message.value = "本曲结束后暂停播放"
        sleepJob = viewModelScope.launch {
            playback.state.map { it.currentMediaId }.distinctUntilChanged().collect { mediaId ->
                if (mediaId != null && mediaId != startId) {
                    playback.pause()
                    _sleepTimer.value = SleepTimerUiState()
                    sleepNotifier.hide()
                    message.value = "定时关闭：本曲已结束，已暂停播放"
                    sleepJob?.cancel()
                }
            }
        }
    }

    fun clearSleepTimer() {
        sleepJob?.cancel()
        sleepJob = null
        _sleepTimer.value = SleepTimerUiState()
        sleepNotifier.hide()
        message.value = "已关闭定时关闭"
    }

    fun addNeteaseSongToPlaylist(playlist: com.olbyine.music.data.NeteasePlaylistSummary, songId: Long) {
        viewModelScope.launch {
            try {
                val added = netease.addToPlaylist(playlist.id, listOf(songId))
                message.value = if (added) "已收藏到「${playlist.name}」" else "这首歌已经在「${playlist.name}」里了"
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                message.value = error.message ?: "收藏失败"
            }
        }
    }

    private val likeCounts = java.util.concurrent.ConcurrentHashMap<String, Long>()

    suspend fun streamLikeCount(track: Track): Long? {
        likeCounts[track.id]?.let { return it }
        val count = when {
            track.id.startsWith("ncm:") -> track.id.removePrefix("ncm:").toLongOrNull()?.let { netease.redCount(it) }
            track.id.startsWith("sc:") -> track.id.removePrefix("sc:").toLongOrNull()?.let { id ->
                runCatching { app.soundCloud.trackInfo(id).first.track.likeCount }.getOrNull()
            }
            else -> null
        } ?: return null
        likeCounts[track.id] = count
        return count
    }

    suspend fun neteaseAlbumIdOf(track: Track): Long? {
        val songId = track.id.removePrefix("ncm:").toLongOrNull()?.takeIf { track.id.startsWith("ncm:") } ?: return null
        return runCatching { netease.song(songId)?.albumId?.takeIf { it > 0 } }.getOrNull()
    }

    suspend fun neteaseMvOf(track: Track): Long {
        val songId = track.id.removePrefix("ncm:").toLongOrNull()?.takeIf { track.id.startsWith("ncm:") } ?: return 0
        return runCatching { netease.song(songId)?.mvId ?: 0 }.getOrDefault(0)
    }

    suspend fun neteaseArtistIdsOf(track: Track): List<Long> {
        val songId = track.id.removePrefix("ncm:").toLongOrNull()?.takeIf { track.id.startsWith("ncm:") } ?: return emptyList()
        return runCatching { netease.song(songId)?.artistIds.orEmpty() }.getOrDefault(emptyList())
    }

    fun closeNeteasePlaylist() {
        neteaseJob?.cancel()
        _netease.value = _netease.value.copy(openPlaylist = null, songs = emptyList(), songsLoading = false)
    }

    fun playNeteaseSongs(
        songs: List<com.olbyine.music.data.NeteaseSong>,
        index: Int,
        shuffle: Boolean = false,
        source: String? = null,
        startMs: Long = 0L,
        page: NeteaseUiState = _netease.value,
    ) = playNeteaseQueue(songs, index, shuffle, source, startMs, openPlayer = true, guardCurrent = true, page = page)


    private fun playNeteaseQueue(
        songs: List<com.olbyine.music.data.NeteaseSong>,
        index: Int,
        shuffle: Boolean,
        source: String?,
        startMs: Long,
        openPlayer: Boolean,
        guardCurrent: Boolean,
        page: NeteaseUiState = _netease.value,
    ) {

        val state = page
        val online = settingsRepository.settings.value.neteaseOnline
        val local = library.tracks.value.associateBy(Track::id)
        val chosen = songs.getOrNull(index) ?: return
        val lx = lxCanPlayNetease()
        fun route(song: com.olbyine.music.data.NeteaseSong): Track? =
            state.localMatches[song.id]?.let(local::get)
                ?: song.takeIf { online && !it.unavailable }?.toTrack()
                ?: song.takeIf { lx }?.lxTrack()
        val selectedRoute = route(chosen)
        if (selectedRoute == null) {
            message.value = "这首歌曲暂时无法播放"
            return
        }
        val queue = songs.mapNotNull(::route)
        if (queue.isEmpty()) {
            message.value = if (online) "这些歌曲都无法播放" else "在线播放已关闭，本地曲库里也没有这些歌曲"
            return
        }
        val start = queue.indexOfFirst { it.id == selectedRoute.id }.takeIf { it >= 0 } ?: return
        fun playResolved() {
            onlineTracks.value = onlineTracks.value + queue.filter(Track::isOnline).associateBy(Track::id)
            if (guardCurrent && !shuffle && openPlayerIfCurrent(queue[start])) return
            if (shuffle && !uiState.value.playback.shuffleEnabled) playback.toggleShuffle()
            _activeCollection.value = source
            setPlayOrigin(
                source?.let { key ->
                    val parts = key.split(":")
                    if (parts.size >= 3) {
                        val open = state.openPlaylist
                        PlayOrigin(
                            kind = parts[0] + ":" + parts[1],
                            id = parts[2],
                            title = open?.name.orEmpty(),
                            cover = open?.coverUrl,
                        )
                    } else null
                },
            )
            activeQueueIds = if (source == null) emptySet() else queue.map(Track::id).toSet()
            activeSongByTrack = if (source == null) emptyMap() else songs.mapNotNull { song ->
                (state.localMatches[song.id] ?: com.olbyine.music.data.NeteaseSong.trackId(song.id)).let { it to song.id }
            }.toMap()
            activeCollectionAt = System.currentTimeMillis()
            persistActiveCollection()
            playback.playQueue(queue, if (shuffle) queue.indices.random() else start)
            if (startMs > 1_000L) viewModelScope.launch {
                delay(700)
                playback.seekTo(startMs)
            }
            if (openPlayer) openPlayerForPlayback()
        }
        val push = queue[start].takeIf { com.olbyine.music.data.ListenTogetherProtocol.isNeteaseStream(it.id, it.uri) }
            ?: chosen.takeIf { !it.unavailable }?.toTrack()
        if (listenTogether.requestPlayback(push ?: queue[start], ::playResolved)) return
        playResolved()
    }

    fun resumeNeteaseCollection(
        key: String,
        songs: List<com.olbyine.music.data.NeteaseSong>,
        page: NeteaseUiState = _netease.value,
    ) {
        val point = _collectionResume.value[key] ?: return
        if (songs.isEmpty()) return
        val index = songs.indexOfFirst { it.id == point.songId }
        if (index < 0) playNeteaseSongs(songs, 0, source = key, page = page)
        else playNeteaseSongs(songs, index, source = key, startMs = point.positionMs, page = page)
    }

    fun toggleNeteaseLike(id: Long) {
        val liked = id in _netease.value.liked
        _netease.value = _netease.value.copy(liked = if (liked) _netease.value.liked - id else _netease.value.liked + id)
        viewModelScope.launch {
            try {
                netease.setLiked(id, !liked)
                message.value = if (liked) "已从「我喜欢的音乐」移除" else "已添加到「我喜欢的音乐」"
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                _netease.value = _netease.value.copy(liked = if (liked) _netease.value.liked + id else _netease.value.liked - id)
                message.value = error.message ?: "操作失败"
            }
        }
    }

    private val _soundCloudLiked = MutableStateFlow<Set<Long>>(emptySet())
    val soundCloudLiked: StateFlow<Set<Long>> = _soundCloudLiked
    private var soundCloudLikedLoaded = false

    fun loadSoundCloudLiked() {
        if (soundCloudLikedLoaded || !app.soundCloud.signedIn) return
        soundCloudLikedLoaded = true
        viewModelScope.launch {
            runCatching { app.soundCloud.likedIds() }
                .onSuccess { _soundCloudLiked.value = it }
                .onFailure { soundCloudLikedLoaded = false }
        }
    }

    fun toggleSoundCloudLike(id: Long) {
        if (!app.soundCloud.signedIn) {
            message.value = "请先登录 SoundCloud"
            return
        }
        val liked = id in _soundCloudLiked.value
        _soundCloudLiked.value = if (liked) _soundCloudLiked.value - id else _soundCloudLiked.value + id
        viewModelScope.launch {
            try {
                app.soundCloud.setLiked(id, !liked)
                message.value = if (liked) "已取消 SoundCloud 喜欢" else "已添加到 SoundCloud 喜欢"
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                _soundCloudLiked.value = if (liked) _soundCloudLiked.value + id else _soundCloudLiked.value - id
                message.value = error.message ?: "操作失败"
            }
        }
    }

    fun playNeteaseSong(id: Long, startMs: Long = 0L) {
        viewModelScope.launch {
            try {
                val songs = netease.songDetails(listOf(id))
                if (songs.isEmpty()) error("找不到这首歌")
                playNeteaseSongs(songs, 0)
                if (startMs > 1_000 && listenTogether.state.value.room == null) {
                    delay(600)
                    playback.seekTo(startMs)
                }
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                message.value = error.message ?: "无法播放"
            }
        }
    }

    fun openNeteaseTarget(target: com.olbyine.music.data.NeteaseTarget) {
        when (target) {
            is com.olbyine.music.data.NeteaseTarget.Song -> playNeteaseSong(target.id)
            is com.olbyine.music.data.NeteaseTarget.Playlist -> openNeteasePlaylist(
                com.olbyine.music.data.NeteasePlaylistSummary(target.id, "歌单", null, 0, "", liked = false, own = false),
            )
            is com.olbyine.music.data.NeteaseTarget.Album -> openNeteasePlaylist(
                com.olbyine.music.data.NeteasePlaylistSummary(target.id, "专辑", null, 0, "", liked = false, own = false, kind = com.olbyine.music.data.NeteaseCollectionKind.ALBUM),
            )
            else -> Unit
        }
    }

    suspend fun neteaseSongIdOf(track: Track): Long? {
        if (track.id.startsWith("ncm:")) return track.id.removePrefix("ncm:").toLongOrNull()
        neteaseIdCache[track.id]?.let { return it.takeIf { id -> id > 0 } }
        val found = runCatching {
            val n = OnlineMetadataRepository::normalize
            fun bare(value: String) = n(value.replace(Regex("[(（\\[【].*?[)）\\]】]"), ""))
            val unknownArtist = track.artist.isBlank() || track.artist == "未知艺术家"
            val firstArtist = track.artist.split(" / ", "/", "、", ";", "&", ",").first().trim()
            val queries = listOfNotNull(if (unknownArtist) null else "${track.title} $firstArtist", track.title, track.album.takeIf { it.isNotBlank() && it != "未知专辑" }?.let { "${track.title} $it" })
            for (query in queries) {
                val songs = runCatching { netease.search(query, 1).songs }.getOrDefault(emptyList())
                val match = songs.firstOrNull { song ->
                    if (bare(song.title) != bare(track.title) && n(song.title) != n(track.title)) return@firstOrNull false
                    if (!com.olbyine.music.data.SongVersion.sameVersion(song.title, track.title)) return@firstOrNull false
                    val artistOk = unknownArtist || song.artists.any { a -> n(a).isNotBlank() && (n(track.artist).contains(n(a)) || n(a).contains(n(firstArtist))) }
                    val durationOk = track.durationMs > 0 && song.durationMs > 0 && kotlin.math.abs(song.durationMs - track.durationMs) <= 3_000
                    val albumOk = track.album.isNotBlank() && n(song.album) == n(track.album)
                    artistOk || durationOk || albumOk
                }
                if (match != null) return@runCatching match.id
            }
            null
        }.getOrNull()
        neteaseIdCache[track.id] = found ?: 0L
        return found
    }

    private val neteaseIdCache = java.util.concurrent.ConcurrentHashMap<String, Long>()


    fun saveNeteasePlaylistLocally(state: NeteaseUiState = _netease.value) {
        val playlist = state.openPlaylist ?: return
        val ids = state.songs.mapNotNull { state.localMatches[it.id] }.distinct()
        if (ids.isEmpty()) {
            message.value = "本地曲库里没有这个歌单的歌曲"
            return
        }
        viewModelScope.launch {
            runCatching { library.createPlaylistWithTracks("网易云 · ${playlist.name}".take(80), ids) }
                .onSuccess { message.value = "已创建本地歌单（${ids.size}/${state.songs.size} 首）" }
                .onFailure { message.value = "创建歌单失败：${it.message ?: "未知错误"}" }
        }
    }

    fun openNeteaseLogin() {
        _netease.value = _netease.value.copy(login = NeteaseLoginUiState(busy = true))
        startQrLogin()
    }

    fun refreshNeteaseQr() = startQrLogin()

    private fun startQrLogin() {
        loginJob?.cancel()
        loginJob = viewModelScope.launch {
            try {
                val key = netease.qrKey()
                updateLogin { NeteaseLoginUiState(qrContent = netease.qrContent(key), status = com.olbyine.music.data.QrLoginStatus(com.olbyine.music.data.QrLoginState.WAITING)) }
                while (true) {
                    delay(2_000)
                    val status = netease.qrStatus(key)
                    updateLogin { it.copy(status = status) }
                    when (status.state) {
                        com.olbyine.music.data.QrLoginState.CONFIRMED -> {
                            finishLogin()
                            return@launch
                        }
                        com.olbyine.music.data.QrLoginState.EXPIRED, com.olbyine.music.data.QrLoginState.ERROR -> return@launch
                        else -> Unit
                    }
                }
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                updateLogin { it.copy(busy = false, error = error.message ?: "网络错误") }
            }
        }
    }

    private fun updateLogin(transform: (NeteaseLoginUiState) -> NeteaseLoginUiState) {
        val current = _netease.value.login ?: return
        _netease.value = _netease.value.copy(login = transform(current))
    }

    fun signInNeteaseWithCookie(raw: String) {
        loginJob?.cancel()
        updateLogin { it.copy(busy = true, error = null) }
        loginJob = viewModelScope.launch {
            try {
                netease.signInWithCookie(raw)
                finishLogin()
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                updateLogin { it.copy(busy = false, error = error.message ?: "登录失败") }
            }
        }
    }

    private fun finishLogin() {
        _netease.value = _netease.value.copy(login = null)
        message.value = "已登录网易云音乐" + (netease.account.value?.nickname?.let { "：$it" } ?: "")
        loadNeteasePlaylists()
    }

    fun closeNeteaseLogin() {
        loginJob?.cancel()
        _netease.value = _netease.value.copy(login = null)
    }

    fun signOutNetease() {
        netease.signOut()
        android.webkit.CookieManager.getInstance().removeAllCookies(null)
        _netease.value = NeteaseUiState()
        message.value = "已退出网易云音乐"
    }

    fun updateMetadata(track: Track, title: String, artist: String, album: String) {
        viewModelScope.launch { library.updateMetadata(track.id, title, artist, album, edited = true) }
    }

    private var composerJob: Job? = null

    fun startComposerEnrichment() {
        if (composerJob?.isActive == true) return
        composerJob = viewModelScope.launch {
            library.composerScanDone.first { it }
            val buffer = LinkedHashMap<String, Pair<String, String?>>()
            val deferred = HashSet<String>()
            val budget = com.olbyine.music.ui.motion.IdleCpuBudget
            while (isActive) {
                if (!netease.signedIn) {
                    delay(20_000)
                    continue
                }
                val pending = library.tracks.value.filter { track ->
                    track.composer == null && !track.isOnline && track.id !in deferred
                }
                if (pending.isEmpty()) {
                    if (buffer.isNotEmpty()) {
                        library.setComposers(buffer.toMap())
                        buffer.clear()
                    }
                    delay(budget.COMPOSER_ENRICH_IDLE_DELAY_MS)
                    continue
                }
                var attempted = 0
                var saved = 0
                for (track in pending) {
                    if (!netease.signedIn || !isActive) break
                    // R3-FIX13：一轮最多 8 首，失败也计数，绝不启动后连续几分钟扫全库。
                    if (attempted >= budget.COMPOSER_ENRICH_BATCH) break
                    attempted++
                    val songId = runCatching { neteaseSongIdOf(track) }.getOrNull()
                    val facts = if (songId != null && songId > 0) {
                        withContext(Dispatchers.IO) { runCatching { netease.songFacts(songId) }.getOrNull() }.orEmpty()
                    } else emptyList()
                    if (songId != null && songId > 0 && facts.isEmpty()) {
                        deferred += track.id
                        delay(budget.COMPOSER_ENRICH_TRACK_DELAY_MS)
                        continue
                    }
                    val credit = facts.firstOrNull { it.first == "作曲" }?.second?.takeIf(String::isNotBlank)?.trim().orEmpty()
                    val label = facts.firstOrNull { it.first == "歌手" }?.second?.takeIf(String::isNotBlank)
                        ?.substringBefore(" / ")?.trim()?.takeIf(String::isNotEmpty)
                        ?: track.artist
                    buffer[track.id] = label to credit
                    saved++
                    if (buffer.size >= 6) {
                        library.setComposers(buffer.toMap())
                        buffer.clear()
                        delay(240)
                    } else {
                        delay(budget.COMPOSER_ENRICH_TRACK_DELAY_MS)
                    }
                    if (saved % 60 == 0) delay(1_200)
                }
                if (buffer.isNotEmpty()) {
                    library.setComposers(buffer.toMap())
                    buffer.clear()
                }
                delay(
                    if (attempted == 0) 20_000L
                    else budget.COMPOSER_ENRICH_IDLE_DELAY_MS
                )
            }
        }
    }

    fun deleteTrack(track: Track) {
        viewModelScope.launch {
            playback.removeTrack(track.id)
            library.delete(track.id)
            message.value = "已从音乐库移除「${track.title}」"
        }
    }

    fun setThemeMode(mode: ThemeMode) = settingsRepository.setThemeMode(mode)
    fun setLyricFontSize(value: Float) = settingsRepository.setLyricFontSize(value)
    fun setLyricLineGap(value: Float) = settingsRepository.setLyricLineGap(value)
    fun setLyricOpacity(value: Float) = settingsRepository.setLyricInactiveOpacity(value)
    fun setLyricOffset(value: Long) = settingsRepository.setLyricOffsetMs(value)

    fun setLyricAlignPosition(value: Float) = settingsRepository.setLyricAlignPosition(value)
    fun setHapticsEnabled(value: Boolean) = settingsRepository.setHapticsEnabled(value)
    fun setStatusBarLyricsEnabled(value: Boolean) = settingsRepository.setStatusBarLyricsEnabled(value)
    fun setAutomaticLyricsEnabled(value: Boolean) = settingsRepository.setAutomaticLyricsEnabled(value)

    fun showMessage(text: String) {
        message.value = text
    }

    fun consumeMessage() {
        message.value = null
    }

    private fun persistResumePoints() {
        val rows = org.json.JSONObject()
        _collectionResume.value.forEach { (key, point) ->
            rows.put(
                key,
                org.json.JSONObject()
                    .put("songId", point.songId)
                    .put("title", point.title)
                    .put("positionMs", point.positionMs)
                    .put("at", point.at),
            )
        }
        savedPlayback.edit().putString(KEY_RESUME_POINTS, rows.toString()).apply()
    }

    private fun readResumePoints(): Map<String, CollectionResumePoint> {
        val raw = savedPlayback.getString(KEY_RESUME_POINTS, null)?.takeIf(String::isNotBlank) ?: return emptyMap()
        return runCatching {
            val rows = org.json.JSONObject(raw)
            rows.keys().asSequence().mapNotNull { key ->
                val row = rows.optJSONObject(key) ?: return@mapNotNull null
                val songId = row.optLong("songId", 0L)
                if (songId <= 0L) return@mapNotNull null
                key to CollectionResumePoint(
                    songId = songId,
                    title = row.optString("title"),
                    positionMs = row.optLong("positionMs", 0L),
                    at = row.optLong("at", 0L),
                )
            }.toMap()
        }.getOrDefault(emptyMap())
    }

    private fun persistActiveCollection() {
        val key = _activeCollection.value
        val editor = savedPlayback.edit()
        if (key == null) {
            editor.remove(KEY_ACTIVE_COLLECTION).remove(KEY_ACTIVE_QUEUE).remove(KEY_ACTIVE_SONG_MAP).apply()
            return
        }
        val map = org.json.JSONObject()
        activeSongByTrack.forEach { (track, song) -> map.put(track, song) }
        editor.putString(KEY_ACTIVE_COLLECTION, key)
            .putString(KEY_ACTIVE_QUEUE, activeQueueIds.joinToString(","))
            .putString(KEY_ACTIVE_SONG_MAP, map.toString())
            .apply()
    }

    private fun readActiveCollection() {
        val key = savedPlayback.getString(KEY_ACTIVE_COLLECTION, null)?.takeIf(String::isNotBlank) ?: return
        _activeCollection.value = key
        activeQueueIds = savedPlayback.getString(KEY_ACTIVE_QUEUE, null)
            ?.split(',')
            ?.filter(String::isNotBlank)
            ?.toSet()
            .orEmpty()
        activeSongByTrack = runCatching {
            val raw = savedPlayback.getString(KEY_ACTIVE_SONG_MAP, null)?.takeIf(String::isNotBlank) ?: return@runCatching emptyMap()
            val rows = org.json.JSONObject(raw)
            rows.keys().asSequence().mapNotNull { track -> rows.optLong(track, 0L).takeIf { it > 0L }?.let { track to it } }.toMap()
        }.getOrDefault(emptyMap())
    }

    private fun restorePlaybackQueue() {
        _playOrigin.value = readPersistedOrigin()
        viewModelScope.launch {
            playback.state.filter { it.connected }.first()
            if (playback.state.value.mediaItemCount != 0) return@launch
            val savedId = savedPlayback.getString(KEY_MEDIA_ID, null) ?: return@launch
            val stored = decodeQueue(savedPlayback.getString(KEY_QUEUE_JSON, null))
            val byId = library.tracks.value.associateBy(Track::id)
            val restored = stored.map { byId[it.id] ?: it }
            if (restored.isEmpty()) return@launch
            onlineTracks.value = onlineTracks.value + restored.filter(Track::isOnline).associateBy(Track::id)
            val index = restored.indexOfFirst { it.id == savedId }
            if (index < 0) return@launch
            playback.restoreQueue(restored, index, savedPlayback.getLong(KEY_POSITION, 0L))
        }
    }

    private fun persistPlaybackPosition() {
        viewModelScope.launch {
            var lastQueueSignature = ""
            playback.state.collect { state ->
                val id = state.currentMediaId ?: return@collect
                val editor = savedPlayback.edit().putString(KEY_MEDIA_ID, id)
                val signature = state.queueIds.joinToString(",")
                if (signature != lastQueueSignature) {
                    val known = onlineTracks.value + library.tracks.value.associateBy(Track::id)
                    val queue = state.queueIds.mapNotNull(known::get)
                    if (queue.isNotEmpty()) {
                        editor.putString(KEY_QUEUE_JSON, encodeQueue(queue))
                        lastQueueSignature = signature
                    }
                }
                if (state.positionMs > 0L) editor.putLong(KEY_POSITION, state.positionMs)
                editor.apply()
            }
        }
        viewModelScope.launch {
            playback.positionUpdates(2_000L).collect { position ->
                savedPlayback.edit().putLong(KEY_POSITION, position).apply()
            }
        }
    }

    private fun encodeQueue(tracks: List<Track>): String {
        val rows = org.json.JSONArray()
        tracks.forEach { track ->
            rows.put(
                org.json.JSONObject()
                    .put("id", track.id)
                    .put("uri", track.uri)
                    .put("title", track.title)
                    .put("artist", track.artist)
                    .put("album", track.album)
                    .put("durationMs", track.durationMs)
                    .put("displayName", track.displayName)
                    .put("mimeType", track.mimeType)
                    .put("sizeBytes", track.sizeBytes)
                    .put("coverPath", track.coverPath)
                    .put("favorite", track.favorite)
                    .put("addedAt", track.addedAt)
                    .put("folderId", track.folderId)
                    .put("folderPath", track.folderPath)
                    .put("trackNumber", track.trackNumber)
                    .put("discNumber", track.discNumber)
                    .put("year", track.year)
                    .put("albumArtist", track.albumArtist)
                    .put("sampleRate", track.sampleRate)
                    .put("bitsPerSample", track.bitsPerSample)
                    .put("bitrate", track.bitrate)
                    .put("artworkUrl", track.artworkUrl),
            )
        }
        return rows.toString()
    }

    private fun decodeQueue(raw: String?): List<Track> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val rows = org.json.JSONArray(raw)
            (0 until rows.length()).mapNotNull { index ->
                val row = rows.optJSONObject(index) ?: return@mapNotNull null
                val id = row.optString("id").takeIf(String::isNotBlank) ?: return@mapNotNull null
                val uri = row.optString("uri").takeIf(String::isNotBlank) ?: return@mapNotNull null
                Track(
                    id = id,
                    uri = uri,
                    title = row.optString("title"),
                    artist = row.optString("artist"),
                    album = row.optString("album"),
                    durationMs = row.optLong("durationMs"),
                    displayName = row.optString("displayName"),
                    mimeType = row.optString("mimeType").takeIf(String::isNotBlank),
                    sizeBytes = row.optLong("sizeBytes"),
                    coverPath = row.optString("coverPath").takeIf(String::isNotBlank),
                    lyrics = null,
                    wordLyrics = null,
                    translationLyrics = null,
                    romanLyrics = null,
                    lyricsSource = null,
                    lyricsFormat = null,
                    lyricsConfidence = null,
                    lyricsInstrumental = false,
                    lyricsLookupAt = 0L,
                    lyricsLookupStatus = null,
                    favorite = row.optBoolean("favorite"),
                    addedAt = row.optLong("addedAt"),
                    folderId = row.optString("folderId").takeIf(String::isNotBlank),
                    folderPath = row.optString("folderPath").takeIf(String::isNotBlank),
                    trackNumber = row.optInt("trackNumber"),
                    discNumber = row.optInt("discNumber"),
                    year = row.optInt("year"),
                    albumArtist = row.optString("albumArtist").takeIf(String::isNotBlank),
                    sampleRate = row.optInt("sampleRate"),
                    bitsPerSample = row.optInt("bitsPerSample"),
                    bitrate = row.optInt("bitrate"),
                    artworkUrl = row.optString("artworkUrl").takeIf(String::isNotBlank),
                )
            }
        }.getOrDefault(emptyList())
    }

    private suspend fun enqueueAutomaticLyrics(existingTrackIds: Set<String>) {
        if (!settingsRepository.settings.value.automaticLyricsEnabled) return
        val newTracks = library.tracks.value.filter { it.id !in existingTrackIds && needsAutomaticLyrics(it) }
        newTracks.forEach { track ->
            if (automaticAttempts.add(track.id)) automaticLyricsQueue.send(track.id)
        }
    }

    private fun processAutomaticLyricsQueue() {
        viewModelScope.launch {
            for (trackId in automaticLyricsQueue) {
                val repair = trackId in lyricsRepair
                if (repair) {
                    delay(AUTOMATIC_LYRICS_START_DELAY_MS)
                } else {
                    settingsRepository.settings.first { it.automaticLyricsEnabled }
                    delay(AUTOMATIC_LYRICS_START_DELAY_MS)
                    if (!settingsRepository.settings.value.automaticLyricsEnabled) {
                        automaticAttempts.remove(trackId)
                        continue
                    }
                }
                val track = library.tracks.value.firstOrNull { it.id == trackId } ?: continue
                if (track.id in lyricsRepair || needsAutomaticLyrics(track, ignoreQueued = true)) {
                    lyricsRepair.remove(trackId)
                    automaticMatch(track)
                }
                delay(AUTOMATIC_LYRICS_INTERVAL_MS)
            }
        }
    }

    private fun observeArtworkColors() {
        viewModelScope.launch {
            combine(library.tracks, playback.state, _externalLyrics, onlineTracks) { tracks, player, external, online ->
                val listening = external.visible && external.nowPlaying != null
                if (listening) {
                    external.nowPlaying?.let { ArtworkRequest(it.key, external.artworkPath) }
                } else {
                    val mediaId = player.currentMediaId ?: return@combine null
                    val local = tracks.firstOrNull { it.id == mediaId }
                    val onlineTrack = online[mediaId]
                    val fullCover = player.currentArtwork?.takeIf { it.startsWith("file://") }?.let { Uri.parse(it).path }
                    val embedded = local?.uri?.substringBefore("#cue=")?.let {
                        if (it.startsWith("content://") || it.startsWith("file://")) "embedded:$it" else null
                    }
                    val path = local?.coverPath ?: onlineTrack?.coverPath?.takeIf(String::isNotBlank) ?: fullCover ?: embedded
                    val url = path?.takeIf { it.startsWith("http", true) } ?: currentOnlineCoverUrl(mediaId)
                    ArtworkRequest(mediaId, path ?: url)
                }
            }.distinctUntilChanged().collectLatest { artwork ->
                artworkColors.value = artworkPaletteRepository.colorsFor(
                    seed = artwork?.trackId,
                    coverPath = artwork?.coverPath,
                )
            }
        }
    }

    private fun currentOnlineCoverUrl(mediaId: String): String? {
        val id = mediaId.substringAfter(':', "")
        if (id.isBlank()) return null
        return when {
            mediaId.startsWith("ncm:") -> _netease.value.songs.firstOrNull { it.id.toString() == id }?.coverUrl
            mediaId.startsWith("kw:") -> _kuwo.value.results.firstOrNull { it.id.toString() == id }?.coverUrl
            else -> onlineTracks.value[mediaId]?.coverPath
        }
    }

    private fun Track.jsonOnlyLyrics(): Boolean {
        if (hasLyrics) return false
        return listOfNotNull(lyrics, wordLyrics).any { text ->
            val raw = text.trim()
            raw.isNotEmpty() && (raw.first() == '{' || raw.first() == '[')
        }
    }

    private fun needsAutomaticLyrics(track: Track, ignoreQueued: Boolean = false): Boolean {
        if (track.hasLyrics) return false
        if (!ignoreQueued && track.id in automaticAttempts) return false
        if (track.lyricsLookupAt == 0L) return true
        val retryAfter = when (track.lyricsLookupStatus) {
            LyricsMatchStatus.NOT_FOUND.storageValue -> NOT_FOUND_RETRY_MS
            LyricsMatchStatus.UPSTREAM_ERROR.storageValue -> UPSTREAM_RETRY_MS
            else -> Long.MAX_VALUE
        }
        return System.currentTimeMillis() - track.lyricsLookupAt >= retryAfter
    }

    private suspend fun automaticMatch(track: Track) {
        try {
            val result = onlineLyricsRepository.match(track, includeCandidates = false)
            val selected = result.selected
            if (result.status == LyricsMatchStatus.MATCHED && selected != null) {
                library.storeLyrics(track.id, selected.toStoredLyrics())
            } else {
                library.markLyricsLookup(track.id, result.status.storageValue)
            }
        } catch (error: Throwable) {
            if (error is CancellationException) throw error
            library.markLyricsLookup(track.id, LyricsMatchStatus.UPSTREAM_ERROR.storageValue)
        }
    }

    private fun queueTrack(id: String, meta: com.olbyine.music.playback.QueueMeta?): Track {
        val title = meta?.title?.takeIf(String::isNotBlank) ?: id.substringAfterLast(':')
        val artwork = meta?.artwork
        return Track(
            id = id,
            uri = meta?.uri.orEmpty(),
            title = title,
            artist = meta?.artist?.takeIf(String::isNotBlank) ?: "未知艺术家",
            album = meta?.album?.takeIf(String::isNotBlank) ?: "未知专辑",
            durationMs = meta?.durationMs ?: 0L,
            displayName = title,
            mimeType = null,
            sizeBytes = 0L,
            coverPath = artwork?.takeIf { it.startsWith("file://") }?.let { Uri.parse(it).path },
            lyrics = null,
            wordLyrics = null,
            translationLyrics = null,
            romanLyrics = null,
            lyricsSource = null,
            lyricsFormat = null,
            lyricsConfidence = null,
            lyricsInstrumental = false,
            lyricsLookupAt = 0L,
            lyricsLookupStatus = null,
            favorite = false,
            addedAt = 0L,
            artworkUrl = artwork?.takeIf { it.startsWith("http") },
        )
    }

    private fun playerTrack(id: String, player: PlaybackState): Track? {
        val title = player.currentTitle?.takeIf(String::isNotBlank) ?: return null
        val artwork = player.currentArtwork
        return Track(
            id = id,
            uri = player.currentUri.orEmpty(),
            title = title,
            artist = player.currentArtist?.takeIf(String::isNotBlank) ?: "未知艺术家",
            album = player.currentAlbum?.takeIf(String::isNotBlank) ?: "未知专辑",
            durationMs = player.durationMs,
            displayName = title,
            mimeType = null,
            sizeBytes = 0L,
            coverPath = artwork?.takeIf { it.startsWith("file://") }?.let { Uri.parse(it).path },
            lyrics = null,
            wordLyrics = null,
            translationLyrics = null,
            romanLyrics = null,
            lyricsSource = null,
            lyricsFormat = null,
            lyricsConfidence = null,
            lyricsInstrumental = false,
            lyricsLookupAt = 0L,
            lyricsLookupStatus = null,
            favorite = false,
            addedAt = 0L,
            artworkUrl = artwork?.takeIf { it.startsWith("http") },
        )
    }

    private fun sortTracks(tracks: List<Track>, sort: LibrarySortMode, descending: Boolean = sort.defaultDescending): List<Track> {
        val comparator: Comparator<Track> = when (sort) {
            LibrarySortMode.TITLE -> compareBy<Track> { SortKeys.of(it.title) }.thenBy { it.id }
            LibrarySortMode.ARTIST -> compareBy<Track> { SortKeys.of(it.artist) }.thenBy { SortKeys.of(it.title) }
            LibrarySortMode.ALBUM -> compareBy<Track> { SortKeys.of(it.album) }.then(AlbumOrder)
            LibrarySortMode.RECENT -> compareBy<Track> { it.addedAt }.thenBy { it.id }
            // 改过信息的排前面（越近改的越靠前），没改过的按导入时间
            LibrarySortMode.EDITED -> compareBy<Track> { it.editedAt }.thenBy { it.addedAt }.thenBy { it.id }
            LibrarySortMode.PLAYS -> compareBy<Track> { it.playCount }.thenBy { it.lastPlayedAt }.thenBy { SortKeys.of(it.title) }
            LibrarySortMode.TRACK_NUMBER -> compareBy<Track> { SortKeys.of(it.albumOwner) }.thenBy { SortKeys.of(it.album) }.then(AlbumOrder)
        }
        return tracks.sortedWith(if (descending) comparator.reversed() else comparator)
    }

    private fun buildAlbums(tracks: List<Track>): List<com.olbyine.music.data.Album> =
        tracks.filterNot { it.isOnline }
            .groupBy { OnlineMetadataRepository.normalize(it.album) }
            .flatMap { (title, songs) ->
                val unknown = title.isEmpty() || songs.first().album == "未知专辑"
                // 没有专辑名的歌仍按歌手分开，免得所有「未知专辑」挤成一张
                if (unknown) songs.groupBy { OnlineMetadataRepository.normalize(it.albumOwner) }.values.toList()
                else splitSameTitle(songs)
            }
            .map { songs ->
                val ordered = songs.sortedWith(AlbumOrder)
                val head = ordered.first()
                val owners = ordered.map { it.albumOwner }.filter(String::isNotBlank)
                val explicit = ordered.mapNotNull { it.albumArtist?.takeIf(String::isNotBlank) }
                val artist = when {
                    owners.distinctBy(OnlineMetadataRepository::normalize).size <= 1 -> owners.firstOrNull() ?: head.albumOwner
                    explicit.isNotEmpty() -> explicit.groupingBy { it }.eachCount().maxBy { it.value }.key
                    else -> owners.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.let { counts ->
                        if (counts.size > 1 && counts[0].value == counts[1].value) "群星" else counts[0].key
                    }
                }
                com.olbyine.music.data.Album(
                    key = OnlineMetadataRepository.normalize(head.album) + "\u0000" + OnlineMetadataRepository.normalize(artist),
                    title = head.album,
                    artist = artist,
                    year = ordered.firstNotNullOfOrNull { it.year.takeIf { year -> year > 0 } } ?: 0,
                    tracks = ordered,
                )
            }
            .groupBy { it.key }.map { (_, same) ->
                if (same.size == 1) same[0] else same[0].copy(tracks = same.flatMap { it.tracks }.sortedWith(AlbumOrder))
            }
            .sortedWith(compareBy<com.olbyine.music.data.Album> { it.title == "未知专辑" }.thenBy { SortKeys.of(it.title) })

    /**
     * 同名专辑的歌默认合并成一张；只有每首歌都明确写了专辑艺术家、且彼此既不同名又没有共同歌手时才分开
     * （例如两张不同歌手的《Greatest Hits》）。合辑、feat. 歌曲、没填专辑艺术家的歌都会并到一起。
     */
    private fun splitSameTitle(songs: List<Track>): List<List<Track>> {
        if (songs.size <= 1) return listOf(songs)
        val norm = OnlineMetadataRepository::normalize
        fun artists(track: Track) = track.artist.split(" / ", "/", "、", ";", " & ", ",", " feat. ", " ft. ").map { norm(it) }.filter(String::isNotEmpty).toSet()
        val explicit = songs.map { it.albumArtist?.takeIf(String::isNotBlank)?.let(norm) }
        if (explicit.any { it == null } || explicit.distinct().size <= 1) return listOf(songs)
        val parent = IntArray(songs.size) { it }
        fun find(i: Int): Int { var x = i; while (parent[x] != x) { parent[x] = parent[parent[x]]; x = parent[x] }; return x }
        val names = songs.map(::artists)
        for (i in songs.indices) for (j in i + 1 until songs.size) {
            if (explicit[i] == explicit[j] || names[i].any(names[j]::contains)) parent[find(i)] = find(j)
        }
        return songs.indices.groupBy(::find).values.map { group -> group.map(songs::get) }
    }

    private data class TransientState(
        val lyricsVisible: Boolean,
        val importing: Boolean,
        val onlineLyrics: OnlineLyricsUiState,
        val message: String?,
        val artworkColors: List<Int>,
    )

    private data class LibraryCore(
        val tracks: List<Track>,
        val streamed: List<Track>,
        val tracksById: Map<String, Track>,
        val keys: Map<String, TrackSortKeys>,
        val loaded: Boolean,
        val playlists: List<Playlist>,
        val player: PlaybackState,
        val usb: UsbBitPerfectState,
        val settings: UserSettings,
    )

    private data class IndexedTracks(
        val tracks: List<Track>,
        val streamed: List<Track>,
        val byId: Map<String, Track>,
        val keys: Map<String, TrackSortKeys>,
        val loaded: Boolean,
    )

    private data class LibrarySelection(
        val view: LibraryViewMode,
        val sort: LibrarySortMode,
        val folder: String?,
        val playlist: String?,
        val desc: Boolean,
        val custom: Boolean = false,
    )

    private data class SortSelection(
        val sort: LibrarySortMode,
        val folder: String?,
        val playlist: String?,
        val desc: Boolean,
    )

    private data class ArtworkRequest(
        val trackId: String,
        val coverPath: String?,
    )

    private fun String.displaySource(): String = when (this) {
        "lrclib" -> "LRCLIB"
        "netease" -> "网易云"
        "qqmusic" -> "QQ 音乐"
        "kugou" -> "酷狗"
        "amll-ttml" -> "AMLL"
        "applemusic" -> "Apple Music"
        "meting" -> "Meting"
        "wwoyun" -> "Wwoyun"
        "lrcapi" -> "LrcApi"
        else -> this
    }

    private companion object {
        const val KEY_MEDIA_ID = "media_id"
        const val KEY_POSITION = "position"
        const val KEY_QUEUE = "queue"
    const val KEY_QUEUE_JSON = "queue_json"
    const val KEY_ORIGIN_KIND = "origin_kind"
    const val KEY_ORIGIN_ID = "origin_id"
    const val KEY_ORIGIN_TITLE = "origin_title"
    const val KEY_ORIGIN_COVER = "origin_cover"
    const val KEY_RESUME_POINTS = "resume_points"
    const val KEY_ACTIVE_COLLECTION = "active_collection"
    const val KEY_ACTIVE_QUEUE = "active_queue_ids"
    const val KEY_ACTIVE_SONG_MAP = "active_song_map"
        const val KEY_VIEW_MODE = "view_mode"
        const val KEY_SORT_MODE = "sort_mode"
        const val KEY_SORT_DESC = "sort_desc"
        const val KEY_SORT_CUSTOM = "sort_custom"
        const val NOT_FOUND_RETRY_MS = 6 * 60 * 60_000L
        const val UPSTREAM_RETRY_MS = 30 * 60_000L
        const val AUTOMATIC_LYRICS_START_DELAY_MS = 2_000L
        const val AUTOMATIC_LYRICS_INTERVAL_MS = 1_500L
        const val MAX_FONT_BYTES = 256L * 1024 * 1024
        val TTML_ROOT = Regex("<(?:\\w+:)?tt(?:\\s|>)", RegexOption.IGNORE_CASE)
    }
}

/** 下载摘要里显示的体积：8.6 MB */
private fun humanBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024 * 1024 -> "%.2f GB".format(java.util.Locale.ROOT, bytes / 1024.0 / 1024 / 1024)
    bytes >= 1024L * 1024 -> "%.1f MB".format(java.util.Locale.ROOT, bytes / 1024.0 / 1024)
    bytes >= 1024L -> "%.0f KB".format(java.util.Locale.ROOT, bytes / 1024.0)
    else -> "$bytes B"
}
