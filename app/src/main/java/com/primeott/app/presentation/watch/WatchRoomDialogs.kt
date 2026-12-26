package com.primeott.app.presentation.watch

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.primeott.app.R
import com.primeott.app.data.repository.OttRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class WatchRoomDialogs(
    private val hostContext: Context,
    private val scope: CoroutineScope
) {
    private val fontBold = runCatching { ResourcesCompat.getFont(hostContext, R.font.product_sans_bold) }.getOrNull()
    private val fontRegular = runCatching { ResourcesCompat.getFont(hostContext, R.font.product_sans_egular) }.getOrNull()
    private fun dp(v: Int) = WatchRoomUtils.dp(hostContext, v)

    private fun createStyledSheet(): Pair<BottomSheetDialog, LinearLayout> {
        val screenW = hostContext.resources.displayMetrics.widthPixels
        val sheet = BottomSheetDialog(hostContext)
        val root = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = com.primeott.app.presentation.common.LocaleHelper.layoutDirection(hostContext)
            setBackgroundResource(R.drawable.wt_bg_sheet)
            setPadding(dp(20), dp(12), dp(20), dp(24))
            minimumWidth = screenW
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        // Drag handle pill
        val handle = View(hostContext).apply {
            setBackgroundResource(R.drawable.wt_bg_chat_system)
            layoutParams = LinearLayout.LayoutParams(dp(42), dp(4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(16)
            }
        }
        root.addView(handle)

        sheet.setContentView(root)
        com.primeott.app.presentation.common.KeyboardInsetsHelper.configureBottomSheetForKeyboard(sheet, root)
        sheet.behavior.apply {
            skipCollapsed = true
            state = BottomSheetBehavior.STATE_EXPANDED
        }
        sheet.setOnShowListener {
            val bottomSheet = sheet.findViewById<FrameLayout>(com.google.android.material.R.id.design_bottom_sheet)
            if (bottomSheet != null) {
                bottomSheet.setBackgroundColor(Color.TRANSPARENT)
                bottomSheet.layoutParams = bottomSheet.layoutParams.apply { width = ViewGroup.LayoutParams.MATCH_PARENT }
                bottomSheet.requestLayout()
                BottomSheetBehavior.from(bottomSheet).apply {
                    skipCollapsed = true
                    state = BottomSheetBehavior.STATE_EXPANDED
                }
            }
        }
        return sheet to root
    }

    private fun makeSheetTitle(title: String, subtitle: String = ""): LinearLayout {
        return LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, dp(14))
            addView(TextView(hostContext).apply {
                text = title
                setTextColor(Color.WHITE)
                textSize = 18f
                typeface = fontBold ?: Typeface.DEFAULT_BOLD
            })
            if (subtitle.isNotEmpty()) {
                addView(TextView(hostContext).apply {
                    text = subtitle
                    setTextColor(Color.parseColor("#8D99AE"))
                    textSize = 12f
                    typeface = fontRegular ?: Typeface.DEFAULT
                    setPadding(0, dp(3), 0, 0)
                })
            }
        }
    }

    private fun makeInput(hintText: String, initial: String = "", isPassword: Boolean = false): EditText {
        return EditText(hostContext).apply {
            hint = hintText
            setText(initial)
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#6E7B91"))
            textSize = 13.5f
            typeface = fontRegular ?: Typeface.DEFAULT
            setSingleLine(true)
            setBackgroundResource(R.drawable.wt_bg_pill_input)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            if (isPassword) {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(46)
            ).apply { bottomMargin = dp(12) }
        }
    }

    private fun makePrimaryButton(label: String, onClick: () -> Unit): TextView {
        return TextView(hostContext).apply {
            text = label
            setTextColor(Color.WHITE)
            textSize = 14f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.wt_bg_btn_crimson)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46)).apply {
                topMargin = dp(6)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun makeSecondaryButton(label: String, textColorHex: String = "#D0D7E2", onClick: () -> Unit): TextView {
        return TextView(hostContext).apply {
            text = label
            setTextColor(Color.parseColor(textColorHex))
            textSize = 13.5f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.wt_bg_btn_glass)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)).apply {
                topMargin = dp(8)
            }
            setOnClickListener { onClick() }
        }
    }

    fun showCreateRoomDialog(
        defaultUserName: String,
        onCreateConfirmed: (String, Boolean, String) -> Unit
    ) {
        val (sheet, root) = createStyledSheet()
        root.addView(makeSheetTitle(
            hostContext.getString(R.string.wt_create_title),
            hostContext.getString(R.string.wt_create_sub)
        ))

        val defaultTitle = hostContext.getString(R.string.wt_default_room_name, defaultUserName)
        val etName = makeInput(hostContext.getString(R.string.wt_create_name_hint), defaultTitle)
        root.addView(etName)

        // Segmented Public / Private toggle
        var isPrivate = false
        val segRow = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(42)).apply {
                bottomMargin = dp(12)
            }
        }
        val btnPublic = TextView(hostContext).apply {
            text = hostContext.getString(R.string.wt_create_public)
            setTextColor(Color.WHITE)
            textSize = 13f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.wt_bg_chip_active)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { marginEnd = dp(8) }
        }
        val btnPrivate = TextView(hostContext).apply {
            text = hostContext.getString(R.string.wt_create_private)
            setTextColor(Color.parseColor("#B0BACB"))
            textSize = 13f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.wt_bg_chip_inactive)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }
        segRow.addView(btnPublic)
        segRow.addView(btnPrivate)
        root.addView(segRow)

        val etPass = makeInput(hostContext.getString(R.string.wt_create_pass_hint), isPassword = true).apply {
            visibility = View.GONE
        }
        root.addView(etPass)

        val updateToggle = {
            btnPublic.setBackgroundResource(if (!isPrivate) R.drawable.wt_bg_chip_active else R.drawable.wt_bg_chip_inactive)
            btnPublic.setTextColor(if (!isPrivate) Color.WHITE else Color.parseColor("#B0BACB"))
            btnPrivate.setBackgroundResource(if (isPrivate) R.drawable.wt_bg_chip_active else R.drawable.wt_bg_chip_inactive)
            btnPrivate.setTextColor(if (isPrivate) Color.WHITE else Color.parseColor("#B0BACB"))
            etPass.visibility = if (isPrivate) View.VISIBLE else View.GONE
        }
        btnPublic.setOnClickListener { isPrivate = false; updateToggle() }
        btnPrivate.setOnClickListener { isPrivate = true; updateToggle() }

        root.addView(makePrimaryButton(hostContext.getString(R.string.wt_create_submit)) {
            val title = etName.text.toString().trim().ifEmpty { defaultTitle }
            val pass = etPass.text.toString().trim()
            if (isPrivate && pass.isEmpty()) {
                Toast.makeText(hostContext, hostContext.getString(R.string.wt_create_pass_hint), Toast.LENGTH_SHORT).show()
                return@makePrimaryButton
            }
            sheet.dismiss()
            onCreateConfirmed(title, isPrivate, pass)
        })

        sheet.show()
    }

    /**
     * Modern 6-box OTP Join-By-Code BottomSheet with 1-tap Clipboard Paste.
     * Supports full invite links (/join/CODE, ?code=CODE) as well as raw 6-char codes.
     */
    fun showJoinByCodeSheet(
        initialCode: String = "",
        onJoinConfirmed: (String) -> Unit
    ) {
        val (sheet, root) = createStyledSheet()
        root.addView(
            makeSheetTitle(
                hostContext.getString(R.string.wt_join_code_title),
                hostContext.getString(R.string.wt_join_code_sub)
            )
        )

        fun cleanExtractedCode(raw: String): String {
            var code = raw.trim()
            if (code.contains("/join/")) {
                code = code.substringAfterLast("/join/").substringBefore("?").substringBefore("/")
            } else if (code.contains("code=")) {
                code = android.net.Uri.parse(code).getQueryParameter("code") ?: code
            } else if (code.contains("room=")) {
                code = android.net.Uri.parse(code).getQueryParameter("room") ?: code
            }
            return code.uppercase(java.util.Locale.US)
                .replace(Regex("[^A-Z0-9]"), "")
                .take(6)
        }

        // Container holding visual 6-box OTP slots + invisible overlay EditText for native IME/paste
        val otpContainer = FrameLayout(hostContext).apply {
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(58)
            ).apply { bottomMargin = dp(14) }
        }

        val boxesRow = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val otpBoxes = ArrayList<TextView>(6)
        for (i in 0 until 6) {
            val tvBox = TextView(hostContext).apply {
                setTextColor(Color.WHITE)
                textSize = 21f
                typeface = fontBold ?: Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setBackgroundResource(R.drawable.wt_bg_otp_box)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                    if (i < 5) marginEnd = dp(7)
                }
            }
            otpBoxes.add(tvBox)
            boxesRow.addView(tvBox)
        }

        val hiddenInput = EditText(hostContext).apply {
            background = null
            setTextColor(Color.TRANSPARENT)
            isCursorVisible = false
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
            filters = arrayOf(
                android.text.InputFilter.AllCaps(),
                android.text.InputFilter.LengthFilter(6)
            )
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val renderOtpBoxes = { rawText: String ->
            val clean = rawText.uppercase(java.util.Locale.US).replace(Regex("[^A-Z0-9]"), "").take(6)
            for (i in 0 until 6) {
                val ch = clean.getOrNull(i)?.toString() ?: ""
                otpBoxes[i].text = ch
                val isCurrentSlot = (i == clean.length) || (clean.length == 6 && i == 5)
                otpBoxes[i].setBackgroundResource(
                    if (isCurrentSlot || ch.isNotEmpty()) R.drawable.wt_bg_otp_box_focused else R.drawable.wt_bg_otp_box
                )
            }
        }

        var isSanitizing = false
        hiddenInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (isSanitizing) return
                val raw = s?.toString() ?: ""
                val cleaned = cleanExtractedCode(raw)
                if (cleaned != raw) {
                    isSanitizing = true
                    hiddenInput.setText(cleaned)
                    hiddenInput.setSelection(cleaned.length)
                    isSanitizing = false
                }
                renderOtpBoxes(cleaned)
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        val submitCode = {
            val code = cleanExtractedCode(hiddenInput.text?.toString() ?: "")
            if (code.length < 4) {
                Toast.makeText(hostContext, hostContext.getString(R.string.wt_enter_code_first), Toast.LENGTH_SHORT).show()
            } else {
                sheet.dismiss()
                onJoinConfirmed(code)
            }
        }

        hiddenInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE) {
                submitCode()
                true
            } else false
        }

        otpContainer.addView(boxesRow)
        otpContainer.addView(hiddenInput)
        root.addView(otpContainer)

        val cleanedInitial = cleanExtractedCode(initialCode)
        if (cleanedInitial.isNotEmpty()) {
            hiddenInput.setText(cleanedInitial)
            hiddenInput.setSelection(cleanedInitial.length)
        }
        renderOtpBoxes(cleanedInitial)

        // Action row: 1-tap Paste button + Join CTA
        val actionRow = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(46)
            )
        }

        val btnPaste = TextView(hostContext).apply {
            text = hostContext.getString(R.string.wt_btn_paste_code)
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 13f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.wt_bg_btn_glass)
            setPadding(dp(14), 0, dp(14), 0)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                marginEnd = dp(8)
            }
            setOnClickListener {
                val cm = hostContext.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                val clip = cm?.primaryClip?.getItemAt(0)?.coerceToText(hostContext)?.toString()?.trim().orEmpty()
                val extracted = cleanExtractedCode(clip)
                if (extracted.isNotEmpty()) {
                    hiddenInput.setText(extracted)
                    hiddenInput.setSelection(extracted.length)
                    renderOtpBoxes(extracted)
                } else {
                    Toast.makeText(hostContext, hostContext.getString(R.string.wt_clipboard_empty), Toast.LENGTH_SHORT).show()
                }
            }
        }

        val btnJoinNow = TextView(hostContext).apply {
            text = "${hostContext.getString(R.string.common_join)} ▶"
            setTextColor(Color.WHITE)
            textSize = 14f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.wt_bg_btn_crimson)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.35f)
            setOnClickListener { submitCode() }
        }

        actionRow.addView(btnPaste)
        actionRow.addView(btnJoinNow)
        root.addView(actionRow)

        sheet.show()
        hiddenInput.postDelayed({
            hiddenInput.requestFocus()
            val imm = hostContext.getSystemService(Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager
            imm?.showSoftInput(hiddenInput, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
        }, 120)
    }

    fun showMediaPickerSheet(
        allMoviesList: List<MediaStreamOption>,
        allChannelsList: List<MediaStreamOption>,
        isHost: Boolean,
        onMediaSelected: (MediaStreamOption) -> Unit,
        onCustomStreamSelected: (String, String) -> Unit,
        initialTab: String = "MOVIES"
    ) {
        val (sheet, root) = createStyledSheet()
        val screenH = hostContext.resources.displayMetrics.heightPixels

        // Header + Tabs
        val headerRow = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(12))
        }
        headerRow.addView(TextView(hostContext).apply {
            text = hostContext.getString(R.string.wt_picker_title)
            setTextColor(Color.WHITE)
            textSize = 18f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        if (isHost) {
            headerRow.addView(TextView(hostContext).apply {
                text = hostContext.getString(R.string.wt_picker_custom_url)
                setTextColor(Color.parseColor("#93C5FD"))
                textSize = 12f
                typeface = fontBold ?: Typeface.DEFAULT_BOLD
                setBackgroundResource(R.drawable.wt_bg_btn_glass)
                setPadding(dp(12), dp(6), dp(12), dp(6))
                setOnClickListener {
                    sheet.dismiss()
                    promptCustomStreamUrlDialog(onCustomStreamSelected)
                }
            })
        }
        root.addView(headerRow)

        var showingMovies = !initialTab.equals("CHANNELS", ignoreCase = true)
        val tabsRow = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(40)).apply {
                bottomMargin = dp(10)
            }
        }
        val tabMovies = TextView(hostContext).apply {
            text = hostContext.getString(R.string.wt_picker_movies)
            setTextColor(Color.WHITE)
            textSize = 13f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.wt_bg_chip_active)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { marginEnd = dp(8) }
        }
        val tabChannels = TextView(hostContext).apply {
            text = hostContext.getString(R.string.wt_picker_channels)
            setTextColor(Color.parseColor("#B0BACB"))
            textSize = 13f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.wt_bg_chip_inactive)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }
        tabsRow.addView(tabMovies)
        tabsRow.addView(tabChannels)
        root.addView(tabsRow)

        val etSearch = makeInput(hostContext.getString(R.string.wt_picker_search_hint))
        root.addView(etSearch)

        // ✦ REYZO AI: Instant 3 Party Movie Picks inside Watch Together Movie Picker
        val aiPartyContainer = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(10)
            }
        }
        val btnAiPartyPick = TextView(hostContext).apply {
            text = hostContext.getString(R.string.ai_wt_party_pick_btn)
            setTextColor(Color.WHITE)
            textSize = 13f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.bg_ai_pill_glow)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            visibility = if (showingMovies && com.primeott.app.data.remote.SessionManager.AI_ENABLED) View.VISIBLE else View.GONE
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(10)
            }
            com.primeott.app.presentation.common.DeviceDisplayUtils.attachTvFocusEffect(this, 1.04f, 18f, true)
        }
        btnAiPartyPick.setOnClickListener {
            if (!com.primeott.app.data.remote.SessionManager.AI_ENABLED) {
                Toast.makeText(hostContext, hostContext.getString(R.string.ai_disabled_msg), Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            btnAiPartyPick.isEnabled = false
            btnAiPartyPick.text = hostContext.getString(R.string.ai_wt_party_loading)
            aiPartyContainer.visibility = View.GONE
            aiPartyContainer.removeAllViews()

            scope.launch {
                val res = com.primeott.app.data.repository.ReyzoAiRepository.sendChat(
                    context = hostContext,
                    mode = "party",
                    message = hostContext.getString(R.string.ai_mood_party_prompt)
                )
                btnAiPartyPick.isEnabled = true
                btnAiPartyPick.text = hostContext.getString(R.string.ai_wt_party_pick_btn)
                if (res.success && res.recommendations.isNotEmpty()) {
                    aiPartyContainer.removeAllViews()
                    res.recommendations.take(3).forEach { rec ->
                        val pickCard = LinearLayout(hostContext).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            setBackgroundResource(R.drawable.bg_ai_card_oled)
                            setPadding(dp(10), dp(8), dp(10), dp(8))
                            layoutParams = LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT
                            ).apply { bottomMargin = dp(6) }
                            com.primeott.app.presentation.common.DeviceDisplayUtils.attachTvFocusEffect(this, 1.03f, 14f, true)
                        }
                        val iv = ImageView(hostContext).apply {
                            scaleType = ImageView.ScaleType.CENTER_CROP
                            setBackgroundColor(Color.parseColor("#181A24"))
                            layoutParams = LinearLayout.LayoutParams(dp(44), dp(62)).apply { marginEnd = dp(10) }
                        }
                        if (rec.posterUrl.isNotBlank()) {
                            com.bumptech.glide.Glide.with(hostContext).load(rec.posterUrl).centerCrop().into(iv)
                        }
                        pickCard.addView(iv)

                        val col = LinearLayout(hostContext).apply {
                            orientation = LinearLayout.VERTICAL
                            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        }
                        val ratingStr = if (rec.rating > 0.0) " ★ ${String.format(java.util.Locale.US, "%.1f", rec.rating)}" else ""
                        col.addView(TextView(hostContext).apply {
                            text = "${rec.title}${if (rec.year.isNotBlank()) " (${rec.year})" else ""}$ratingStr"
                            setTextColor(Color.WHITE)
                            textSize = 13.5f
                            typeface = fontBold ?: Typeface.DEFAULT_BOLD
                            maxLines = 1
                            ellipsize = android.text.TextUtils.TruncateAt.END
                        })
                        if (rec.reason.isNotBlank()) {
                            col.addView(TextView(hostContext).apply {
                                text = rec.reason
                                setTextColor(Color.parseColor("#CBD5E1"))
                                textSize = 11.5f
                                typeface = Typeface.DEFAULT
                                maxLines = 2
                                ellipsize = android.text.TextUtils.TruncateAt.END
                            })
                        }
                        pickCard.addView(col)

                        pickCard.addView(TextView(hostContext).apply {
                            text = "▶"
                            setTextColor(Color.WHITE)
                            textSize = 13f
                            typeface = fontBold ?: Typeface.DEFAULT_BOLD
                            gravity = Gravity.CENTER
                            setBackgroundResource(R.drawable.wt_bg_btn_crimson)
                            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34)).apply { marginStart = dp(8) }
                        })

                        pickCard.setOnClickListener {
                            sheet.dismiss()
                            onMediaSelected(
                                MediaStreamOption(
                                    id = rec.tmdbId,
                                    title = rec.title,
                                    subtitle = hostContext.getString(R.string.wt_media_movie_sub, rec.year, String.format(java.util.Locale.US, "%.1f", rec.rating)),
                                    streamUrl = "",
                                    posterUrl = rec.posterUrl,
                                    rating = if (rec.rating > 0.0) String.format(java.util.Locale.US, "%.1f", rec.rating) else "7.5",
                                    year = rec.year,
                                    isMovie = rec.mediaType != "tv"
                                )
                            )
                        }
                        aiPartyContainer.addView(pickCard)
                    }
                    aiPartyContainer.visibility = View.VISIBLE
                } else {
                    val msg = res.errorMessage.ifBlank { hostContext.getString(R.string.ai_error_generic) }
                    Toast.makeText(hostContext, msg, Toast.LENGTH_SHORT).show()
                }
            }
        }
        root.addView(btnAiPartyPick)
        root.addView(aiPartyContainer)

        val displayed = mutableListOf<MediaStreamOption>().apply { addAll(allMoviesList) }
        val adapter = MediaPickerAdapter(hostContext, displayed) { chosen ->
            sheet.dismiss()
            onMediaSelected(chosen)
        }

        val rv = RecyclerView(hostContext).apply {
            layoutManager = GridLayoutManager(hostContext, com.primeott.app.presentation.common.DeviceDisplayUtils.vodGridSpanCount(hostContext))
            this.adapter = adapter
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (screenH * 0.50).toInt())
        }
        root.addView(rv)

        var searchJob: Job? = null
        val refreshList = {
            val q = etSearch.text.toString().trim()
            searchJob?.cancel()
            btnAiPartyPick.visibility = if (showingMovies && com.primeott.app.data.remote.SessionManager.AI_ENABLED) View.VISIBLE else View.GONE
            if (!showingMovies) aiPartyContainer.visibility = View.GONE
            tabMovies.setBackgroundResource(if (showingMovies) R.drawable.wt_bg_chip_active else R.drawable.wt_bg_chip_inactive)
            tabMovies.setTextColor(if (showingMovies) Color.WHITE else Color.parseColor("#B0BACB"))
            tabChannels.setBackgroundResource(if (!showingMovies) R.drawable.wt_bg_chip_active else R.drawable.wt_bg_chip_inactive)
            tabChannels.setTextColor(if (!showingMovies) Color.WHITE else Color.parseColor("#B0BACB"))

            rv.layoutManager = if (showingMovies) {
                GridLayoutManager(hostContext, com.primeott.app.presentation.common.DeviceDisplayUtils.vodGridSpanCount(hostContext))
            } else {
                LinearLayoutManager(hostContext)
            }
            val src = if (showingMovies) allMoviesList else allChannelsList
            displayed.clear()
            if (q.isEmpty()) {
                displayed.addAll(src)
            } else {
                displayed.addAll(src.filter { it.title.contains(q, ignoreCase = true) })
            }
            adapter.notifyDataSetChanged()

            if (showingMovies && q.length >= 2) {
                searchJob = scope.launch {
                    delay(240)
                    val tmdbRes = withContext(Dispatchers.IO) { OttRepository.searchTmdbCatalog(q, "MOVIES") }
                    if (etSearch.text.toString().trim().equals(q, true) && tmdbRes.isNotEmpty()) {
                        displayed.clear()
                        for (vod in tmdbRes) {
                            displayed.add(
                                MediaStreamOption(
                                    id = vod.id,
                                    title = vod.title,
                                    subtitle = hostContext.getString(R.string.wt_media_movie_sub, vod.year, vod.rating),
                                    streamUrl = "",
                                    posterUrl = vod.posterUrl,
                                    rating = vod.rating.ifBlank { "7.5" },
                                    year = vod.year,
                                    isMovie = true
                                )
                            )
                        }
                        adapter.notifyDataSetChanged()
                    }
                }
            }
        }

        tabMovies.setOnClickListener { showingMovies = true; refreshList() }
        tabChannels.setOnClickListener { showingMovies = false; refreshList() }
        etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { refreshList() }
            override fun afterTextChanged(s: Editable?) {}
        })

        if (!showingMovies) {
            refreshList()
        }
        sheet.setOnDismissListener { searchJob?.cancel() }
        sheet.show()
    }

    fun showParticipantsSheet(
        participants: List<ParticipantModel>,
        isMeHost: Boolean,
        localUserId: String = "",
        friendStatusProvider: (ParticipantModel) -> String = { "none" },
        onAddFriendClick: ((ParticipantModel) -> Unit)? = null,
        onParticipantClick: (ParticipantModel) -> Unit,
        onMuteAll: () -> Unit
    ) {
        val (sheet, root) = createStyledSheet()
        val header = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(14))
        }
        header.addView(TextView(hostContext).apply {
            text = hostContext.getString(R.string.wt_participants_title, participants.size)
            setTextColor(Color.WHITE)
            textSize = 18f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        if (isMeHost) {
            header.addView(TextView(hostContext).apply {
                text = hostContext.getString(R.string.wt_mute_all_btn)
                setTextColor(Color.parseColor("#FF8A80"))
                textSize = 12f
                typeface = fontBold ?: Typeface.DEFAULT_BOLD
                setBackgroundResource(R.drawable.wt_bg_btn_glass)
                setPadding(dp(12), dp(6), dp(12), dp(6))
                setOnClickListener {
                    sheet.dismiss()
                    onMuteAll()
                }
            })
        }
        root.addView(header)

        val adapter = ParticipantsAdapter(
            context = hostContext,
            localUserId = localUserId,
            friendStatusProvider = friendStatusProvider,
            onAddFriendClick = onAddFriendClick,
            onItemClick = { p ->
                sheet.dismiss()
                onParticipantClick(p)
            }
        )
        adapter.submitList(participants)

        val rv = RecyclerView(hostContext).apply {
            layoutManager = LinearLayoutManager(hostContext)
            this.adapter = adapter
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (hostContext.resources.displayMetrics.heightPixels * 0.44).toInt()
            )
        }
        root.addView(rv)
        sheet.show()
    }

    fun showParticipantManagementDialog(
        target: ParticipantModel,
        isMeHost: Boolean,
        isLocallyMuted: Boolean,
        friendStatus: String = "none", // "none" | "pending" | "friend"
        onAddFriend: (() -> Unit)? = null,
        onToggleLocalMute: () -> Unit,
        onKickParticipant: () -> Unit,
        onBanParticipant: (() -> Unit)? = null
    ) {
        val (sheet, root) = createStyledSheet()

        // Rich header with circular avatar + name + @handle + role
        val headerRow = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(16))
        }

        val avatarFrame = FrameLayout(hostContext).apply {
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(12) }
        }
        val tvInit = TextView(hostContext).apply {
            setBackgroundResource(R.drawable.wt_bg_avatar_circle)
            setTextColor(Color.WHITE)
            textSize = 17f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(dp(48), dp(48))
        }
        val ivPhoto = ImageView(hostContext).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = View.GONE
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(view: View, outline: android.graphics.Outline) {
                    outline.setOval(0, 0, view.width, view.height)
                }
            }
            clipToOutline = true
            layoutParams = FrameLayout.LayoutParams(dp(48), dp(48))
        }
        val fallbackChar = target.userName.trim().take(1).uppercase(java.util.Locale.getDefault()).ifEmpty { "R" }
        com.primeott.app.presentation.auth.AvatarStorageHelper.loadBase64OrRemoteAvatar(
            context = hostContext,
            userKey = target.userHandle.ifBlank { target.userName.lowercase(java.util.Locale.US) },
            avatarBase64 = target.avatarBase64,
            ivPhoto = ivPhoto,
            tvFallback = tvInit,
            fallbackText = fallbackChar
        )
        avatarFrame.addView(tvInit)
        avatarFrame.addView(ivPhoto)

        val infoCol = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        infoCol.addView(TextView(hostContext).apply {
            text = target.userName
            setTextColor(Color.WHITE)
            textSize = 17.5f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            maxLines = 1
        })
        val roleText = hostContext.getString(if (target.role == "HOST") R.string.wt_role_host_label else R.string.wt_role_viewer_label)
        val subLine = if (target.userHandle.isNotBlank()) "@${target.userHandle} • $roleText" else roleText
        infoCol.addView(TextView(hostContext).apply {
            text = subLine
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 12f
            typeface = fontRegular ?: Typeface.DEFAULT
            setPadding(0, dp(2), 0, 0)
        })

        headerRow.addView(avatarFrame)
        headerRow.addView(infoCol)
        root.addView(headerRow)

        // In-Room Add Friend Action Button
        if (onAddFriend != null) {
            when (friendStatus) {
                "friend" -> {
                    root.addView(TextView(hostContext).apply {
                        text = hostContext.getString(R.string.wt_room_already_friends)
                        setTextColor(Color.parseColor("#86EFAC"))
                        textSize = 13.5f
                        typeface = fontBold ?: Typeface.DEFAULT_BOLD
                        gravity = Gravity.CENTER
                        background = android.graphics.drawable.GradientDrawable().apply {
                            shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                            cornerRadius = dp(14).toFloat()
                            setColor(Color.parseColor("#2422C55E"))
                            setStroke(dp(1), Color.parseColor("#5522C55E"))
                        }
                        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)).apply {
                            bottomMargin = dp(4)
                        }
                    })
                }
                "pending" -> {
                    root.addView(TextView(hostContext).apply {
                        text = hostContext.getString(R.string.wt_room_friend_pending)
                        setTextColor(Color.parseColor("#FDE68A"))
                        textSize = 13.5f
                        typeface = fontBold ?: Typeface.DEFAULT_BOLD
                        gravity = Gravity.CENTER
                        background = android.graphics.drawable.GradientDrawable().apply {
                            shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                            cornerRadius = dp(14).toFloat()
                            setColor(Color.parseColor("#24F59E0B"))
                            setStroke(dp(1), Color.parseColor("#55F59E0B"))
                        }
                        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)).apply {
                            bottomMargin = dp(4)
                        }
                    })
                }
                else -> {
                    root.addView(TextView(hostContext).apply {
                        text = hostContext.getString(R.string.wt_room_add_friend_btn)
                        setTextColor(Color.WHITE)
                        textSize = 14f
                        typeface = fontBold ?: Typeface.DEFAULT_BOLD
                        gravity = Gravity.CENTER
                        setBackgroundResource(R.drawable.wt_bg_btn_green)
                        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46)).apply {
                            bottomMargin = dp(4)
                        }
                        setOnClickListener {
                            sheet.dismiss()
                            onAddFriend()
                        }
                    })
                }
            }
        }

        root.addView(
            makeSecondaryButton(
                hostContext.getString(if (isLocallyMuted) R.string.wt_unmute_local else R.string.wt_mute_local)
            ) {
                sheet.dismiss()
                onToggleLocalMute()
            }
        )

        // Host Moderation Row: Kick (Expulser / طرد) + Ban (Bannir / باند دائم من الغرفة)
        if (isMeHost && target.role != "HOST") {
            val modRow = LinearLayout(hostContext).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46)).apply {
                    topMargin = dp(10)
                }
            }

            val btnKick = TextView(hostContext).apply {
                text = hostContext.getString(R.string.wt_kick_short_btn)
                setTextColor(Color.parseColor("#FDE68A"))
                textSize = 13.5f
                typeface = fontBold ?: Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                    cornerRadius = dp(14).toFloat()
                    setColor(Color.parseColor("#2EF59E0B"))
                    setStroke(dp(1), Color.parseColor("#77F59E0B"))
                }
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                    marginEnd = dp(8)
                }
                setOnClickListener {
                    sheet.dismiss()
                    onKickParticipant()
                }
            }

            val btnBan = TextView(hostContext).apply {
                text = hostContext.getString(R.string.wt_ban_from_room_btn)
                setTextColor(Color.WHITE)
                textSize = 13.5f
                typeface = fontBold ?: Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setBackgroundResource(R.drawable.wt_bg_btn_crimson)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
                setOnClickListener {
                    sheet.dismiss()
                    if (onBanParticipant != null) onBanParticipant() else onKickParticipant()
                }
            }

            modRow.addView(btnKick)
            modRow.addView(btnBan)
            root.addView(modRow)
        }
        sheet.show()
    }

    /**
     * Quick-Action Sheet when tapping a friend in the Watch Together Lobby Friends Strip.
     */
    fun showFriendQuickActionSheet(
        friend: com.primeott.app.presentation.friends.FriendEntry,
        avatarDrawable: android.graphics.drawable.Drawable,
        onInviteToNewRoom: () -> Unit,
        onOpenFriendsHub: () -> Unit
    ) {
        val (sheet, root) = createStyledSheet()
        val displayName = friend.displayName.ifBlank { friend.username }

        val headerRow = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(16))
        }

        val avatarFrame = FrameLayout(hostContext).apply {
            layoutParams = LinearLayout.LayoutParams(dp(50), dp(50)).apply { marginEnd = dp(12) }
        }
        val tvInit = TextView(hostContext).apply {
            background = avatarDrawable
            setTextColor(Color.WHITE)
            textSize = 18f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(dp(50), dp(50))
        }
        val ivPhoto = ImageView(hostContext).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = View.GONE
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(view: View, outline: android.graphics.Outline) {
                    outline.setOval(0, 0, view.width, view.height)
                }
            }
            clipToOutline = true
            layoutParams = FrameLayout.LayoutParams(dp(50), dp(50))
        }
        com.primeott.app.presentation.auth.AvatarStorageHelper.loadBase64OrRemoteAvatar(
            context = hostContext,
            userKey = friend.username.lowercase(java.util.Locale.US),
            avatarBase64 = friend.avatarBase64,
            ivPhoto = ivPhoto,
            tvFallback = tvInit,
            fallbackText = displayName.trim().take(1).uppercase(java.util.Locale.getDefault()).ifEmpty { "R" }
        )
        avatarFrame.addView(tvInit)
        avatarFrame.addView(ivPhoto)

        val infoCol = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        infoCol.addView(TextView(hostContext).apply {
            text = displayName
            setTextColor(Color.WHITE)
            textSize = 18f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            maxLines = 1
        })
        val statusText = if (friend.isOnline) {
            "● ${hostContext.getString(R.string.wt_friend_status_online)}"
        } else {
            hostContext.getString(R.string.wt_friend_status_offline)
        }
        infoCol.addView(TextView(hostContext).apply {
            text = "@${friend.username} • $statusText"
            setTextColor(Color.parseColor(if (friend.isOnline) "#86EFAC" else "#94A3B8"))
            textSize = 12f
            typeface = fontRegular ?: Typeface.DEFAULT
            setPadding(0, dp(2), 0, 0)
        })

        headerRow.addView(avatarFrame)
        headerRow.addView(infoCol)
        root.addView(headerRow)

        root.addView(
            makePrimaryButton(hostContext.getString(R.string.wt_friend_quick_invite_btn, displayName.substringBefore(" "))) {
                sheet.dismiss()
                onInviteToNewRoom()
            }
        )

        root.addView(
            makeSecondaryButton(hostContext.getString(R.string.wt_friend_quick_manage_btn)) {
                sheet.dismiss()
                onOpenFriendsHub()
            }
        )

        sheet.show()
    }

    fun showHostControlsCenterDialog(
        room: WatchRoomModel,
        statsSummary: String,
        onRoomUpdated: () -> Unit,
        onChatLockChanged: (Boolean) -> Unit = {},
        onPrivacyChanged: (Boolean, String) -> Unit = { _, _ -> },
        onExtendTime: () -> Unit,
        onLeaveRoom: () -> Unit = {},
        onCloseRoom: () -> Unit
    ) {
        val (sheet, root) = createStyledSheet()
        root.addView(makeSheetTitle(hostContext.getString(R.string.wt_host_settings_title), statsSummary))

        val makeSwitchRow = { label: String, checked: Boolean, onChanged: (Boolean) -> Unit ->
            LinearLayout(hostContext).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.wt_bg_glass_card)
                setPadding(dp(14), dp(10), dp(14), dp(10))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(8)
                }
                addView(TextView(hostContext).apply {
                    text = label
                    setTextColor(Color.WHITE)
                    textSize = 13.5f
                    typeface = fontRegular ?: Typeface.DEFAULT
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                })
                addView(Switch(hostContext).apply {
                    isChecked = checked
                    setOnCheckedChangeListener { _, isChecked -> onChanged(isChecked) }
                })
            }
        }

        root.addView(makeSwitchRow(hostContext.getString(R.string.wt_host_lock_chat), room.isChatLocked) { locked ->
            room.isChatLocked = locked
            onRoomUpdated()
            onChatLockChanged(locked)
        })

        // Inline optional password row when room is Private
        val passRow = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = if (room.isPrivate) View.VISIBLE else View.GONE
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(10)
            }
        }
        val etPrivatePass = makeInput(hostContext.getString(R.string.wt_host_private_pass_hint), isPassword = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginEnd = dp(8) }
        }
        val btnApplyPass = TextView(hostContext).apply {
            text = hostContext.getString(R.string.common_save)
            setTextColor(Color.WHITE)
            textSize = 12.5f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.wt_bg_btn_crimson)
            setPadding(dp(14), 0, dp(14), 0)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44))
            setOnClickListener {
                val p = etPrivatePass.text.toString().trim()
                onPrivacyChanged(true, p)
            }
        }
        passRow.addView(etPrivatePass)
        passRow.addView(btnApplyPass)

        root.addView(makeSwitchRow(hostContext.getString(R.string.wt_host_make_private), room.isPrivate) { isPriv ->
            passRow.visibility = if (isPriv) View.VISIBLE else View.GONE
            onPrivacyChanged(isPriv, if (isPriv) etPrivatePass.text.toString().trim() else "")
        })
        root.addView(passRow)

        root.addView(makeSecondaryButton(hostContext.getString(R.string.wt_host_extend_time)) {
            sheet.dismiss()
            onExtendTime()
        })

        root.addView(makeSecondaryButton(hostContext.getString(R.string.wt_menu_leave)) {
            sheet.dismiss()
            onLeaveRoom()
        })

        root.addView(makePrimaryButton(hostContext.getString(R.string.wt_host_close_forever)) {
            sheet.dismiss()
            onCloseRoom()
        })

        sheet.show()
    }

    fun showGuestRoomSettingsSheet(
        room: WatchRoomModel,
        statsSummary: String,
        onOpenParticipants: () -> Unit,
        onLeaveRoom: () -> Unit
    ) {
        val (sheet, root) = createStyledSheet()
        root.addView(makeSheetTitle(hostContext.getString(R.string.wt_menu_settings), statsSummary))
        root.addView(makeSecondaryButton(hostContext.getString(R.string.wt_participants_title, room.onlineCount)) {
            sheet.dismiss()
            onOpenParticipants()
        })
        root.addView(makePrimaryButton(hostContext.getString(R.string.wt_menu_leave)) {
            sheet.dismiss()
            onLeaveRoom()
        })
        sheet.show()
    }

    fun promptServerRoomPassword(code: String, onPasswordEntered: (String, String) -> Unit) {
        val (sheet, root) = createStyledSheet()
        root.addView(
            makeSheetTitle(
                hostContext.getString(R.string.wt_private_room_title, code),
                hostContext.getString(R.string.wt_private_room_sub)
            )
        )
        val et = makeInput(hostContext.getString(R.string.wt_host_private_pass_hint), isPassword = true)
        root.addView(et)
        root.addView(makePrimaryButton(hostContext.getString(R.string.wt_enter_room_btn)) {
            val pass = et.text.toString().trim()
            if (pass.isNotEmpty()) {
                sheet.dismiss()
                onPasswordEntered(code, pass)
            }
        })
        sheet.show()
    }

    fun promptCustomStreamUrlDialog(onPlayUrl: (String, String) -> Unit) {
        val (sheet, root) = createStyledSheet()
        root.addView(makeSheetTitle(
            hostContext.getString(R.string.wt_custom_url_title),
            hostContext.getString(R.string.wt_custom_url_sub)
        ))
        val etTitle = makeInput(hostContext.getString(R.string.wt_create_name_hint), hostContext.getString(R.string.wt_picker_custom_url))
        val etUrl = makeInput("https://.../stream.m3u8")
        root.addView(etTitle)
        root.addView(etUrl)
        root.addView(makePrimaryButton(hostContext.getString(R.string.wt_custom_url_cta)) {
            val url = etUrl.text.toString().trim()
            if (url.startsWith("http")) {
                sheet.dismiss()
                onPlayUrl(etTitle.text.toString().trim().ifEmpty { hostContext.getString(R.string.wt_picker_custom_url) }, url)
            } else {
                Toast.makeText(hostContext, "URL must start with http", Toast.LENGTH_SHORT).show()
            }
        })
        sheet.show()
    }

    fun confirmLeaveRoom(roomName: String, isHost: Boolean, onConfirm: (Boolean) -> Unit) {
        val (sheet, root) = createStyledSheet()
        root.addView(
            makeSheetTitle(
                if (isHost) hostContext.getString(R.string.wt_leave_host_title)
                else hostContext.getString(R.string.wt_leave_guest_title, roomName),
                if (isHost) hostContext.getString(R.string.wt_leave_host_sub)
                else hostContext.getString(R.string.wt_leave_guest_sub)
            )
        )
        root.addView(makePrimaryButton(
            if (isHost) hostContext.getString(R.string.wt_leave_host_cta)
            else hostContext.getString(R.string.wt_leave_guest_cta)
        ) {
            sheet.dismiss()
            onConfirm(isHost)
        })
        root.addView(makeSecondaryButton(hostContext.getString(R.string.common_cancel)) { sheet.dismiss() })
        sheet.show()
    }

    /**
     * Screen 4: Room Menu Bottom Sheet (5 room-specific options in clean 3+2 rows + Leave Room button at bottom)
     * Server, Quality, Subtitles, and PiP now live directly on the top video player overlay.
     */
    fun showRoomMoreMenuSheet(
        isSpeakerOn: Boolean,
        onToggleSound: () -> Unit,
        onSync: () -> Unit,
        onChangeMovie: () -> Unit,
        onShare: () -> Unit,
        onSettings: () -> Unit,
        onLeaveRoom: () -> Unit
    ) {
        val (sheet, root) = createStyledSheet()
        root.addView(makeSheetTitle(hostContext.getString(R.string.wt_menu_title)))

        data class MenuItem(val label: String, val iconRes: Int, val tintHex: String, val action: () -> Unit)

        val rows = listOf(
            listOf(
                MenuItem(
                    hostContext.getString(if (isSpeakerOn) R.string.wt_menu_sound else R.string.wt_menu_muted),
                    if (isSpeakerOn) R.drawable.ic_wt_speaker_on else R.drawable.ic_wt_speaker_off,
                    if (isSpeakerOn) "#FFFFFF" else "#FF8A80",
                    onToggleSound
                ),
                MenuItem(hostContext.getString(R.string.wt_menu_sync), R.drawable.ic_wt_sync, "#80D8FF", onSync),
                MenuItem(hostContext.getString(R.string.wt_menu_change_movie), R.drawable.ic_wt_movie, "#FF4D57", onChangeMovie)
            ),
            listOf(
                MenuItem(hostContext.getString(R.string.wt_menu_share), R.drawable.ic_wt_share, "#FFFFFF", onShare),
                MenuItem(hostContext.getString(R.string.wt_menu_settings), R.drawable.ic_auth_shield, "#FFD54F", onSettings)
            )
        )

        val iconCircleBg = R.drawable.wt_bg_circle_glass

        rows.forEach { rowItems ->
            val row = LinearLayout(hostContext).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(8) }
            }
            rowItems.forEachIndexed { colIdx, item ->
                val tile = LinearLayout(hostContext).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    setBackgroundResource(R.drawable.wt_bg_glass_card)
                    setPadding(dp(8), dp(14), dp(8), dp(12))
                    isClickable = true
                    isFocusable = true
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (colIdx < rowItems.lastIndex) marginEnd = dp(8)
                    }
                    setOnClickListener {
                        sheet.dismiss()
                        item.action()
                    }
                }
                com.primeott.app.presentation.common.DeviceDisplayUtils.attachTvFocusEffect(
                    view = tile,
                    scaleOnFocus = 1.05f,
                    cornerRadiusDp = 14f,
                    makeFocusable = true
                )
                val iconWrap = FrameLayout(hostContext).apply {
                    setBackgroundResource(iconCircleBg)
                    layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply { bottomMargin = dp(7) }
                }
                iconWrap.addView(ImageView(hostContext).apply {
                    setImageResource(item.iconRes)
                    setColorFilter(Color.parseColor(item.tintHex))
                    layoutParams = FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER)
                })
                tile.addView(iconWrap)
                tile.addView(TextView(hostContext).apply {
                    text = item.label
                    setTextColor(Color.WHITE)
                    textSize = 11.5f
                    typeface = fontBold ?: Typeface.DEFAULT_BOLD
                    gravity = Gravity.CENTER
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                })
                row.addView(tile)
            }
            root.addView(row)
        }

        // Leave Room button at bottom
        val leaveBtn = TextView(hostContext).apply {
            text = hostContext.getString(R.string.wt_menu_leave)
            setTextColor(Color.parseColor("#FF4D57"))
            textSize = 14f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.wt_bg_btn_outlined_crimson)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46)).apply {
                topMargin = dp(8)
            }
            setOnClickListener {
                sheet.dismiss()
                onLeaveRoom()
            }
        }
        com.primeott.app.presentation.common.DeviceDisplayUtils.attachTvFocusEffect(
            view = leaveBtn,
            scaleOnFocus = 1.03f,
            cornerRadiusDp = 14f,
            makeFocusable = true
        )
        root.addView(leaveBtn)

        sheet.show()
    }
}