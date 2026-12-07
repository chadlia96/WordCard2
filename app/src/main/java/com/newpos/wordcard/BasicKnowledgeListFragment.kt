package com.newpos.wordcard

import android.os.Bundle
import android.net.Uri
import android.util.Log
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.widget.ArrayAdapter
import android.widget.ListView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.os.bundleOf
import androidx.core.view.MenuHost
import androidx.core.view.MenuProvider
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import com.newpos.wordcard.databinding.DialogMarkdownGitBinding
import com.tencent.mmkv.MMKV
import java.io.File
import java.io.IOException
import java.io.PrintWriter
import java.io.StringWriter
import java.net.URI
import java.net.URISyntaxException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.json.JSONObject

class BasicKnowledgeListFragment : Fragment(R.layout.fragment_basic_knowledge_list) {

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val context = requireContext()
        val notes = BasicKnowledgeNotes(context)
        val list = view as ListView
        var files = loadNotes(list, notes)
        list.setOnItemClickListener { _, _, position, _ ->
            findNavController().navigate(
                R.id.nav_basic_knowledge_detail,
                bundleOf(BasicKnowledgeFragment.ARG_FILE_NAME to files[position].name)
            )
        }

        val menuHost = requireActivity() as MenuHost
        var syncJob: Job? = null
        fun sync(settings: GitSettings) {
            if (syncJob?.isActive == true) return
            syncJob = viewLifecycleOwner.lifecycleScope.launch {
                Toast.makeText(context, R.string.markdown_sync_running, Toast.LENGTH_SHORT).show()
                try {
                    val result = MarkdownGitSync.sync(
                        context.applicationContext, settings.url, settings.username, settings.token
                    )
                    Log.i(MARKDOWN_GIT_LOG_TAG, "Sync finished: downloaded=${result.downloaded}, uploaded=${result.uploaded}")
                    val message = getString(R.string.markdown_sync_finished, result.downloaded, result.uploaded)
                    Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    showSyncFailure(e, settings)
                } catch (e: LinkageError) {
                    showSyncFailure(e, settings)
                } finally {
                    if (list.isAttachedToWindow) files = loadNotes(list, notes)
                }
            }
            menuHost.invalidateMenu()
            syncJob?.invokeOnCompletion { list.post { menuHost.invalidateMenu() } }
        }

