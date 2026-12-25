package com.henrylumis.mediaprayer.ui.altar

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.palette.graphics.Palette
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.graphics.Outline
import android.view.ViewOutlineProvider
import android.widget.SeekBar
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import com.henrylumis.mediaprayer.MainActivity
import com.henrylumis.mediaprayer.PlaybackService
import com.henrylumis.mediaprayer.data.toArtworkSong
import com.henrylumis.mediaprayer.ui.common.ArtworkLoader
import com.henrylumis.mediaprayer.R
import com.henrylumis.mediaprayer.databinding.FragmentAltarBinding
import com.henrylumis.mediaprayer.ui.verses.LiveLyricsController
import com.henrylumis.mediaprayer.util.Prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

class AltarFragment : Fragment() {

    private var _binding: FragmentAltarBinding? = null
    private val binding get() = _binding!!
    private val handler = Handler(Looper.getMainLooper())
    private var progressRunnable: Runnable? = null
    private var listenerAttached = false
    private var playerListener: Player.Listener? = null
    private var observedPlayer: Player? = null
    private var visualizerAttached = false
    private var lastArtMediaId: String? = null
    private var userIsDraggingSeek = false
    private lateinit var audioManager: AudioManager
    private var volumeReceiver: BroadcastReceiver? = null
    private lateinit var liveLyrics: LiveLyricsController

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View {
        _binding = FragmentAltarBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        // Artwork identity is view-scoped: Fragment back-stack entries can survive
        // while replace() destroys their view. A newly inflated ImageView starts
        // with the launcher placeholder, so it must be rebound even when the
        // currently playing mediaId has not changed.
        lastArtMediaId = null
        binding.videoSurface.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setOval(0, 0, view.width, view.height)
            }
        }
        binding.videoSurface.clipToOutline = true
        binding.root.translationY = 0f
        binding.root.scaleX = 1f
        binding.root.scaleY = 1f
        binding.root.alpha = 1f
        val activity = activity as? MainActivity ?: return

        binding.btnPlayPause.contentDescription = "Play or pause"
        // The Now Playing surface supports vertical collapse only. Horizontal
        // swipes are deliberately inert: track changes happen exclusively from
        // the explicit Previous/Next buttons, never from artwork or blank space.
        binding.root.setOnTouchListener(object : View.OnTouchListener {
            private var downX = 0f
            private var downY = 0f
            private var downAt = 0L
            private var dragging = false
            private var horizontalIntent = false

            override fun onTouch(v: View, event: android.view.MotionEvent): Boolean {
                val density = resources.displayMetrics.density
                val slop = android.view.ViewConfiguration.get(requireContext()).scaledTouchSlop
                when (event.actionMasked) {
                    android.view.MotionEvent.ACTION_DOWN -> {
                        downX = event.rawX
                        downY = event.rawY
                        downAt = event.eventTime
                        dragging = false
                        horizontalIntent = false
                        binding.root.animate().cancel()
                        return true
                    }
                    android.view.MotionEvent.ACTION_MOVE -> {
                        val dx = event.rawX - downX
                        val dy = event.rawY - downY
                        if (!dragging && !horizontalIntent &&
                            (kotlin.math.abs(dx) > slop || kotlin.math.abs(dy) > slop)) {
                            horizontalIntent = kotlin.math.abs(dx) > kotlin.math.abs(dy) * 1.15f
                            dragging = !horizontalIntent && dy > 0f
                        }
                        if (horizontalIntent) {
                            // Explicitly consume without changing track or screen.
                            return true
                        }
                        if (dragging) {
                            val distance = dy.coerceAtLeast(0f)
                            binding.root.translationY = distance
                            val progress = (distance / (binding.root.height * 0.92f).coerceAtLeast(1f)).coerceIn(0f, 1f)
                            binding.root.alpha = 1f - progress * 0.10f
                        }
                        return true
                    }
                    android.view.MotionEvent.ACTION_UP -> {
                        if (!dragging || horizontalIntent) {
                            binding.root.animate().translationY(0f).alpha(1f).setDuration(150L).start()
                            return true
                        }
                        val distance = (event.rawY - downY).coerceAtLeast(0f)
                        val elapsed = (event.eventTime - downAt).coerceAtLeast(1L)
                        val velocity = distance / elapsed.toFloat() * 1000f
                        val shouldCollapse = distance > 96f * density ||
                            (distance > 24f * density && velocity > 780f)
                        if (shouldCollapse) {
                            binding.root.animate().translationY(binding.root.height.toFloat())
                                .alpha(0.90f)
                                .setDuration(190L)
                                .setInterpolator(android.view.animation.DecelerateInterpolator(1.35f))
                                .withEndAction {
                                    binding.root.translationY = 0f
                                    binding.root.alpha = 1f
                                    activity.collapseNowPlaying()
                                }.start()
                        } else {
                            binding.root.animate().translationY(0f).alpha(1f)
                                .setDuration(210L)
                                .setInterpolator(android.view.animation.DecelerateInterpolator(1.5f))
                                .start()
                        }
                        dragging = false
                        return true
                    }
                    android.view.MotionEvent.ACTION_CANCEL -> {
                        binding.root.animate().translationY(0f).alpha(1f).setDuration(170L).start()
                        dragging = false
                        horizontalIntent = false
                        return true
                    }
                }
                return true
            }
        })

        binding.btnPlayPause.setOnClickListener { activity.togglePlayPause() }
        binding.btnNext.setOnClickListener {
            activity.skipNext()
            updateNowPlaying() // instant visual change; audio itself fades in underneath
        }
        binding.btnPrev.setOnClickListener {
            activity.skipPrevious()
            updateNowPlaying()
        }

        binding.seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {}
            override fun onStartTrackingTouch(seekBar: SeekBar?) { userIsDraggingSeek = true }
            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                userIsDraggingSeek = false
                activity.seekTo(seekBar?.progress?.toLong() ?: 0L)
            }
        })

        setupVolumeSlider()
        setupShuffleRepeat()

        liveLyrics = LiveLyricsController(
            this,
            binding.liveLyricsSection.liveLyricsList,
            binding.liveLyricsSection.liveLyricsMode,
            binding.liveLyricsSection.liveLyricsEmpty,
            binding.liveLyricsSection.root,
            binding.liveLyricsSection.liveLyricsPreview
        )
        // Secondary Now Playing destinations live in one quiet action rail.
        // They are direct destinations rather than a second navigation menu.
        binding.actionQueue.setOnClickListener { activity.openQueue() }
        binding.actionLyrics.setOnClickListener { activity.openVerses() }
        binding.actionPlaylists.setOnClickListener { activity.openPlaylists() }
        binding.actionSettings.setOnClickListener { activity.openSignal() }

        attachVisualizerWhenReady()
        attachPlayerListenerWhenReady()

        binding.visualizer.onAmplitude = { amp -> binding.shaderBackground.setAmplitude(amp) }
    }


    private fun setupVolumeSlider() {
        audioManager = requireContext().getSystemService(Context.AUDIO_SERVICE) as AudioManager
        refreshVolumeDisplay()
        binding.volumeSlider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, progress, 0)
                    updateVolumePercentText(progress)
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
    }

    private fun refreshVolumeDisplay() {
        if (_binding == null || !::audioManager.isInitialized) return
        val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val current = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        binding.volumeSlider.max = max
        binding.volumeSlider.progress = current
        updateVolumePercentText(current, max)
    }

    private fun updateVolumePercentText(current: Int, max: Int = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)) {
        if (_binding == null) return
        val percent = if (max > 0) (current * 100) / max else 0
        binding.volumePercent.text = "$percent%"
    }

    /** Picks up volume changes made via the phone's hardware volume buttons
     *  (or any other app) so the slider and percentage stay accurate live. */
    private fun registerVolumeReceiver() {
        if (volumeReceiver != null) return
        volumeReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                refreshVolumeDisplay()
            }
        }
        try {
            requireContext().registerReceiver(
                volumeReceiver,
                IntentFilter("android.media.VOLUME_CHANGED_ACTION")
            )
        } catch (_: Exception) {
        }
    }

    private fun unregisterVolumeReceiver() {
        volumeReceiver?.let {
            try { requireContext().unregisterReceiver(it) } catch (_: Exception) {}
        }
        volumeReceiver = null
    }

    override fun onResume() {
        super.onResume()
        registerVolumeReceiver()
        refreshVolumeDisplay()
    }

    override fun onPause() {
        unregisterVolumeReceiver()
        super.onPause()
    }

    private fun setupShuffleRepeat() {
        val activity = activity as? MainActivity ?: return
        updateShuffleIcon()
        updateRepeatIcon()

        binding.btnShuffle.setOnClickListener {
            val player = activity.player ?: return@setOnClickListener
            player.shuffleModeEnabled = !player.shuffleModeEnabled
            updateShuffleIcon()
        }
        binding.btnRepeat.setOnClickListener {
            val player = activity.player ?: return@setOnClickListener
            player.repeatMode = when (player.repeatMode) {
                Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                else -> Player.REPEAT_MODE_OFF
            }
            updateRepeatIcon()
        }
    }

    private fun updateShuffleIcon() {
        val player = (activity as? MainActivity)?.player ?: return
        val enabled = player.shuffleModeEnabled
        binding.btnShuffle.alpha = if (enabled) 1f else 0.5f
        binding.btnShuffle.contentDescription = if (enabled) "Shuffle on" else "Shuffle off"
        binding.btnShuffle.imageTintList = android.content.res.ColorStateList.valueOf(
            resources.getColor(if (enabled) R.color.accent_cyan else R.color.text_secondary, null)
        )
    }

    private fun updateRepeatIcon() {
        val player = (activity as? MainActivity)?.player ?: return
        val mode = player.repeatMode
        binding.btnRepeat.alpha = if (mode == Player.REPEAT_MODE_OFF) 0.5f else 1f
        binding.btnRepeat.contentDescription = when (mode) {
            Player.REPEAT_MODE_ALL -> "Repeat all"
            Player.REPEAT_MODE_ONE -> "Repeat one"
            else -> "Repeat off"
        }
        // Distinct colors so "repeat all" vs "repeat one" are tellable at a
        // glance, not just on/off -- previously both looked identical.
        val color = when (mode) {
            Player.REPEAT_MODE_ALL -> R.color.accent_cyan
            Player.REPEAT_MODE_ONE -> R.color.accent_purple
            else -> R.color.text_secondary
        }
        binding.btnRepeat.imageTintList = android.content.res.ColorStateList.valueOf(resources.getColor(color, null))
        // Keep the same unmistakable repeat-arrows icon in every mode; a small
        // "1" badge makes Repeat One immediately distinguishable from Repeat All.
        binding.btnRepeat.setImageResource(R.drawable.ic_repeat)
        binding.repeatOneBadge.visibility = if (mode == Player.REPEAT_MODE_ONE) View.VISIBLE else View.GONE
    }

    private fun attachVisualizerWhenReady() {
        val activity = activity as? MainActivity ?: return
        val exo = activity.exoPlayerForVisualizer
        if (exo != null) {
            binding.visualizer.attachTo(exo)
            visualizerAttached = true
            return
        }
        if (_binding == null) return
        handler.postDelayed({ if (isAdded && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) && _binding != null && !visualizerAttached) attachVisualizerWhenReady() }, 300)
    }

    private fun attachPlayerListenerWhenReady() {
        if (listenerAttached) return
        val activity = activity as? MainActivity ?: return
        val player = activity.player
        if (player != null) {
            val listener = object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    updatePlayPauseButton(isPlaying)
                    updatePlaybackStatus()
                }
                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                    updateNowPlaying()
                    updatePlaybackStatus()
                    updateShuffleIcon()
                    updateRepeatIcon()
                }

                override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
                    updateShuffleIcon()
                }

                override fun onRepeatModeChanged(repeatMode: Int) {
                    updateRepeatIcon()
                }
            }
            playerListener = listener
            observedPlayer = player
            player.addListener(listener)
            listenerAttached = true
            updatePlayPauseButton(player.isPlaying)
            updateNowPlaying()
            return
        }
        if (_binding == null) return
        handler.postDelayed({ if (isAdded && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) && _binding != null && !listenerAttached) attachPlayerListenerWhenReady() }, 300)
    }

    private fun detachPlayerListener() {
        val player = observedPlayer
        val listener = playerListener
        if (player != null && listener != null) {
            try { player.removeListener(listener) } catch (_: Exception) { }
        }
        playerListener = null
        observedPlayer = null
        listenerAttached = false
    }

    private fun updatePlayPauseButton(isPlaying: Boolean) {
        if (_binding == null) return
        binding.btnPlayPause.text = null
        binding.btnPlayPause.contentDescription = if (isPlaying) "Pause" else "Play"
        binding.btnPlayPause.setIconResource(
            if (isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
        )
        binding.visualizer.setPlaying(isPlaying)
    }

    private fun updateNowPlaying() {
        if (::liveLyrics.isInitialized) liveLyrics.refresh()
        val activity = activity as? MainActivity ?: return
        // Prefer the crossfade-pending track (if a manual skip/select is currently
        // fading in) so the screen updates the instant you tap, not several
        // seconds later when the audio handoff actually completes.
        val item = activity.pendingTrack ?: activity.player?.currentMediaItem
        binding.trackTitle.text = item?.mediaMetadata?.title?.toString() ?: "Nothing playing"
        binding.trackArtist.text = item?.mediaMetadata?.artist?.toString() ?: "Open Library to pick a song"
        binding.trackAlbum.text = item?.mediaMetadata?.albumTitle?.toString().orEmpty()
        binding.trackAlbum.visibility = if (item?.mediaMetadata?.albumTitle != null) View.VISIBLE else View.GONE
        updatePlaybackStatus()
        loadAlbumArt(item)
    }

    private fun updatePlaybackStatus() {
        if (_binding == null) return
        val activity = activity as? MainActivity ?: return
        val item = activity.pendingTrack ?: activity.player?.currentMediaItem
        val player = activity.player
        if (item == null) {
            binding.playbackStatus.text = "READY"
            binding.playbackStatus.setTextColor(resources.getColor(R.color.text_secondary, null))
            binding.queuePosition.text = ""
            return
        }
        if (activity.pendingTrack != null) {
            binding.playbackStatus.text = "CROSSFADE • NEXT"
            binding.playbackStatus.setTextColor(resources.getColor(R.color.accent_purple, null))
        } else {
            binding.playbackStatus.text = if (player?.isPlaying == true) "PLAYING" else "PAUSED"
            binding.playbackStatus.setTextColor(resources.getColor(R.color.accent_cyan, null))
        }
        val count = player?.mediaItemCount ?: 0
        val index = player?.currentMediaItemIndex ?: -1
        binding.queuePosition.text = if (count > 0 && index >= 0) "TRACK ${index + 1} / $count" else ""
    }

    private fun loadAlbumArt(item: MediaItem?) {
        val isVideo = item?.mediaMetadata?.extras?.getBoolean("is_video", false) == true
        binding.videoSurface.visibility = if (isVideo) View.VISIBLE else View.GONE
        binding.albumArt.visibility = if (isVideo) View.GONE else View.VISIBLE
        binding.videoSurface.bringToFront()
        PlaybackService.instance?.setVideoTextureView(if (isVideo) binding.videoSurface else null)
        val mediaId = item?.mediaId
        if (mediaId == lastArtMediaId) return
        lastArtMediaId = mediaId

        if (item == null) {
            binding.albumArt.setImageResource(R.mipmap.ic_launcher)
            binding.shaderBackground.setPaletteColors(
                listOf(0xFF00E5FF.toInt(), 0xFF7C4DFF.toInt(), 0xFFFF4081.toInt())
            )
            return
        }
        val artworkSong = item.toArtworkSong()
        if (artworkSong == null || artworkSong.isVideo) {
            binding.albumArt.setImageResource(R.mipmap.ic_launcher)
            return
        }

        // All app surfaces now use the same album-keyed memory/disk cache. A cache
        // hit is applied synchronously; a disk hit is decoded by ArtworkLoader off
        // the main thread. We never independently reopen the audio file here.
        val cached = ArtworkLoader.peek(artworkSong, ArtworkLoader.FOREGROUND_ARTWORK_EDGE)
        if (cached != null) {
            binding.albumArt.setImageBitmap(cached)
            extractPaletteAsync(cached, mediaId)
            return
        }
        ArtworkLoader.loadForeground(requireContext(), artworkSong) { bitmap ->
            if (_binding == null || lastArtMediaId != mediaId) return@loadForeground
            if (bitmap != null) {
                binding.albumArt.setImageBitmap(bitmap)
                extractPaletteAsync(bitmap, mediaId)
            } else if (cached == null) {
                binding.albumArt.setImageResource(R.mipmap.ic_launcher)
                binding.shaderBackground.setPaletteColors(
                    listOf(0xFF00E5FF.toInt(), 0xFF7C4DFF.toInt(), 0xFFFF4081.toInt())
                )
            }
        }
    }

    private fun extractPaletteAsync(bitmap: android.graphics.Bitmap, requestedMediaId: String?) {
        viewLifecycleOwner.lifecycleScope.launch {
            val colors = withContext(Dispatchers.IO) {
                try {
                    val palette = Palette.from(bitmap).generate()
                    listOfNotNull(
                        palette.vibrantSwatch?.rgb,
                        palette.dominantSwatch?.rgb,
                        palette.mutedSwatch?.rgb
                    )
                } catch (e: Exception) {
                    emptyList()
                }
            }
            if (_binding != null && lastArtMediaId == requestedMediaId && colors.isNotEmpty()) {
                binding.shaderBackground.setPaletteColors(colors)
            }
        }
    }

    private fun startProgressUpdates() {
        var lastPendingState = false
        progressRunnable = object : Runnable {
            override fun run() {
                val activity = activity as? MainActivity
                val player = activity?.player
                val isPending = activity?.pendingTrack != null

                // Catch pending-track changes triggered from Library/Queue (not just
                // the buttons on this screen) within one tick.
                if (isPending != lastPendingState) {
                    lastPendingState = isPending
                    updateNowPlaying()
                }

                if (player != null && _binding != null) {
                    // A pending crossfade track is not the active player yet.
                    // Seeking during this tiny handoff window would otherwise
                    // seek the outgoing song and make the new track appear to
                    // ignore the user's gesture. Keep the timeline visibly calm
                    // until the handoff completes.
                    binding.seekBar.isEnabled = !isPending
                    binding.seekBar.alpha = if (isPending) 0.55f else 1f

                    if (isPending) {
                        // Audio is still fading in underneath -- show the new
                        // track "at the start" rather than the outgoing track's
                        // real (soon-to-be-irrelevant) position.
                        binding.seekBar.progress = 0
                        val pendingItem = activity?.pendingTrack
                        val pendingDuration = pendingItem?.mediaMetadata?.extras?.getLong("duration_ms", 0L) ?: 0L
                        binding.timeReadout.text = "0:00"
                        binding.durationReadout.text = if (pendingDuration > 0L) format(pendingDuration) else "--:--"
                    } else if (player.duration > 0) {
                        val pos = player.currentPosition.coerceAtLeast(0)
                        val dur = player.duration.coerceAtLeast(1)
                        binding.seekBar.max = dur.toInt()
                        if (!userIsDraggingSeek) binding.seekBar.progress = pos.toInt()
                        binding.timeReadout.text = format(pos)
                    binding.durationReadout.text = format(dur)
                    }
                    updatePlayPauseButton(player.isPlaying)
                    updatePlaybackStatus()
                }
                handler.postDelayed(this, 500)
            }
        }
        handler.post(progressRunnable!!)
    }

    private fun format(ms: Long): String {
        val s = TimeUnit.MILLISECONDS.toSeconds(ms)
        return String.format("%d:%02d", s / 60, s % 60)
    }

    override fun onStop() {
        // Decorative rendering and UI-only observers must stop; audio playback
        // remains owned by PlaybackService and continues independently.
        progressRunnable?.let { handler.removeCallbacks(it) }
        progressRunnable = null
        if (::liveLyrics.isInitialized) liveLyrics.stop()
        detachPlayerListener()
        _binding?.visualizer?.release()
        visualizerAttached = false
        _binding?.shaderBackground?.setMotionEnabled(false)
        super.onStop()
    }

    override fun onStart() {
        super.onStart()
        if (_binding != null) {
            _binding?.shaderBackground?.setMotionEnabled(true)
            if (::liveLyrics.isInitialized) liveLyrics.start()
            attachVisualizerWhenReady()
            attachPlayerListenerWhenReady()
            startProgressUpdates()
        }
    }

    override fun onDestroyView() {
        if (::liveLyrics.isInitialized) liveLyrics.stop()
        progressRunnable?.let { handler.removeCallbacks(it) }
        detachPlayerListener()
        PlaybackService.instance?.setVideoTextureView(null)
        binding.visualizer.release()
        binding.shaderBackground.setMotionEnabled(false)
        // Do not retain the previous view's rendered-art marker. The Fragment
        // instance may remain on the back stack and later receive a fresh view
        // for the same track; that new ImageView still needs its artwork applied.
        lastArtMediaId = null
        super.onDestroyView()
        _binding = null
    }
}
