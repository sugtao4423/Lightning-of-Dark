package sugtao4423.lod.ui.tweet

import android.app.Activity
import android.app.Application
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.speech.RecognizerIntent
import androidx.activity.result.ActivityResult
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.twitter.twittertext.TwitterTextParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import sugtao4423.lod.App
import sugtao4423.lod.R
import sugtao4423.lod.entity.NewTweetMedia
import sugtao4423.lod.entity.NewTweetMediaStatus
import sugtao4423.lod.entity.NewTweetMediaType
import sugtao4423.lod.entity.Resolution
import sugtao4423.lod.playing_music_data.MusicDataKey
import sugtao4423.lod.utils.Regex
import sugtao4423.lod.utils.showToast
import sugtao4423.lod.utils.toStatusUrl
import sugtao4423.twitter4j.Status
import sugtao4423.twitterweb4j.model.CreateTweet
import kotlin.math.max
import kotlin.math.round

sealed interface TweetIntent {
    data class Internal(val type: Int, val toStatus: Status?, val text: String?) : TweetIntent
    data class External(val subject: String, val text: String, val images: List<Uri>?) : TweetIntent
}

data class TweetUiState(
    val accountScreenName: String = "",
    val actionBarTitle: Int? = null,

    val tweetText: String = "",
    val prefixLength: Int = 0,

    val isTweetButtonEnabled: Boolean = true,
) {
    private val parsed = TwitterTextParser.parseTweet(tweetText)
    val remainingTextCount: Int = 140 - parsed.weightedLength.let {
        if (it % 2 == 0) it / 2 else (it + 1) / 2
    }
    val isValidTextCount: Boolean = parsed.isValid || remainingTextCount == 140
}

sealed interface TweetEvent {
    data object Finish : TweetEvent
    data class ShowOriginStatus(val status: Status) : TweetEvent
    data object SetTextSelectionEnd : TweetEvent
    data object ShowProgressDialog : TweetEvent
}

class TweetActivityViewModel(application: Application) : AndroidViewModel(application) {

    companion object {
        const val MAX_MEDIA_COUNT = 20
        const val MAX_IMAGE_SIZE = 5 * 1024 * 1024L
        const val MAX_IMAGE_RESOLUTION = 8192
    }

    private var started = false
    private val app = getApplication<App>()

    private var tweetType: Int = TweetActivity.TYPE_NEWTWEET
    private var toStatus: Status? = null
    private var externalText: String? = null

    private val _uiState = MutableStateFlow(
        TweetUiState(accountScreenName = "@${app.account.screenName}")
    )
    val uiState = _uiState.asStateFlow()

    private var selectedMediaId = 0L
    private val _selectedMedias = MutableStateFlow<List<NewTweetMedia>>(listOf())
    val selectedMedias = _selectedMedias.asStateFlow()

    private val _tweetProgress = MutableStateFlow(0)
    val tweetProgress = _tweetProgress.asStateFlow()

    private val _events = Channel<TweetEvent>(Channel.BUFFERED)
    val events = _events.receiveAsFlow()

    fun start(intent: TweetIntent) {
        if (started) return
        started = true

        if (intent is TweetIntent.Internal) {
            tweetType = intent.type
            toStatus = intent.toStatus?.let { if (it.isRetweet) it.retweetedStatus else it }
            externalText = intent.text
        } else if (intent is TweetIntent.External) {
            tweetType = TweetActivity.TYPE_EXTERNALTEXT

            val ytShare = Regex.youtubeShareSubject.matcher(intent.subject)
            externalText = when {
                ytShare.find() -> "${ytShare.group(Regex.youtubeVideoNameGroup)} ${intent.text} @YouTubeより"
                intent.subject.isEmpty() -> intent.text
                else -> "${intent.subject} ${intent.text}"
            }

            intent.images?.let { onMediaPicked(it) }
        }
        applyUi()
    }

