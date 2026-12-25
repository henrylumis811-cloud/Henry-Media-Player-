package com.henrylumis.mediaprayer

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.View
import android.graphics.Outline
import android.view.ViewOutlineProvider
import android.widget.Toast
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.MoreExecutors
import com.henrylumis.mediaprayer.data.MusicScanner
import com.henrylumis.mediaprayer.data.Song
import com.henrylumis.mediaprayer.data.SongSorter
import com.henrylumis.mediaprayer.data.toMediaItem
import com.henrylumis.mediaprayer.data.toArtworkSong
import com.henrylumis.mediaprayer.ui.common.ArtworkLoader
import com.henrylumis.mediaprayer.databinding.ActivityMainBinding
import com.henrylumis.mediaprayer.ui.altar.AltarFragment
import com.henrylumis.mediaprayer.ui.library.LibraryFragment
import com.henrylumis.mediaprayer.ui.playlists.PlaylistsFragment
import com.henrylumis.mediaprayer.ui.queue.QueueFragment
import com.henrylumis.mediaprayer.ui.signal.SignalFragment
import com.henrylumis.mediaprayer.ui.verses.VersesFragment
import com.henrylumis.mediaprayer.ui.common.GlassPopup
import com.henrylumis.mediaprayer.util.Prefs
import kotlinx.coroutines.launch

/**
 * RVH Music presents every music experience inside one persistent visual shell.
 * Library, playback, lyrics, queue and settings are contextual states of the
 * same environment rather than separate visual identities. Playback remains
 * owned by PlaybackService/DualPlayerBridge.
 */