        menuHost.addMenuProvider(object : MenuProvider {
            override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
                menuInflater.inflate(R.menu.basic_knowledge, menu)
                menuInflater.inflate(R.menu.basic_knowledge_list, menu)
            }

            override fun onPrepareMenu(menu: Menu) {
                val enabled = syncJob?.isActive != true
                menu.findItem(R.id.refresh_markdown)?.isEnabled = enabled
                menu.findItem(R.id.markdown_git_settings)?.isEnabled = enabled
            }

            override fun onMenuItemSelected(menuItem: MenuItem): Boolean {
                when (menuItem.itemId) {
                    R.id.edit_basic_knowledge -> findNavController().navigate(R.id.nav_basic_knowledge_detail)
                    R.id.markdown_git_settings -> showGitSettings(readGitSettings())
                    R.id.refresh_markdown -> {
                        val settings = readGitSettings()
                        if (settings.url.isEmpty() || (settings.username.isNotEmpty() && settings.token.isEmpty())) {
                            showGitSettings(settings, ::sync)
                        } else {
                            sync(settings)
                        }
                    }
                    else -> return false
                }
                return true
            }
        }, viewLifecycleOwner, Lifecycle.State.RESUMED)
    }

    private fun showSyncFailure(error: Throwable, settings: GitSettings) {
        val stack = StringWriter().also { error.printStackTrace(PrintWriter(it)) }.toString()
        val redacted = if (settings.token.isEmpty()) stack else stack
            .replace(settings.token, "[redacted]").replace(Uri.encode(settings.token), "[redacted]")
        Log.e(MARKDOWN_GIT_LOG_TAG, "Markdown sync failed")
        redacted.replace(settings.url, "[repository]").lineSequence()
            .filter { it.isNotBlank() }.forEach { Log.e(MARKDOWN_GIT_LOG_TAG, it) }
        Toast.makeText(requireContext(), R.string.markdown_sync_failed, Toast.LENGTH_LONG).show()
    }

    private fun loadNotes(list: ListView, notes: BasicKnowledgeNotes): List<File> {
        val files = try {
            notes.files()
        } catch (_: IOException) {
            Toast.makeText(list.context, R.string.markdown_load_failed, Toast.LENGTH_SHORT).show()
            emptyList()
        }
        list.adapter = ArrayAdapter(list.context, android.R.layout.simple_list_item_1, files.map(notes::preview))
        return files
    }

    private fun showGitSettings(settings: GitSettings, onSave: (GitSettings) -> Unit = {}) {
        val binding = DialogMarkdownGitBinding.inflate(layoutInflater)
        binding.gitUrl.setText(settings.url)
        binding.gitUsername.setText(settings.username)
        binding.gitToken.setText(settings.token)
        binding.gitUsername.isVisible = !GiteeMarkdownSync.isGiteeUrl(settings.url)
        binding.gitUrl.doAfterTextChanged {
            val url = it.toString().trim()
            binding.gitUsername.isVisible = !GiteeMarkdownSync.isGiteeUrl(url)
            if (url != settings.url && binding.gitToken.text.toString() == settings.token) {
                binding.gitToken.text.clear()
            }
        }
        val dialog = AlertDialog.Builder(requireContext())
            .setTitle(R.string.markdown_git_settings)
            .setView(binding.root)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val url = binding.gitUrl.text.toString().trim()
                val gitee = GiteeMarkdownSync.isGiteeUrl(url)
                val username = binding.gitUsername.text.toString().trim().takeUnless { gitee || url.isEmpty() }.orEmpty()
                val token = binding.gitToken.text.toString().trim().takeUnless { url.isEmpty() }.orEmpty()
                if (url.isNotEmpty() && !isRepositoryUrl(url)) {
                    binding.gitUrl.error = getString(R.string.markdown_git_invalid_url)
                    return@setOnClickListener
                }
                if (gitee && GiteeMarkdownSync.repositoryPath(url) == null) {
                    binding.gitUrl.error = getString(R.string.markdown_gitee_invalid_url)
                    return@setOnClickListener
                }
                if (!gitee && username.isEmpty() != token.isEmpty()) {
                    binding.gitToken.error = getString(R.string.markdown_git_credentials_required)
                    return@setOnClickListener
                }
                val json = JSONObject().put("url", url).put("username", username).put("token", token)
                if (gitSettingsStore()?.encode(GIT_SETTINGS_KEY, json.toString()) != true) {
                    Toast.makeText(requireContext(), R.string.markdown_save_failed, Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                MMKV.defaultMMKV().removeValueForKey(GIT_SETTINGS_KEY)
                dialog.dismiss()
                if (url.isNotEmpty()) onSave(GitSettings(url, username, token))
            }
        }
        val owner = viewLifecycleOwner
        val dismissOnDestroy = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_DESTROY) dialog.dismiss()
        }
        owner.lifecycle.addObserver(dismissOnDestroy)
        dialog.setOnDismissListener { owner.lifecycle.removeObserver(dismissOnDestroy) }
        dialog.show()
    }

    private fun isRepositoryUrl(value: String): Boolean = try {
        val uri = URI(value)
        uri.scheme.equals("https", ignoreCase = true) && uri.host != null &&
            uri.userInfo == null && uri.rawPath.length > 1 && uri.rawQuery == null && uri.rawFragment == null
    } catch (_: URISyntaxException) {
        false
    }

    private fun readGitSettings(): GitSettings {
        val savedSettings = gitSettingsStore()?.decodeString(GIT_SETTINGS_KEY)
            ?: MMKV.defaultMMKV().decodeString(GIT_SETTINGS_KEY, "{}")
        val json = JSONObject(savedSettings ?: "{}")
        return GitSettings(json.optString("url"), json.optString("username"), json.optString("token"))
    }

    private fun gitSettingsStore(): MMKV? =
        MMKV.mmkvWithID(GIT_SETTINGS_KEY, requireContext().noBackupFilesDir.absolutePath)

    private data class GitSettings(val url: String, val username: String, val token: String)

    companion object {
        private const val GIT_SETTINGS_KEY = "markdown_git_settings"
    }
}