    private fun applyUi() {
        val actionBarTitle = when (tweetType) {
            TweetActivity.TYPE_REPLY, TweetActivity.TYPE_QUOTERT -> null
            TweetActivity.TYPE_UNOFFICIALRT -> R.string.unofficial_rt
            else -> R.string.new_tweet
        }
        _uiState.update { it.copy(actionBarTitle = actionBarTitle) }

        when (tweetType) {
            TweetActivity.TYPE_REPLY, TweetActivity.TYPE_QUOTERT ->
                _events.trySend(TweetEvent.ShowOriginStatus(toStatus!!))
        }

        when (tweetType) {
            TweetActivity.TYPE_REPLY -> {
                val mentionUsers =
                    setOf(toStatus!!.user.screenName) + toStatus!!.userMentionEntities.filter {
                        it.id != app.account.id
                    }.map { it.screenName }.toSet()
                val replyUserScreenNames = mentionUsers.joinToString(" @", "@") + " "
                _uiState.update {
                    it.copy(
                        tweetText = replyUserScreenNames,
                        prefixLength = replyUserScreenNames.length,
                    )
                }
            }

            TweetActivity.TYPE_UNOFFICIALRT -> {
                val unOfficial = " RT @${toStatus!!.user.screenName}: ${toStatus!!.text}"
                _uiState.update { it.copy(tweetText = unOfficial) }
            }

            TweetActivity.TYPE_PAKUTSUI -> {
                _uiState.update { it.copy(tweetText = toStatus!!.text) }
                _events.trySend(TweetEvent.SetTextSelectionEnd)
            }

            TweetActivity.TYPE_EXTERNALTEXT -> {
                _uiState.update { it.copy(tweetText = externalText ?: "") }
                _events.trySend(TweetEvent.SetTextSelectionEnd)
            }
        }
    }

    fun onTweetTextChanged(string: String) = _uiState.update {
        it.copy(tweetText = string)
    }

    fun clickClose() = _events.trySend(TweetEvent.Finish)

    fun clickTweet() {
        val text = _uiState.value.tweetText.substring(_uiState.value.prefixLength)
        val createTweet = CreateTweet(text)

        when (tweetType) {
            TweetActivity.TYPE_REPLY -> createTweet.inReplyToStatusId = toStatus!!.id
            TweetActivity.TYPE_QUOTERT -> createTweet.attachmentUrl = toStatus!!.toStatusUrl()
        }

        _uiState.update { it.copy(isTweetButtonEnabled = false) }
        if (_selectedMedias.value.isEmpty()) {
            tweetOnlyText(createTweet)
        } else {
            tweetWithMedias(createTweet)
        }.invokeOnCompletion {
            _uiState.update { it.copy(isTweetButtonEnabled = true) }
        }
    }

    private fun tweetOnlyText(tweet: CreateTweet): Job = Job().apply {
        app.updateStatus(tweet)
        _events.trySend(TweetEvent.Finish)
    }

    private fun tweetWithMedias(tweet: CreateTweet): Job = viewModelScope.launch {
        _tweetProgress.update { 0 }
        _events.trySend(TweetEvent.ShowProgressDialog)

        val mediaUris = _selectedMedias.value.map { it.uri }
        val totalMedias = mediaUris.size

        tweet.mediaIds = runCatching {
            withContext(Dispatchers.IO) {
                mediaUris.mapIndexed { index, uri ->
                    val mediaId = app.uploadMedia(uri)
                    _tweetProgress.update { ((index + 1) * 99 / totalMedias) }
                    mediaId
                }
            }
        }.getOrElse {
            _tweetProgress.update { 100 }
            app.showToast(R.string.error_upload_media)
            return@launch
        }

        val result = withContext(Dispatchers.IO) { app.updateStatus(tweet).await() }
        _tweetProgress.update { 100 }
        if (result != null) {
            _events.trySend(TweetEvent.Finish)
        }
    }

    fun onMediaChanged(medias: List<NewTweetMedia>, isAdd: Boolean = false) {
        val newMedias = if (isAdd) _selectedMedias.value + medias else medias
        _selectedMedias.update { newMedias }

        val isValidCount = newMedias.size <= MAX_MEDIA_COUNT
        val allOk = newMedias.all { it.status == NewTweetMediaStatus.OK }
        _uiState.update { it.copy(isTweetButtonEnabled = isValidCount && allOk) }
    }

    fun onMediaPicked(uris: List<Uri>) {
        if (uris.isEmpty()) return

        val medias = uris.map(::getMediaData)
        if (medias.any { it.status == NewTweetMediaStatus.UNKNOWN_TYPE }) {
            app.showToast(R.string.error_select_media)
        }
        if (medias.any { it.status.isFileTooLarge }) {
            app.showToast(R.string.error_select_image_size_too_large)
        }
        if (medias.any { it.status.isResolutionTooLarge }) {
            app.showToast(R.string.error_select_image_resolution_too_large)
        }
        onMediaChanged(medias, true)
    }