@UnstableApi
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private var mediaController: MediaController? = null
    // ACTION_VIEW may arrive before the MediaController finishes connecting.
    // Hold the granted URI until the service controller is ready.
    private var pendingExternalAudioUri: Uri? = null
    private var lastBackPressAt = 0L
    private var controllerListener: Player.Listener? = null
    // Prevent rapid repeated taps from enqueueing duplicate Fragment transactions.
    private var pendingDestinationTag: String? = null
    private var collapsedArtworkMediaId: String? = null
    private var lastAudioPermissionGranted: Boolean? = null
    private var lastVideoPermissionGranted: Boolean? = null
    private val collapsedProgressHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val collapsedProgressRunnable = object : Runnable {
        override fun run() {
            if (isFinishing || isDestroyed) return
            updateCollapsedNowPlaying()
            collapsedProgressHandler.postDelayed(this, 500L)
        }
    }
    private var collapsedTouchDownY = 0f
    private var collapsedTouchDownAt = 0L

    private val backCallback = object : androidx.activity.OnBackPressedCallback(true) {
        override fun handleOnBackPressed() {
            val current = supportFragmentManager.findFragmentById(R.id.main_fragment_container)
            if (current is PlaylistsFragment && current.handleShellBack()) return
            if (supportFragmentManager.backStackEntryCount > 0) {
                supportFragmentManager.popBackStack()
                return
            }
            val now = android.os.SystemClock.elapsedRealtime()
            if (now - lastBackPressAt < 1800L) {
                isEnabled = false
                onBackPressedDispatcher.onBackPressed()
            } else {
                lastBackPressAt = now
                Toast.makeText(this@MainActivity, "Press Back again to exit", Toast.LENGTH_SHORT).show()
            }
        }
    }

    val player: Player? get() = mediaController
    val exoPlayerForVisualizer get() = PlaybackService.instance?.exoPlayer
    val equalizer get() = PlaybackService.instance?.equalizer
    val pendingTrack: MediaItem? get() = PlaybackService.instance?.pendingCrossfadeTarget

    fun seekTo(positionMs: Long) {
        val service = PlaybackService.instance
        if (service != null) service.seekToPosition(positionMs) else mediaController?.seekTo(positionMs)
    }


    private val requestPermissions = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        refreshMediaPermissionState()
    }

    private val pickBackgroundPhoto = registerForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        if (uri != null) {
            try {
                contentResolver.takePersistableUriPermission(
                    uri,
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: SecurityException) {}
            Prefs.setBackgroundUri(this, uri)
            applyBackground()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.collapsedPlayer.collapsedVideoSurface.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setOval(0, 0, view.width, view.height)
            }
        }
        binding.collapsedPlayer.collapsedVideoSurface.clipToOutline = true
        onBackPressedDispatcher.addCallback(this, backCallback)

        binding.btnHeaderMore.setOnClickListener { showMoreMenu() }
        binding.collapsedPlayer.collapsedPlayerRoot.setOnClickListener {
            if ((pendingTrack ?: mediaController?.currentMediaItem) != null) openNowPlaying()
        }
        binding.collapsedPlayer.collapsedPlayerRoot.setOnTouchListener { target, event ->
            val root = binding.collapsedPlayer.collapsedPlayerRoot
            val density = resources.displayMetrics.density
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    collapsedTouchDownY = event.rawY
                    collapsedTouchDownAt = android.os.SystemClock.elapsedRealtime()
                    root.animate().cancel()
                    true
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    val upwardDrag = (collapsedTouchDownY - event.rawY).coerceAtLeast(0f)
                    // A restrained parallax follows the finger without making the dock feel loose.
                    root.translationY = -upwardDrag.coerceAtMost(72f * density) * 0.22f
                    root.scaleX = 1f + (upwardDrag / (900f * density)).coerceAtMost(0.018f)
                    root.scaleY = root.scaleX
                    true
                }
                android.view.MotionEvent.ACTION_UP -> {
                    val dy = collapsedTouchDownY - event.rawY
                    val elapsed = (android.os.SystemClock.elapsedRealtime() - collapsedTouchDownAt).coerceAtLeast(1L)
                    val threshold = 56f * density
                    val velocity = dy / elapsed.toFloat() * 1000f
                    val swipeUp = dy > threshold || (dy > 20f * density && velocity > 720f)
                    if (swipeUp && (pendingTrack ?: mediaController?.currentMediaItem) != null) {
                        root.animate().translationY(-72f * density).scaleX(0.985f).scaleY(0.985f)
                            .alpha(0.82f).setDuration(145L).withEndAction {
                                root.translationY = 0f
                                root.scaleX = 1f
                                root.scaleY = 1f
                                root.alpha = 1f
                                openNowPlaying()
                            }.start()
                    } else {
                        val wasTap = kotlin.math.abs(dy) < 12f * density
                        root.animate().translationY(0f).scaleX(1f).scaleY(1f).alpha(1f)
                            .setDuration(180L).withEndAction {
                                if (wasTap) root.performClick()
                            }.start()
                    }
                    true
                }
                android.view.MotionEvent.ACTION_CANCEL -> {
                    root.animate().translationY(0f).scaleX(1f).scaleY(1f).alpha(1f).setDuration(160L).start()
                    true
                }
                else -> true
            }
        }
        binding.collapsedPlayer.collapsedPlayPause.setOnClickListener { togglePlayPause() }
        binding.collapsedPlayer.collapsedRepeat.setOnClickListener { cycleRepeatMode() }

        supportFragmentManager.addOnBackStackChangedListener {
            // FragmentManager applies shell navigation asynchronously. Release the
            // tap guard only after that transaction/back-stack change has landed.
            pendingDestinationTag = null
            updateShellForDestination()
        }
        binding.mainFragmentContainer.setOnSwipeDismissListener {
            supportFragmentManager.popBackStack()
        }
        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .replace(R.id.main_fragment_container, LibraryFragment(), "library")
                .commit()
        }

        applyBackground()
        queueIncomingAudioIntent(intent)
        requestNeededPermissions()
        connectToPlaybackService()
        updateShellForDestination()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        queueIncomingAudioIntent(intent)
        playPendingExternalAudioIfReady()
    }

    override fun onStart() {
        super.onStart()
        collapsedProgressHandler.removeCallbacks(collapsedProgressRunnable)
        collapsedProgressHandler.post(collapsedProgressRunnable)
    }

    override fun onStop() {
        collapsedProgressHandler.removeCallbacks(collapsedProgressRunnable)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        // Runtime permissions can be revoked or restored while the app is in
        // Settings. Reconcile only when the access state actually changes.
        refreshMediaPermissionState()
    }

    private fun hasAudioPermission(): Boolean = MusicScanner.hasAudioPermission(this)

    private fun refreshMediaPermissionState() {
        val granted = hasAudioPermission()
        val previous = lastAudioPermissionGranted
        lastAudioPermissionGranted = granted
        val videoGranted = MusicScanner.hasVideoPermission(this)
        val previousVideo = lastVideoPermissionGranted
        lastVideoPermissionGranted = videoGranted
        val library = supportFragmentManager.findFragmentByTag("library") as? LibraryFragment
        if (granted) {
            if (previous != true || previousVideo != videoGranted) library?.loadLibrary()
            PlaybackService.instance?.refreshMediaLibraryAfterPermissionChange()
        } else {
            library?.showPermissionRequired()
        }
    }

    private fun focusLibrarySearch() {
        val library = supportFragmentManager.findFragmentByTag("library") as? LibraryFragment
        if (library != null) {
            while (supportFragmentManager.backStackEntryCount > 0) {
                supportFragmentManager.popBackStackImmediate()
            }
            binding.mainFragmentContainer.post {
                (supportFragmentManager.findFragmentByTag("library") as? LibraryFragment)?.focusSearch()
            }
        }
    }

    private fun showMoreMenu() {
        // The overflow control is intentionally contextual now. It belongs to
        // Library, where its actions operate on the library as a whole.
        // Other destinations already have their own local actions and should
        // not be covered by a global navigation popup.
        val current = supportFragmentManager.findFragmentById(R.id.main_fragment_container)
        if (current !is LibraryFragment) return

        val items = listOf("Play all", "Shuffle all", "Queue", "Playlists", "Settings")
            .map { GlassPopup.Item(it, false) }

        GlassPopup.show(this, binding.btnHeaderMore, items) { index ->
            when (index) {
                0 -> playAllFromShell()
                1 -> shuffleAllFromShell()
                2 -> openQueue()
                3 -> openPlaylists()
                4 -> openSignal()
            }
        }
    }
    private fun playAllFromShell() {
        lifecycleScope.launch {
            try {
                val songs = MusicScanner.scan(this@MainActivity)
                val ordered = SongSorter.sort(this@MainActivity, songs, SongSorter.SortMode.TITLE_ASC)
                if (ordered.isNotEmpty()) playQueue(ordered, 0)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                android.widget.Toast.makeText(this@MainActivity, "Couldn't read the music library.", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun shuffleAllFromShell() {
        lifecycleScope.launch {
            try {
                val songs = MusicScanner.scan(this@MainActivity).shuffled()
                if (songs.isNotEmpty()) playQueue(songs, 0)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                android.widget.Toast.makeText(this@MainActivity, "Couldn't read the music library.", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun openFragment(fragment: androidx.fragment.app.Fragment, tag: String) {
        val manager = supportFragmentManager
        if (manager.isStateSaved) return
        if (pendingDestinationTag != null) return

        val current = manager.findFragmentById(R.id.main_fragment_container)
        if (current?.tag == tag) return

        // Reuse an existing shell destination rather than creating a second
        // instance. Popping to its named entry restores the exact previous
        // navigation context and its retained Fragment state.
        val existing = manager.findFragmentByTag(tag)
        if (existing != null) {
            pendingDestinationTag = tag
            manager.popBackStack(tag, 0)
            return
        }

        pendingDestinationTag = tag
        manager.beginTransaction()
            .setReorderingAllowed(true)
            .setCustomAnimations(
                R.animator.screen_enter_anim, R.animator.screen_exit_anim,
                R.animator.screen_pop_enter_anim, R.animator.screen_pop_exit_anim
            )
            .replace(R.id.main_fragment_container, fragment, tag)
            .addToBackStack(tag)
            .commit()
    }

    fun openQueue() = openFragment(QueueFragment(), "queue")
    fun openLibraryFromQueue() {
        // This action means "browse the library", not merely "go back one
        // screen". Queue may have been opened from Now Playing or another
        // destination, so unwind the complete shell stack to the Library root.
        supportFragmentManager.popBackStack(
            null,
            androidx.fragment.app.FragmentManager.POP_BACK_STACK_INCLUSIVE
        )
    }
    fun openPlaylists() = openFragment(PlaylistsFragment(), "playlists")
    fun openSignal() = openFragment(SignalFragment(), "signal")
    fun openVerses() = openFragment(VersesFragment(), "verses")
    fun openNowPlaying() {
        val manager = supportFragmentManager
        if (manager.isStateSaved || pendingDestinationTag != null) return
        val current = manager.findFragmentById(R.id.main_fragment_container)
        if (current is AltarFragment) return

        // The mini-player can be tapped from a screen opened above Now Playing.
        // Reuse the existing Now Playing entry instead of stacking a second
        // AltarFragment, which would duplicate listeners and rendering surfaces.
        if (manager.findFragmentByTag("altar") != null) {
            pendingDestinationTag = "altar"
            manager.popBackStack("altar", 0)
            return
        }

        // First visit: add one Now Playing layer over the current destination.
        // Back therefore returns to the exact screen from which it was opened.
        pendingDestinationTag = "altar"
        manager.beginTransaction()
            .setReorderingAllowed(true)
            .setCustomAnimations(
                R.animator.screen_enter_anim, R.animator.screen_exit_anim,
                R.animator.screen_pop_enter_anim, R.animator.screen_pop_exit_anim
            )
            .add(R.id.main_fragment_container, AltarFragment(), "altar")
            .addToBackStack("altar")
            .commit()
    }



    /** Collapse the full Now Playing surface back into the persistent compact player dock. */
    fun collapseNowPlaying() {
        val manager = supportFragmentManager
        if (manager.isStateSaved) return
        val current = manager.findFragmentById(R.id.main_fragment_container)
        if (current is AltarFragment && manager.backStackEntryCount > 0) {
            manager.popBackStack("altar", androidx.fragment.app.FragmentManager.POP_BACK_STACK_INCLUSIVE)
        }
    }

    /** Contextual title override used by nested content inside a single shell destination. */
    fun setShellTitle(title: String) {
        binding.headerTitle.text = title
    }

    private fun updateShellForDestination() {
        val current = supportFragmentManager.findFragmentById(R.id.main_fragment_container)
        val isPrimarySurface = current is LibraryFragment
        // Fixed-width side slots keep every contextual title centred in the
        // full shell, regardless of which optional header actions are visible.
        binding.headerAvatar.visibility = if (isPrimarySurface) View.VISIBLE else View.GONE
        // The overflow menu is a Library-level action surface only. Queue,
        // Lyrics, Playlists and Settings use their own contextual controls,
        // so a global popup would obscure content and duplicate navigation.
        binding.btnHeaderMore.visibility = if (current is LibraryFragment) View.VISIBLE else View.GONE
        binding.headerTitle.visibility = View.VISIBLE
        binding.headerTitle.text = when (current) {
            is LibraryFragment -> "RVH MUSIC"
            is AltarFragment -> "NOW PLAYING"
            is QueueFragment -> "QUEUE"
            is PlaylistsFragment -> "PLAYLISTS"
            is VersesFragment -> "LYRICS"
            is SignalFragment -> "SETTINGS"
            else -> "RVH MUSIC"
        }
        binding.collapsedPlayer.collapsedPlayerRoot.visibility = if (current is AltarFragment) View.GONE else View.VISIBLE
        // The Library scrolls beneath the floating mini-player; other screens
        // retain their original reserved dock space to avoid covering content.
        val containerParams = binding.mainFragmentContainer.layoutParams as android.widget.LinearLayout.LayoutParams
        val isLibrary = current is LibraryFragment
        val density = resources.displayMetrics.density
        val dockSpace = if (isLibrary) 0 else (74 * density).toInt()
        // Let Library content extend behind the shell header. The header's higher
        // elevation keeps its controls interactive and visually above scrolling rows.
        val headerOverlap = if (isLibrary) -(70 * density).toInt() else 0
        if (containerParams.bottomMargin != dockSpace || containerParams.topMargin != headerOverlap) {
            containerParams.bottomMargin = dockSpace
            containerParams.topMargin = headerOverlap
            binding.mainFragmentContainer.layoutParams = containerParams
        }
        binding.mainFragmentContainer.setSwipeDismissEnabled(current != null && current !is LibraryFragment && current !is AltarFragment)
        updateCollapsedNowPlaying()
    }

    private fun updateCollapsedNowPlaying() {
        val item = pendingTrack ?: mediaController?.currentMediaItem
        if (item == null) {
            binding.collapsedPlayer.collapsedTitle.text = "Nothing playing"
            binding.collapsedPlayer.collapsedArtist.text = "Choose a track"
            collapsedArtworkMediaId = null
            binding.collapsedPlayer.collapsedArtwork.setImageResource(R.mipmap.ic_launcher)
            binding.collapsedPlayer.collapsedVideoSurface.visibility = View.GONE
            if (supportFragmentManager.findFragmentById(R.id.main_fragment_container) !is AltarFragment) {
                PlaybackService.instance?.setVideoTextureView(null)
            }
            binding.collapsedPlayer.collapsedPlayPause.setImageResource(android.R.drawable.ic_media_play)
            binding.collapsedPlayer.collapsedProgress.progress = 0
            binding.collapsedPlayer.collapsedProgress.max = 1
            binding.collapsedPlayer.collapsedPlayPause.contentDescription = "Play music"
            updateCollapsedRepeatControl()
            return
        }

        binding.collapsedPlayer.collapsedTitle.text = item.mediaMetadata.title?.toString().orEmpty().ifBlank { "Unknown title" }
        binding.collapsedPlayer.collapsedArtist.text = item.mediaMetadata.artist?.toString().orEmpty().ifBlank { "Unknown artist" }
        binding.collapsedPlayer.collapsedPlayPause.setImageResource(if (mediaController?.isPlaying == true) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play)
        binding.collapsedPlayer.collapsedPlayPause.contentDescription = if (mediaController?.isPlaying == true) "Pause" else "Play"
        val duration = mediaController?.duration?.takeIf { it > 0L } ?: 1L
        binding.collapsedPlayer.collapsedProgress.max = duration.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        binding.collapsedPlayer.collapsedProgress.progress = (mediaController?.currentPosition ?: 0L).coerceIn(0L, duration).toInt()
        updateCollapsedRepeatControl()

        val currentDestination = supportFragmentManager.findFragmentById(R.id.main_fragment_container)
        val isVideo = item.mediaMetadata.extras?.getBoolean("is_video", false) == true
        if (currentDestination !is AltarFragment) {
            val miniVideo = binding.collapsedPlayer.collapsedVideoSurface
            miniVideo.visibility = if (isVideo && binding.collapsedPlayer.collapsedPlayerRoot.visibility == View.VISIBLE) View.VISIBLE else View.GONE
            if (miniVideo.visibility == View.VISIBLE) {
                miniVideo.bringToFront()
                PlaybackService.instance?.setVideoTextureView(miniVideo)
            } else {
                PlaybackService.instance?.setVideoTextureView(null)
            }
        } else {
            // AltarFragment owns the large circular surface while Now Playing is open.
            binding.collapsedPlayer.collapsedVideoSurface.visibility = View.GONE
        }

        // Do not clear the artwork during routine shell updates. Screen navigation,
        // playback-state callbacks and progress updates often refer to the same song.
        if (collapsedArtworkMediaId == item.mediaId) return
        collapsedArtworkMediaId = item.mediaId
        val artworkSong = item.toArtworkSong()
        if (artworkSong == null || artworkSong.isVideo) {
            if (!isVideo) binding.collapsedPlayer.collapsedArtwork.setImageResource(R.mipmap.ic_launcher)
            return
        }
        ArtworkLoader.peek(artworkSong)?.let {
            binding.collapsedPlayer.collapsedArtwork.setImageBitmap(it)
            return
        }
        ArtworkLoader.load(this, artworkSong) { bitmap ->
            val currentId = (pendingTrack ?: mediaController?.currentMediaItem)?.mediaId
            if (collapsedArtworkMediaId == item.mediaId && currentId == item.mediaId) {
                if (bitmap != null) binding.collapsedPlayer.collapsedArtwork.setImageBitmap(bitmap)
                else if (ArtworkLoader.peek(artworkSong) == null) binding.collapsedPlayer.collapsedArtwork.setImageResource(R.mipmap.ic_launcher)
            }
        }
    }

    private fun cycleRepeatMode() {
        val controller = mediaController ?: return
        controller.repeatMode = when (controller.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
        updateCollapsedRepeatControl()
    }

    private fun updateCollapsedRepeatControl() {
        val mode = mediaController?.repeatMode ?: Player.REPEAT_MODE_OFF
        val button = binding.collapsedPlayer.collapsedRepeat
        button.setImageResource(
            if (mode == Player.REPEAT_MODE_ONE) R.drawable.ic_repeat_one else R.drawable.ic_repeat
        )
        val active = mode != Player.REPEAT_MODE_OFF
        button.setColorFilter(
            if (active) android.graphics.Color.rgb(69, 201, 232)
            else android.graphics.Color.rgb(165, 178, 188)
        )
        button.contentDescription = when (mode) {
            Player.REPEAT_MODE_ALL -> "Repeat all"
            Player.REPEAT_MODE_ONE -> "Repeat one"
            else -> "Repeat off"
        }
        button.alpha = if (active) 1f else 0.72f
    }

    fun pickBackground() {
        pickBackgroundPhoto.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    }

    fun clearBackground() {
        Prefs.setBackgroundUri(this, null)
        applyBackground()
    }

    fun setBackgroundOpacity(percent: Int) {
        Prefs.setBackgroundOpacity(this, percent)
        binding.bgPhoto.alpha = percent / 100f
    }

    fun applyBackground() {
        val uri = Prefs.getBackgroundUri(this)
        val opacity = Prefs.getBackgroundOpacity(this) / 100f
        if (uri != null) {
            try {
                binding.bgPhoto.setImageURI(uri)
                binding.bgPhoto.alpha = opacity
                binding.bgPhoto.visibility = View.VISIBLE
            } catch (_: Exception) {
                Prefs.setBackgroundUri(this, null)
                binding.bgPhoto.setImageResource(R.drawable.bg_supercar_default)
                binding.bgPhoto.alpha = opacity
                binding.bgPhoto.visibility = View.VISIBLE
            }
        } else {
            binding.bgPhoto.setImageResource(R.drawable.bg_supercar_default)
            binding.bgPhoto.alpha = opacity
            binding.bgPhoto.visibility = View.VISIBLE
        }
    }

    private fun requestNeededPermissions() {
        val perms = mutableListOf<String>()
        val audioPermission = if (Build.VERSION.SDK_INT >= 33) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        if (checkSelfPermission(audioPermission) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            getSharedPreferences("rvh_permission_state", MODE_PRIVATE).edit()
                .putBoolean("audio_permission_requested", true).apply()
            perms.add(audioPermission)
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.READ_MEDIA_VIDEO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            perms.add(Manifest.permission.READ_MEDIA_VIDEO)
        }
        if (Build.VERSION.SDK_INT >= 34 &&
            checkSelfPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            perms.add(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (perms.isNotEmpty()) requestPermissions.launch(perms.toTypedArray())
    }

    /** Called from the Library's inline empty-state action. If Android has
     * stopped showing the runtime prompt, take the user directly to app settings. */
    fun requestMusicPermission() {
        val permission = if (Build.VERSION.SDK_INT >= 33) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        if (checkSelfPermission(permission) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            refreshMediaPermissionState()
            return
        }
        val state = getSharedPreferences("rvh_permission_state", MODE_PRIVATE)
        val requestedBefore = state.getBoolean("audio_permission_requested", false)
        val shouldExplain = shouldShowRequestPermissionRationale(permission)
        if (!requestedBefore || shouldExplain) {
            state.edit().putBoolean("audio_permission_requested", true).apply()
            requestPermissions.launch(arrayOf(permission))
        } else {
            try {
                startActivity(android.content.Intent(
                    android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:$packageName")
                ))
            } catch (_: Exception) {
                Toast.makeText(this, "Open Android Settings and allow music access for RVH Music.", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun queueIncomingAudioIntent(incoming: Intent?) {
        if (incoming?.action != Intent.ACTION_VIEW) return
        val uri = incoming.data ?: return
        val scheme = uri.scheme?.lowercase()
        if (scheme != "content" && scheme != "file") return
        pendingExternalAudioUri = uri
    }

    private fun playPendingExternalAudioIfReady() {
        val uri = pendingExternalAudioUri ?: return
        val controller = mediaController ?: return

        val displayName = try {
            contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        } catch (_: Exception) {
            null
        }
        val fallbackName = uri.lastPathSegment
            ?.substringAfterLast('/')
            ?.substringBeforeLast('.', missingDelimiterValue = uri.lastPathSegment ?: "Audio")
            ?.takeIf { it.isNotBlank() }
            ?: "External audio"
        val rawTitle = displayName?.takeIf { it.isNotBlank() } ?: fallbackName
        val title = rawTitle.substringBeforeLast('.', missingDelimiterValue = rawTitle)
            .ifBlank { "External audio" }

        try {
            val item = MediaItem.Builder()
                .setUri(uri)
                .setMediaId("external:$uri")
                .setMediaMetadata(
                    androidx.media3.common.MediaMetadata.Builder()
                        .setTitle(title)
                        .setArtist("Unknown Artist")
                        .build()
                )
                .build()
            pendingExternalAudioUri = null
            controller.setMediaItem(item)
            controller.prepare()
            controller.play()
            Toast.makeText(this, "Opening $title", Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {
            Toast.makeText(this, "RVH Music couldn't open this audio file.", Toast.LENGTH_LONG).show()
        }
    }

    private fun connectToPlaybackService() {
        val sessionToken = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        val controllerFuture = MediaController.Builder(this, sessionToken).buildAsync()
        controllerFuture.addListener({
            try {
                mediaController = controllerFuture.get()
                controllerListener = object : Player.Listener {
                    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                        updateCollapsedNowPlaying()
                        refreshLibraryPlaybackIndicator()
                        refreshQueueSurface()
                    }
                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        updateCollapsedNowPlaying()
                        refreshLibraryPlaybackIndicator()
                        refreshQueueSurface()
                    }
                    override fun onPlaybackStateChanged(playbackState: Int) {
                        updateCollapsedNowPlaying()
                        refreshLibraryPlaybackIndicator()
                        refreshQueueSurface()
                    }
                }
                mediaController?.addListener(controllerListener!!)
                updateCollapsedNowPlaying()
                refreshQueueSurface()
                playPendingExternalAudioIfReady()
            } catch (_: Exception) {}
        }, MoreExecutors.directExecutor())
    }


    private fun refreshLibraryPlaybackIndicator() {
        (supportFragmentManager.findFragmentByTag("library") as? LibraryFragment)
            ?.refreshPlaybackIndicator()
    }

    private fun refreshQueueSurface() {
        (supportFragmentManager.findFragmentByTag("queue") as? QueueFragment)
            ?.refreshQueueState()
    }

    fun playQueue(songs: List<Song>, startIndex: Int) {
        if (!hasAudioPermission()) {
            Toast.makeText(this, "Allow music access before starting a new library queue.", Toast.LENGTH_SHORT).show()
            refreshMediaPermissionState()
            return
        }
        val controller = mediaController ?: return
        controller.setMediaItems(songs.map { it.toMediaItem() }, startIndex, 0L)
        controller.prepare()
        controller.play()
    }

    fun togglePlayPause() {
        val controller = mediaController ?: return
        if (controller.mediaItemCount == 0) {
            lifecycleScope.launch {
                try {
                    val songs = MusicScanner.scan(this@MainActivity)
                    if (songs.isNotEmpty()) playQueue(songs, 0)
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    android.widget.Toast.makeText(this@MainActivity, "Couldn't read the music library.", android.widget.Toast.LENGTH_SHORT).show()
                }
            }
            return
        }
        if (controller.isPlaying) controller.pause() else controller.play()
    }

    fun skipNext() {
        PlaybackService.instance?.skipNextDirect() ?: mediaController?.seekToNextMediaItem()
    }

    fun skipPrevious() {
        val controller = mediaController ?: return
        if (pendingTrack != null) {
            controller.seekToPreviousMediaItem()
            return
        }
        if (controller.currentPosition > 4_000L) controller.seekTo(0L) else controller.seekToPreviousMediaItem()
    }

    fun getQueue(): List<MediaItem> = mediaController?.let { controller ->
        (0 until controller.mediaItemCount).map { controller.getMediaItemAt(it) }
    } ?: emptyList()

    fun currentQueueIndex(): Int = mediaController?.currentMediaItemIndex ?: -1
    fun moveQueueItem(from: Int, to: Int) {
        PlaybackService.instance?.moveQueueItem(from, to) ?: mediaController?.moveMediaItem(from, to)
    }
    fun removeQueueItem(index: Int) {
        PlaybackService.instance?.removeQueueItem(index) ?: mediaController?.removeMediaItem(index)
    }
    fun clearQueue() {
        PlaybackService.instance?.clearQueue() ?: mediaController?.clearMediaItems()
    }

    fun playQueueIndex(index: Int) {
        val item = mediaController?.getMediaItemAt(index) ?: return
        playQueueMediaId(item.mediaId)
    }

    fun playQueueMediaId(mediaId: String) {
        PlaybackService.instance?.playMediaId(mediaId) ?: mediaController?.let { controller ->
            val index = (0 until controller.mediaItemCount).firstOrNull {
                controller.getMediaItemAt(it).mediaId == mediaId
            } ?: return
            controller.seekTo(index, 0L)
            controller.play()
        }
    }

    fun startSleepTimer(durationMs: Long): Boolean {
        val timer = PlaybackService.instance?.sleepTimer ?: return false
        return try { timer.start(durationMs); true } catch (_: Exception) { false }
    }
    fun cancelSleepTimer(): Boolean {
        val timer = PlaybackService.instance?.sleepTimer ?: return false
        return try { timer.cancel(); true } catch (_: Exception) { false }
    }

    override fun onDestroy() {
        controllerListener?.let { mediaController?.removeListener(it) }
        mediaController?.release()
        mediaController = null
        super.onDestroy()
    }
}
