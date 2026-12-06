package dev.melodify.uranophilelab.activities

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import dev.melodify.uranophilelab.adapters.ActivityDownloadManagerListAdapter
import dev.melodify.uranophilelab.databinding.ActivityDownloadManagerBinding
import dev.melodify.uranophilelab.utils.MiniPlayerHelper
import dev.melodify.uranophilelab.utils.TrackDownloader
import dev.melodify.uranophilelab.utils.attachSnapHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class DownloadManagerActivity : AppCompatActivity() {
    private lateinit var binding: ActivityDownloadManagerBinding

    private val audioPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                loadDownloadedTracks()
            } else {
                Toast.makeText(this, "Audio permission is required to list all downloaded tracks", Toast.LENGTH_SHORT).show()
                loadDownloadedTracks()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityDownloadManagerBinding.inflate(layoutInflater)
        setContentView(binding.getRoot())
        MiniPlayerHelper.initMiniPlayer(this)

        binding.recyclerView.layoutManager = LinearLayoutManager(this)
        binding.recyclerView.attachSnapHelper()

        ensurePermissionAndLoad()
    }

    private fun ensurePermissionAndLoad() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            loadDownloadedTracks()
        } else {
            val perm = Manifest.permission.READ_EXTERNAL_STORAGE
            if (ContextCompat.checkSelfPermission(this, perm) == PackageManager.PERMISSION_GRANTED) {
                loadDownloadedTracks()
            } else {
                audioPermissionLauncher.launch(perm)
            }
        }
    }

    private fun loadDownloadedTracks() {
        lifecycleScope.launch(Dispatchers.IO) {
            val tracks = TrackDownloader.getDownloadedTracks(this@DownloadManagerActivity)
                .filterNotNull()
                .toMutableList()
            withContext(Dispatchers.Main) {
                if (!isFinishing && !isDestroyed) {
                    binding.recyclerView.adapter = ActivityDownloadManagerListAdapter(tracks)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        MiniPlayerHelper.onActivityResume(this)
    }

    override fun onPause() {
        super.onPause()
        MiniPlayerHelper.onActivityPause(this)
    }

    fun backPress(view: View?) {
        finish()
    }
}