    fun onSpeeched(result: ActivityResult?) {
        if (result?.resultCode != Activity.RESULT_OK || result.data == null) return

        val results =
            result.data!!.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS) ?: arrayListOf("")
        _uiState.update { it.copy(tweetText = it.tweetText + results[0]) }
        _events.trySend(TweetEvent.SetTextSelectionEnd)
    }

    fun onGotPlayingMusicData(playingMusicData: HashMap<MusicDataKey, String>?) {
        if (playingMusicData == null) return

        val title = playingMusicData[MusicDataKey.TITLE]!!
        val artist = playingMusicData[MusicDataKey.ARTIST]!!
        val album = playingMusicData[MusicDataKey.ALBUM]!!
        val nowPlayingFormat = app.prefRepository.nowPlayingFormat.ifEmpty {
            "%artist% - %track% #nowplaying"
        }
        val str = nowPlayingFormat
            .replace("%track%", title)
            .replace("%artist%", artist)
            .replace("%album%", album)

        _uiState.update { it.copy(tweetText = it.tweetText + str) }
        _events.trySend(TweetEvent.SetTextSelectionEnd)
    }

    fun textOptionOmatase() {
        _uiState.update {
            it.copy(tweetText = it.tweetText.toCharArray().joinToString("　"))
        }
        _events.trySend(TweetEvent.SetTextSelectionEnd)
    }

    fun textOptionTotsuzenNoShi() {
        fun stringSize(text: String): Double = text.toCharArray().fold(0.0) { buf, value ->
            buf + if (value.toString().toByteArray().size <= 1) .5 else 1.0
        }

        val lines = _uiState.value.tweetText.split("\n")
        val maxWidthLength = lines.maxOf { stringSize(it) }
        val repeatCount = round(maxWidthLength).toInt()

        var dead = "＿" + "人".repeat(repeatCount) + "＿\n"
        lines.forEach {
            val spacers = if (stringSize(it) == maxWidthLength) {
                ""
            } else {
                " ".repeat(((repeatCount - stringSize(it)) * 3).toInt())
            }
            dead += "＞ ${it}${spacers} ＜\n"
        }
        dead += "￣" + "Y^".repeat(repeatCount) + "￣"

        _uiState.update { it.copy(tweetText = dead) }
        _events.trySend(TweetEvent.SetTextSelectionEnd)
    }

    private fun getMediaData(uri: Uri): NewTweetMedia {
        val mimeType = app.contentResolver.getType(uri)
        val type = when {
            mimeType == null -> NewTweetMediaType.UNKNOWN
            mimeType == "image/gif" -> NewTweetMediaType.GIF
            mimeType.startsWith("image/") -> NewTweetMediaType.IMAGE
            mimeType.startsWith("video/") -> NewTweetMediaType.VIDEO
            else -> NewTweetMediaType.UNKNOWN
        }

        val size = app.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            cursor.moveToFirst()
            cursor.getColumnIndex(OpenableColumns.SIZE).let {
                cursor.getLong(it)
            }
        } ?: 0L

        val resolution = if (type == NewTweetMediaType.IMAGE) {
            getImageResolution(uri) ?: Resolution(0, 0)
        } else null

        val status = when (type) {
            NewTweetMediaType.UNKNOWN -> NewTweetMediaStatus.UNKNOWN_TYPE
            NewTweetMediaType.IMAGE -> {
                val isSizeTooLarge = size > MAX_IMAGE_SIZE
                val isResolutionTooLarge =
                    max(resolution!!.width, resolution.height) > MAX_IMAGE_RESOLUTION

                when {
                    isSizeTooLarge && isResolutionTooLarge -> NewTweetMediaStatus.ALL_TOO_LARGE
                    isSizeTooLarge -> NewTweetMediaStatus.FILE_TOO_LARGE
                    isResolutionTooLarge -> NewTweetMediaStatus.RESOLUTION_TOO_LARGE
                    else -> NewTweetMediaStatus.OK
                }
            }

            else -> NewTweetMediaStatus.OK
        }

        return NewTweetMedia(selectedMediaId++, uri, type, size, resolution, status)
    }

    private fun getImageResolution(uri: Uri): Resolution? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        app.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, options)
        }
        if (options.outWidth <= 0 || options.outHeight <= 0) return null

        val rotation = app.contentResolver.openInputStream(uri)?.use {
            val orientation = ExifInterface(it).getAttributeInt(
                ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL
            )
            when (orientation) {
                ExifInterface.ORIENTATION_ROTATE_90,
                ExifInterface.ORIENTATION_ROTATE_270,
                ExifInterface.ORIENTATION_TRANSPOSE,
                ExifInterface.ORIENTATION_TRANSVERSE -> true

                else -> false
            }
        } ?: false

        return Resolution(
            if (rotation) options.outHeight else options.outWidth,
            if (rotation) options.outWidth else options.outHeight,
        )
    }

}
