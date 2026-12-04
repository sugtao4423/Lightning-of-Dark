package sugtao4423.lod.ui.tweet

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.speech.RecognizerIntent
import androidx.activity.result.ActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.core.content.IntentCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import sugtao4423.lod.R
import sugtao4423.lod.databinding.ActivityTweetBinding
import sugtao4423.lod.playing_music_data.PlayingMusicData
import sugtao4423.lod.ui.LoDBaseActivity
import sugtao4423.lod.ui.adapter.SelectedMediaAdapter
import sugtao4423.lod.ui.adapter.tweet.TweetListAdapter
import sugtao4423.twitter4j.Status

class TweetActivity : LoDBaseActivity() {

    companion object {
        const val INTENT_EXTRA_KEY_TYPE = "type"
        const val INTENT_EXTRA_KEY_TEXT = "text"
        const val INTENT_EXTRA_KEY_STATUS = "status"

        const val TYPE_NEWTWEET = 0
        const val TYPE_REPLY = 1
        const val TYPE_QUOTERT = 2
        const val TYPE_UNOFFICIALRT = 3
        const val TYPE_PAKUTSUI = 4
        const val TYPE_EXTERNALTEXT = 5
    }

    private val pickMedia =
        registerForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) {
            viewModel.onMediaPicked(it)
        }

    private val startForResultSpeech =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result: ActivityResult? ->
            viewModel.onSpeeched(result)
        }

    private val viewModel: TweetActivityViewModel by viewModels()
    private val binding by lazy { ActivityTweetBinding.inflate(layoutInflater) }
    private val selectedMediaAdapter by lazy { SelectedMediaAdapter(viewModel::onMediaChanged) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportActionBar?.setDisplayShowHomeEnabled(false)
        setContentView(binding.root)

        binding.apply {
            selectedMedias.adapter = selectedMediaAdapter

            micButton.setOnClickListener { requestSpeechInput() }
            musicButton.setOnClickListener { appendPlayingMusicData() }
            textOptionButton.setOnClickListener { showTextOptionDialog() }
            tweetButton.setOnClickListener { viewModel.clickTweet() }
            imageSelectButton.setOnClickListener { pickMedia() }
            closeButton.setOnClickListener { viewModel.clickClose() }

            tweetEdit.doAfterTextChanged {
                viewModel.onTweetTextChanged(it?.toString() ?: "")
            }
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { viewModel.uiState.collect(::render) }
                launch { viewModel.selectedMedias.collect(selectedMediaAdapter::submit) }
                launch { viewModel.events.collect(::handleEvent) }
            }
        }

        viewModel.start(parseIntent())
    }

    private fun parseIntent(): TweetIntent {
        if (intent.action == Intent.ACTION_SEND || intent.action == Intent.ACTION_SEND_MULTIPLE) {
            val images = if (intent.action == Intent.ACTION_SEND) {
                IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                    ?.let { listOf(it) }
            } else {
                IntentCompat.getParcelableArrayListExtra(
                    intent, Intent.EXTRA_STREAM, Uri::class.java
                )
            }
            return TweetIntent.External(
                intent.getStringExtra(Intent.EXTRA_SUBJECT) ?: "",
                intent.getStringExtra(Intent.EXTRA_TEXT) ?: "",
                images,
            )
        }

        return TweetIntent.Internal(
            intent.getIntExtra(INTENT_EXTRA_KEY_TYPE, TYPE_NEWTWEET),
            IntentCompat.getSerializableExtra(intent, INTENT_EXTRA_KEY_STATUS, Status::class.java),
            intent.getStringExtra(INTENT_EXTRA_KEY_TEXT),
        )
    }

    private fun render(state: TweetUiState) {
        state.actionBarTitle?.let {
            supportActionBar?.title = getString(it)
        } ?: supportActionBar?.hide()
        binding.accountScreenName.text = state.accountScreenName

        if (state.tweetText != binding.tweetEdit.text.toString()) {
            binding.tweetEdit.setText(state.tweetText)
        }
        binding.tweetEdit.prefixLength = state.prefixLength
        binding.tweetButton.isEnabled = state.isTweetButtonEnabled
        binding.remainingCount.text = state.remainingTextCount.toString()
        binding.remainingCount.setTextColor(
            getColor(if (state.isValidTextCount) R.color.tweetTextRemainCount else R.color.tweetTextRemainCountError)
        )
    }

    private fun handleEvent(event: TweetEvent) = when (event) {
        is TweetEvent.Finish -> finish()
        is TweetEvent.ShowOriginStatus -> {
            TweetListAdapter(this).apply {
                add(event.status)
                binding.originStatus.adapter = this
            }
            binding.originStatus.isVisible = true
        }

        is TweetEvent.SetTextSelectionEnd -> binding.tweetEdit.setSelection(binding.tweetEdit.text!!.length)
        is TweetEvent.ShowProgressDialog -> TweetProgressDialog().show(supportFragmentManager, null)
    }

    private fun requestSpeechInput() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(
                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
            )
            putExtra(RecognizerIntent.EXTRA_PROMPT, getString(R.string.voice_input))
        }
        startForResultSpeech.launch(intent)
    }

    private fun appendPlayingMusicData() {
        val playingMusicData = PlayingMusicData(this).getPlayingMusicData()
        viewModel.onGotPlayingMusicData(playingMusicData)
    }

    private fun showTextOptionDialog() {
        AlertDialog.Builder(this).apply {
            setItems(R.array.text_options) { _, which ->
                when (which) {
                    0 -> viewModel.textOptionOmatase()
                    1 -> viewModel.textOptionTotsuzenNoShi()
                }
            }
            show()
        }
    }

    private fun pickMedia() {
        val request = PickVisualMediaRequest.Builder()
            .setMediaType(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
            .setOrderedSelection(true)
            .build()
        pickMedia.launch(request)
    }

}
