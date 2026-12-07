package com.newpos.wordcard

import android.annotation.SuppressLint
import android.os.Bundle
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.MenuHost
import androidx.core.view.MenuProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.navigation.fragment.findNavController
import com.newpos.wordcard.databinding.FragmentBasicKnowledgeBinding
import com.newpos.wordcard.utils.TtsUtils
import io.noties.markwon.Markwon
import io.noties.markwon.ext.tables.TablePlugin
import java.io.IOException
import java.util.Locale

class BasicKnowledgeFragment : Fragment(R.layout.fragment_basic_knowledge) {

    private var wordToast: Toast? = null

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val binding = FragmentBasicKnowledgeBinding.bind(view)
        setupWordClick(binding.markdownText)
        TtsUtils.init(requireContext(), Locale.forLanguageTag("ru"))
        val notes = BasicKnowledgeNotes(requireContext())
        val fileName = arguments?.getString(ARG_FILE_NAME)
        var markdown = try {
            fileName?.let(notes::read).orEmpty()
        } catch (e: IOException) {
            Toast.makeText(requireContext(), R.string.markdown_load_failed, Toast.LENGTH_SHORT).show()
            findNavController().popBackStack()
            return
        }
        val markwon = Markwon.builder(requireContext())
            .usePlugin(TablePlugin.create(requireContext()))
            .build()

        fun openEditor() {
            binding.markdownEditor.setText(markdown)
            binding.markdownScroll.visibility = View.GONE
            binding.editorLayout.visibility = View.VISIBLE
            binding.markdownEditor.requestFocus()
        }

        if (fileName == null) {
            openEditor()
        } else {
            markwon.setMarkdown(binding.markdownText, markdown)
            (requireActivity() as MenuHost).addMenuProvider(object : MenuProvider {
                override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
                    menuInflater.inflate(R.menu.basic_knowledge, menu)
                }

                override fun onMenuItemSelected(menuItem: MenuItem): Boolean {
                    if (menuItem.itemId != R.id.edit_basic_knowledge) return false
                    if (binding.editorLayout.visibility != View.VISIBLE) openEditor()
                    return true
                }
            }, viewLifecycleOwner, Lifecycle.State.RESUMED)
        }

        binding.confirmEdit.setOnClickListener {
            val editedMarkdown = binding.markdownEditor.text.toString()
            try {
                notes.save(fileName, editedMarkdown)
            } catch (e: IOException) {
                Toast.makeText(requireContext(), R.string.markdown_save_failed, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            ViewCompat.getWindowInsetsController(binding.markdownEditor)
                ?.hide(WindowInsetsCompat.Type.ime())
            if (fileName == null) {
                findNavController().popBackStack()
                return@setOnClickListener
            }

            markdown = editedMarkdown
            markwon.setMarkdown(binding.markdownText, markdown)
            binding.markdownEditor.clearFocus()
            binding.editorLayout.visibility = View.GONE
            binding.markdownScroll.visibility = View.VISIBLE
        }
    }

    override fun onDestroyView() {
        TtsUtils.stop()
        wordToast = null
        super.onDestroyView()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupWordClick(textView: TextView) {
        val gestureDetector = GestureDetector(
            textView.context,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onSingleTapUp(e: MotionEvent): Boolean {
                    if (textView.hasSelection()) return false
                    val word = extractWordAt(textView, e.x, e.y) ?: return false
                    onWordClick(word)
                    return true
                }
            }
        )
        textView.setOnTouchListener { _, event ->
            gestureDetector.onTouchEvent(event)
            false
        }
    }

    private fun extractWordAt(textView: TextView, rawX: Float, rawY: Float): String? {
        val text = textView.text ?: return null
        val layout = textView.layout ?: return null
        if (text.isEmpty()) return null

        val x = rawX - textView.totalPaddingLeft + textView.scrollX
        val y = rawY - textView.totalPaddingTop + textView.scrollY
        if (y < 0f || y >= layout.height) return null

        val line = layout.getLineForVertical(y.toInt())
        if (x < layout.getLineLeft(line) || x > layout.getLineRight(line)) return null

        val lineStart = layout.getLineStart(line)
        val lineEnd = layout.getLineEnd(line)
        if (lineStart >= text.length || lineStart >= lineEnd) return null

        val offset = layout.getOffsetForHorizontal(line, x)
        var index = offset.coerceIn(lineStart, text.length - 1)
        if (offset >= lineEnd && offset > lineStart) {
            index = offset - 1
        } else if (offset > lineStart && x < layout.getPrimaryHorizontal(offset)) {
            index = offset - 1
        }

        if (!isWordChar(text[index])) return null

        var start = index
        while (start > 0 && isWordChar(text[start - 1])) {
            start--
        }
        var end = index + 1
        while (end < text.length && isWordChar(text[end])) {
            end++
        }

        val word = text.subSequence(start, end).toString()
        return word.takeIf { it.isNotBlank() && it.any(Char::isLetterOrDigit) }
    }

    private fun isWordChar(ch: Char): Boolean {
        return ch.isLetterOrDigit() ||
            Character.getType(ch) == Character.NON_SPACING_MARK.toInt() ||
            ch == '-' ||
            ch == '\u2010' ||
            ch == '\u2011'
    }

    private fun onWordClick(word: String) {
        if (!isRussianWord(word)) return
        wordToast?.cancel()
        wordToast = Toast.makeText(requireContext(), word, Toast.LENGTH_SHORT).also {
            it.show()
        }
        TtsUtils.speak(word.trim('-', '\u2010', '\u2011').ifEmpty { word })
    }

    private fun isRussianWord(word: String): Boolean {
        var hasRussianLetter = false
        for (ch in word) {
            when {
                isRussianLetter(ch) -> hasRussianLetter = true
                Character.getType(ch) == Character.NON_SPACING_MARK.toInt() -> Unit
                ch == '-' || ch == '\u2010' || ch == '\u2011' -> Unit
                else -> return false
            }
        }
        return hasRussianLetter
    }

    private fun isRussianLetter(ch: Char): Boolean {
        return ch in 'А'..'я' || ch == 'Ё' || ch == 'ё'
    }

    companion object {
        const val ARG_FILE_NAME = "fileName"
    }
}
