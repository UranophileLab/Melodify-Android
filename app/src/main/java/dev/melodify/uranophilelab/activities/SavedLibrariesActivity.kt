package dev.melodify.uranophilelab.activities

import android.annotation.SuppressLint
import android.os.Bundle
import android.util.Log
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import dev.melodify.uranophilelab.R
import dev.melodify.uranophilelab.adapters.SavedLibrariesAdapter
import dev.melodify.uranophilelab.databinding.ActivitySavedLibrariesBinding
import dev.melodify.uranophilelab.databinding.AddNewLibraryBottomSheetBinding
import dev.melodify.uranophilelab.records.sharedpref.SavedLibraries
import dev.melodify.uranophilelab.records.sharedpref.SavedLibraries.Library
import dev.melodify.uranophilelab.utils.LibraryBackupHelper
import dev.melodify.uranophilelab.utils.SharedPreferenceManager
import me.everything.android.ui.overscroll.OverScrollDecoratorHelper
import dev.melodify.uranophilelab.utils.MiniPlayerHelper
import dev.melodify.uranophilelab.utils.attachSnapHelper
import java.text.SimpleDateFormat
import java.util.Date

class SavedLibrariesActivity : AppCompatActivity() {
    var binding: ActivitySavedLibrariesBinding? = null
    var savedLibraries: SavedLibraries? = null

    private val exportLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            lifecycleScope.launch(Dispatchers.IO) {
                val result = runCatching {
                    val sharedPreferenceManager = SharedPreferenceManager.getInstance(this@SavedLibrariesActivity)
                    val exportJson = LibraryBackupHelper.exportToJson(sharedPreferenceManager)
                    val stream = contentResolver.openOutputStream(uri)
                        ?: throw IllegalStateException("Unable to open output stream")
                    stream.use { outputStream ->
                        outputStream.write(exportJson.toByteArray())
                    }
                }
                withContext(Dispatchers.Main) {
                    val root = binding?.getRoot() ?: return@withContext
                    if (isFinishing || isDestroyed) return@withContext
                    result.onSuccess {
                        Snackbar.make(root, "Library exported successfully", Snackbar.LENGTH_SHORT).show()
                    }.onFailure { e ->
                        Log.e("SavedLibrariesActivity", "Export failed", e)
                        Snackbar.make(root, "Export failed: ${e.message}", Snackbar.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    private val importLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            lifecycleScope.launch(Dispatchers.IO) {
                val sharedPreferenceManager = SharedPreferenceManager.getInstance(this@SavedLibrariesActivity)
                val result = runCatching {
                    val stream = contentResolver.openInputStream(uri)
                        ?: throw IllegalStateException("Unable to open input stream")
                    stream.use { inputStream ->
                        val importJson = inputStream.bufferedReader().use { it.readText() }
                        LibraryBackupHelper.importFromJson(importJson, sharedPreferenceManager)
                    }
                }
                withContext(Dispatchers.Main) {
                    val root = binding?.getRoot() ?: return@withContext
                    if (isFinishing || isDestroyed) return@withContext
                    result.onSuccess {
                        showData(sharedPreferenceManager)
                        Snackbar.make(root, "Library imported successfully", Snackbar.LENGTH_SHORT).show()
                    }.onFailure { e ->
                        Log.e("SavedLibrariesActivity", "Import failed", e)
                        Snackbar.make(root, "Import failed: ${e.message}", Snackbar.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val b = ActivitySavedLibrariesBinding.inflate(layoutInflater)
        binding = b
        setContentView(b.getRoot())
        MiniPlayerHelper.initMiniPlayer(this)
        MiniPlayerHelper.attachBackdropView(this, b.recyclerView)
        b.recyclerView.postDelayed({
            if (!isFinishing && !isDestroyed) MiniPlayerHelper.refreshBackdrop(this)
        }, 350L)

        b.recyclerView.setLayoutManager(LinearLayoutManager(this))
        b.recyclerView.attachSnapHelper()
        OverScrollDecoratorHelper.setUpOverScroll(
            b.recyclerView,
            OverScrollDecoratorHelper.ORIENTATION_VERTICAL
        )

        b.addNewLibrary.setOnClickListener(View.OnClickListener {
            val addNewLibraryBottomSheetBinding =
                AddNewLibraryBottomSheetBinding.inflate(layoutInflater)
            val bottomSheetDialog = BottomSheetDialog(this, R.style.MyBottomSheetDialogTheme)
            bottomSheetDialog.setContentView(addNewLibraryBottomSheetBinding.getRoot())
            addNewLibraryBottomSheetBinding.cancel.setOnClickListener {
                bottomSheetDialog.dismiss()
            }
            addNewLibraryBottomSheetBinding.create.setOnClickListener(View.OnClickListener {
                val name = addNewLibraryBottomSheetBinding.edittext.getText().toString()
                if (name.isEmpty()) {
                    addNewLibraryBottomSheetBinding.edittext.error = "Name cannot be empty"
                    return@OnClickListener
                }
                addNewLibraryBottomSheetBinding.edittext.error = null
                Log.i("SavedLibrariesActivity", "BottomSheetDialog_create: $name")

                val currentTime = System.currentTimeMillis().toString()

                val library = Library(
                    "#" + currentTime,
                    true,
                    false,
                    name,
                    "",
                    "Created on :- " + formatMillis(currentTime.toLong()),
                    ArrayList<Library.Songs?>()
                )

                val sharedPreferenceManager: SharedPreferenceManager =
                    SharedPreferenceManager.getInstance(this)
                sharedPreferenceManager.addLibraryToSavedLibraries(library)
                binding?.getRoot()?.let { root ->
                    Snackbar.make(
                        root,
                        "Library added successfully",
                        Snackbar.LENGTH_SHORT
                    ).show()
                }

                bottomSheetDialog.dismiss()
                showData(sharedPreferenceManager)
            })
            bottomSheetDialog.show()
        })

        b.importLibrary.setOnClickListener {
            importLauncher.launch(arrayOf("*/*"))
        }

        b.exportLibrary.setOnClickListener {
            exportLauncher.launch("saavn_library.json")
        }

        showData()
    }

    private fun formatMillis(millis: Long): String {
        val date = Date(millis)
        @SuppressLint("SimpleDateFormat") val simpleDateFormat =
            SimpleDateFormat("MM-dd-yyyy HH:mm a")
        return simpleDateFormat.format(date)
    }


    private fun showData(
        sharedPreferenceManager: SharedPreferenceManager = SharedPreferenceManager.getInstance(
            this
        )
    ) {
        val b = binding ?: return
        sharedPreferenceManager.syncLikedSongsLibrary()
        val libs = sharedPreferenceManager.savedLibrariesData
        savedLibraries = libs
        val hasItems = libs?.lists?.any { it != null } == true
        b.emptyListTv.visibility = if (!hasItems) View.VISIBLE else View.GONE
        if (libs != null) b.recyclerView.setAdapter(
            SavedLibrariesAdapter(
                libs.lists ?: mutableListOf()
            )
        )
    }

    override fun onResume() {
        super.onResume()
        showData()
        MiniPlayerHelper.onActivityResume(this)
        MiniPlayerHelper.refreshBackdrop(this)
    }

    override fun onPause() {
        super.onPause()
        MiniPlayerHelper.onActivityPause(this)
    }

    override fun onDestroy() {
        super.onDestroy()
        binding = null
    }

    fun backPress(view: View?) {
        finish()
    }
}
