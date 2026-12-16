/*
 * Copyright 2026 SandFly contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy of
 * the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */

package io.github.aaron_gh.sandfly.screenreader.actor.gemini

import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import io.github.aaron_gh.sandfly.screenreader.R
import io.github.aaron_gh.sandfly.utils.widget.KeyboardSafeEditText
import java.io.IOException

/**
 * Dialog editor showing a Paste keys button and one labeled single-line edit box per saved API
 * key plus one trailing empty box. Typing a key into the last box appends a new empty box below;
 * clearing an earlier box removes it and its label after focus leaves that box so the boxes below
 * move up and renumber. Line breaks and invisible characters are stripped on save.
 */
internal class ApiKeyBoxes private constructor(
  private val context: Context,
  val view: View,
  private val container: LinearLayout,
  private val pasteButton: Button,
) {
  private data class Entry(val label: TextView, val box: KeyboardSafeEditText)

  private val entries = mutableListOf<Entry>()
  private var updating = false

  fun keys(): List<String> =
    entries.map { GeminiApiKey.clean(it.box.text?.toString()) }.filter { it.isNotEmpty() }.distinct()

  /**
   * Parses one or more keys separated by line breaks, commas, semicolons, or whitespace from
   * [raw], appends any keys not already present into separate boxes, and keeps one trailing empty
   * box. Returns the number of newly added keys.
   */
  internal fun pasteText(raw: String?): Int {
    if (raw.isNullOrBlank()) {
      announcePaste(context.getString(R.string.gemini_api_key_paste_empty))
      return 0
    }
    val existing = keys().toMutableSet()
    val toAdd =
      raw
        .split(PASTE_SPLIT_REGEX)
        .map { GeminiApiKey.clean(it) }
        .filter { it.isNotEmpty() && existing.add(it) }
    if (toAdd.isEmpty()) {
      announcePaste(context.getString(R.string.gemini_api_key_paste_none_new))
      return 0
    }
    updating = true
    try {
      val last = entries.lastOrNull()
      if (last != null && GeminiApiKey.clean(last.box.text?.toString()).isEmpty()) {
        entries.removeAt(entries.lastIndex)
        container.removeView(last.label)
        container.removeView(last.box)
      }
      toAdd.forEach { addBox(it, focus = false) }
      addBox("", focus = false)
    } finally {
      updating = false
    }
    announcePaste(context.resources.getQuantityString(R.plurals.gemini_api_key_pasted, toAdd.size, toAdd.size))
    return toAdd.size
  }

  private fun pasteFromClipboard() {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    val raw = clipboard?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
    pasteText(raw)
  }

  /** Reads a UTF-8 text file at [uri] and imports any keys found in it. */
  fun importFromUri(uri: Uri) {
    val text =
      try {
        context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
      } catch (_: IOException) {
        null
      } catch (_: SecurityException) {
        null
      }
    if (text == null) {
      announcePaste(context.getString(R.string.gemini_api_key_import_failed))
      return
    }
    pasteText(text)
  }

  private fun announcePaste(message: String) {
    pasteButton.announceForAccessibility(message)
    Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
  }

  /** Clears all key boxes in the dialog and leaves a single focused empty box. */
  internal fun clearAll() {
    updating = true
    try {
      entries.forEach { entry ->
        container.removeView(entry.label)
        container.removeView(entry.box)
      }
      entries.clear()
      addBox("", focus = true)
    } finally {
      updating = false
    }
    announcePaste(context.getString(R.string.gemini_api_key_cleared))
  }

  private fun populate(savedKeys: List<String>) {
    savedKeys.forEach { addBox(it, focus = false) }
    addBox("", focus = savedKeys.isEmpty())
    if (savedKeys.isNotEmpty()) {
      entries.firstOrNull()?.box?.let { first -> first.post { first.requestFocus() } }
    }
  }

  private fun renumberLabels() {
    entries.forEachIndexed { index, entry ->
      entry.label.text = context.getString(R.string.gemini_api_key_hint_numbered, index + 1)
    }
  }

  private fun addBox(initialText: String, focus: Boolean) {
    val box =
      KeyboardSafeEditText(context).apply {
        id = View.generateViewId()
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        isSingleLine = true
        setText(initialText)
        if (focus) {
          post { requestFocus() }
        }
      }
    val label = TextView(context).apply { labelFor = box.id }
    val entry = Entry(label, box)
    box.addTextChangedListener(
      object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit

        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit

        override fun afterTextChanged(s: Editable?) {
          if (updating) return
          updating = true
          try {
            val cleaned = GeminiApiKey.clean(s?.toString())
            val index = entries.indexOf(entry)
            if (index != -1 && cleaned.isNotEmpty() && index == entries.lastIndex) {
              addBox("", focus = false)
            }
          } finally {
            updating = false
          }
        }
      }
    )
    box.setOnFocusChangeListener { _, hasFocus ->
      if (hasFocus || updating) return@setOnFocusChangeListener
      box.post {
        if (updating || box.isFocused) return@post
        val index = entries.indexOf(entry)
        if (index != -1 && index < entries.lastIndex && entries.size > 1) {
          val cleaned = GeminiApiKey.clean(box.text?.toString())
          if (cleaned.isEmpty()) {
            entries.removeAt(index)
            container.removeView(entry.label)
            container.removeView(entry.box)
            renumberLabels()
          }
        }
      }
    }
    entries.add(entry)
    container.addView(label)
    container.addView(box)
    renumberLabels()
  }

  companion object {
    private val PASTE_SPLIT_REGEX = Regex("[\\r\\n,;\\s]+")
    private const val MAX_SCROLL_HEIGHT_FRACTION = 0.4f

    fun create(
      context: Context,
      savedKeys: List<String>,
      onImportFile: (() -> Unit)? = null,
    ): ApiKeyBoxes {
      val padding = (24 * context.resources.displayMetrics.density).toInt()
      val container =
        LinearLayout(context).apply {
          orientation = LinearLayout.VERTICAL
          setPadding(padding, 0, padding, 0)
        }
      val pasteButton =
        Button(context).apply {
          setText(R.string.gemini_api_key_paste)
          layoutParams =
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
      val clearButton =
        Button(context).apply {
          setText(R.string.gemini_api_key_clear)
          layoutParams =
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
      val buttonRow =
        LinearLayout(context).apply {
          orientation = LinearLayout.HORIZONTAL
          addView(pasteButton)
          if (onImportFile != null) {
            val importButton =
              Button(context).apply {
                setText(R.string.gemini_api_key_import)
                layoutParams =
                  LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener { onImportFile() }
              }
            addView(importButton)
          }
          addView(clearButton)
        }
      container.addView(buttonRow)
      val scrollView =
        object : ScrollView(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
              val maxHeight =
                (context.resources.displayMetrics.heightPixels * MAX_SCROLL_HEIGHT_FRACTION).toInt()
              val cappedSpec =
                if (maxHeight > 0) {
                  val mode = MeasureSpec.getMode(heightMeasureSpec)
                  val size = MeasureSpec.getSize(heightMeasureSpec)
                  val cap = if (mode == MeasureSpec.UNSPECIFIED) maxHeight else minOf(size, maxHeight)
                  MeasureSpec.makeMeasureSpec(cap, MeasureSpec.AT_MOST)
                } else {
                  heightMeasureSpec
                }
              super.onMeasure(widthMeasureSpec, cappedSpec)
            }
          }
          .apply { addView(container) }
      return ApiKeyBoxes(context, scrollView, container, pasteButton).apply {
        pasteButton.setOnClickListener { pasteFromClipboard() }
        clearButton.setOnClickListener { clearAll() }
        populate(savedKeys)
      }
    }
  }
}
