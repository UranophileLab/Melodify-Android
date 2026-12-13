package dev.melodify.uranophilelab.activities

import android.annotation.SuppressLint
import android.os.Bundle
import android.util.Log
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.snackbar.Snackbar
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
            try {
                val sharedPreferenceManager = SharedPreferenceManager.getInstance(this)
                val exportJson = LibraryBackupHelper.exportToJson(sharedPreferenceManager)
                contentResolver.openOutputStream(uri)?.use { outputStream ->
                    outputStream.write(exportJson.toByteArray())
                }
                Snackbar.make(binding!!.getRoot(), "Library exported successfully", Snackbar.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Log.e("SavedLibrariesActivity", "Export failed", e)
                Snackbar.make(binding!!.getRoot(), "Export failed: ${e.message}", Snackbar.LENGTH_SHORT).show()
            }
        }
    }

    private val importLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            try {
                contentResolver.openInputStream(uri)?.use { inputStream ->
                    val importJson = inputStream.bufferedReader().use { it.readText() }
                    val sharedPreferenceManager = SharedPreferenceManager.getInstance(this)
                    LibraryBackupHelper.importFromJson(importJson, sharedPreferenceManager)
                    showData(sharedPreferenceManager)
                    Snackbar.make(binding!!.getRoot(), "Library imported successfully", Snackbar.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                Log.e("SavedLibrariesActivity", "Import failed", e)
                Snackbar.make(binding!!.getRoot(), "Import failed: ${e.message}", Snackbar.LENGTH_SHORT).show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySavedLibrariesBinding.inflate(layoutInflater)
        setContentView(binding!!.getRoot())
        MiniPlayerHelper.initMiniPlayer(this)

        binding!!.recyclerView.setLayoutManager(LinearLayoutManager(this))
        binding!!.recyclerView.attachSnapHelper()
        OverScrollDecoratorHelper.setUpOverScroll(
            binding!!.recyclerView,
            OverScrollDecoratorHelper.ORIENTATION_VERTICAL
        )

        binding!!.addNewLibrary.setOnClickListener(View.OnClickListener {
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
                Snackbar.make(
                    binding!!.getRoot(),
                    "Library added successfully",
                    Snackbar.LENGTH_SHORT
                ).show()


                bottomSheetDialog.dismiss()
                showData(sharedPreferenceManager)
            })
            bottomSheetDialog.show()
        })

        binding?.importLibrary?.setOnClickListener {
            importLauncher.launch(arrayOf("*/*"))
        }

        binding?.exportLibrary?.setOnClickListener {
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
        sharedPreferenceManager.syncLikedSongsLibrary()
        val libs = sharedPreferenceManager.savedLibrariesData
        savedLibraries = libs
        val hasItems = libs?.lists?.any { it != null } == true
        binding!!.emptyListTv.visibility = if (!hasItems) View.VISIBLE else View.GONE
        if (libs != null) binding!!.recyclerView.setAdapter(
            SavedLibrariesAdapter(
                libs.lists ?: mutableListOf()
            )
        )
    }

    override fun onResume() {
        super.onResume()
        showData()
        MiniPlayerHelper.onActivityResume(this)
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
