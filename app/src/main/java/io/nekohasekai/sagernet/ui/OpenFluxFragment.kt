package io.nekohasekai.sagernet.ui

import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import java.io.File
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnAttach
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProfileManager
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.fmt.openflux.OpenFlux
import io.nekohasekai.sagernet.ktx.readableMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class OpenFluxFragment : ToolbarFragment(R.layout.layout_openflux) {

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        toolbar.setTitle(R.string.openflux_name)
        val appBar = view.findViewById<View>(R.id.appbar)
        val barHeight = appBar.layoutParams.height
        ViewCompat.setOnApplyWindowInsetsListener(view) { _, insets ->
            val top = if (Build.VERSION.SDK_INT >= 35) {
                insets.getInsets(WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.displayCutout()).top
            } else {
                0
            }
            appBar.updatePadding(top = top)
            if (appBar.layoutParams.height != barHeight + top) {
                appBar.updateLayoutParams { height = barHeight + top }
            }
            view.updatePadding(bottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom)
            insets
        }
        view.doOnAttach { ViewCompat.requestApplyInsets(it) }
        val importButton = view.findViewById<MaterialButton>(R.id.openflux_import)
        importButton.setOnClickListener { showImportDialog() }
        val documentStatus = view.findViewById<TextView>(R.id.openflux_document_status)
        val configDir = File(requireContext().cacheDir, "tmpcfg")
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    val profileId = DataStore.currentProfile
                    val documentOpen = DataStore.serviceState.connected && withContext(Dispatchers.IO) {
                        configDir.listFiles()?.any {
                            it.name.startsWith("openflux-$profileId-") && it.name.endsWith(".json.document")
                        } == true
                    }
                    documentStatus.visibility = if (documentOpen) View.VISIBLE else View.GONE
                    delay(500)
                }
            }
        }
        if (!OpenFlux.executable().canExecute()) {
            importButton.isEnabled = false
            view.findViewById<View>(R.id.openflux_unavailable).visibility = View.VISIBLE
        }
    }

    override fun onResume() {
        super.onResume()
        loadProfiles()
    }

    private fun loadProfiles() {
        val list = requireView().findViewById<LinearLayout>(R.id.openflux_profiles)
        viewLifecycleOwner.lifecycleScope.launch {
            val profiles = withContext(Dispatchers.IO) {
                SagerDatabase.proxyDao.getAll().filter { it.socksBean?.isOpenFlux == true }
            }
            list.removeAllViews()
            for (profile in profiles) {
                list.addView(MaterialButton(requireContext(), null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                    text = getString(R.string.openflux_connect_profile, profile.displayName())
                    isEnabled = OpenFlux.executable().canExecute()
                    setOnClickListener { (requireActivity() as MainActivity).connectOpenFlux(profile.id) }
                })
            }
        }
    }

    private fun showImportDialog() {
        val context = requireContext()
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val copied = clipboard.primaryClip?.getItemAt(0)?.text?.toString()?.trim()
        val field = EditText(context).apply {
            hint = OpenFlux.SCHEME
            setSingleLine(true)
            if (copied?.startsWith(OpenFlux.SCHEME) == true) setText(copied)
        }
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.openflux_import)
            .setView(field)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val input = field.text.toString()
                viewLifecycleOwner.lifecycleScope.launch {
                    try {
                        withContext(Dispatchers.IO) {
                            val profile = OpenFlux.parse(input)
                            ProfileManager.createProfile(DataStore.selectedGroupForImport(), profile)
                        }
                        loadProfiles()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        MaterialAlertDialogBuilder(requireContext())
                            .setMessage(error.readableMessage)
                            .setPositiveButton(android.R.string.ok, null)
                            .show()
                    }
                }
            }.show()
    }
}
