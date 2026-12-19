package io.github.ethanbird.senseime

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Typeface
import android.text.Editable
import android.text.InputFilter
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import io.github.ethanbird.senseime.ai.protocol.EditorIntent
import io.github.ethanbird.senseime.brain.api.AgentSkillCatalog
import io.github.ethanbird.senseime.brain.api.AgentSkillDirection
import io.github.ethanbird.senseime.brain.api.AgentSkillPolicy
import io.github.ethanbird.senseime.brain.api.AgentSkillSlot

internal data class SkillsSettingsViewActions(
    val onSkillSelected: (Int) -> Unit,
    val onLibrarySkillSelected: (String) -> Unit = {},
    val onResumeDraft: (String) -> Unit = {},
    val onBackToLibrary: () -> Unit = {},
    val onOpenActions: () -> Unit = {},
    val onOpenPhrases: () -> Unit = {},
    val onCreate: () -> Unit,
    val onTemplateSelected: (SkillCreationTemplate) -> Unit,
    val onDiscard: () -> Unit,
    val onSave: () -> Unit,
    val onBind: () -> Unit,
    val onUnbindSlot: () -> Unit,
    val onUnbindAll: () -> Unit,
    val onViewRevision: () -> Unit,
    val onRestoreRevision: () -> Unit,
    val onDraftEdited: () -> Unit,
    val onSlotSelectionChanged: () -> Unit,
    val onRevisionSelectionChanged: (Int) -> Unit,
)

/**
 * Concrete construction boundary for the complete Skills editor View tree.
 *
 * It owns labels, accessibility names, adapters, touch targets, listeners, and atomic input
 * rejection. The screen receives one immutable binding and only orchestrates state.
 */
internal class SkillsSettingsViewFactory(
    private val activity: Activity,
    private val views: SettingsViewFactory,
) {
    val intents: List<EditorIntent> =
        EditorIntent.entries.filterNot { it == EditorIntent.NO_CHANGE }

    fun create(
        actions: SkillsSettingsViewActions,
        isApplyingState: () -> Boolean,
    ): SkillSettingsViewBinding {
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }

        val createButton = views.primaryButton(R.string.skills_create_new, actions.onCreate)
        root.addView(views.secondaryButton(R.string.skills_library_back, actions.onBackToLibrary))
        val editorTitle = views.text(R.string.skills_editor_edit, 22f, R.color.sense_primary, Typeface.BOLD)
        root.addView(editorTitle.withTop(views.dp(18)))

        val selector = views.accessibleSpinner(R.string.skills_select)
        val discardButton = views.secondaryButton(R.string.skills_discard_draft) {
            AlertDialog.Builder(activity)
                .setTitle(R.string.skills_editor_discard_confirm)
                .setMessage(R.string.skills_editor_discard_body)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.skills_editor_discard_accept) { _, _ -> actions.onDiscard() }
                .show()
        }
        val manageBody = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            // Kept as a non-visible adapter for legacy controller selection; the library is the UI.
            selector.visibility = View.GONE
            addView(selector)
            addView(discardButton.withTop(views.dp(8)))
        }
        val manageSection =
            views.card(R.string.skills_manage_title, manageBody).withTop(views.dp(12))

        val templateButtons = mutableListOf<View>()
        val templateRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        SkillCreationTemplates.all.forEachIndexed { index, template ->
            val pitch = template.description.ifBlank {
                activity.getString(R.string.skills_template_blank_pitch)
            }
            val button = TextView(activity).apply {
                text = activity.getString(
                    R.string.skills_template_card,
                    templateIcon(template),
                    template.label,
                    pitch,
                )
                textSize = 13f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(activity.getColor(R.color.sense_primary))
                setLineSpacing(0f, 1.14f)
                gravity = Gravity.CENTER_VERTICAL
                minWidth = views.dp(164)
                minimumHeight = views.dp(92)
                setPadding(views.dp(14), views.dp(12), views.dp(14), views.dp(12))
                isClickable = true
                isFocusable = true
                contentDescription = activity.getString(
                    R.string.skills_template_accessibility,
                    template.label,
                    pitch,
                )
                background = views.rounded(
                    activity.getColor(R.color.sense_background),
                    views.dp(15).toFloat(),
                    activity.getColor(R.color.sense_accent),
                )
                setOnClickListener {
                    val sample = when (template.key) {
                        "polish" -> "我想问一下就是明天能不能早点到。\n\n→ 明天可以早点到吗？"
                        "translate" -> "会议改到下午三点。\n\n→ The meeting has been moved to 3 PM."
                        "summary" -> "今天先核对数字，周五由程彻发给客户。\n\n→ 今天：核对数字\n→ 周五：程彻发给客户"
                        "reply" -> "明天几点方便开会？\n\n→ 我明天上午有空，你看几点合适？"
                        else -> null
                    }
                    if (sample == null) {
                        actions.onTemplateSelected(template)
                    } else {
                        android.app.AlertDialog.Builder(activity)
                            .setTitle(template.label)
                            .setMessage("示例 · 未调用模型\n\n$sample\n\n接下来可修改指令，再选择触发键。")
                            .setPositiveButton("使用模板") { _, _ -> actions.onTemplateSelected(template) }
                            .setNegativeButton("看看其他模板", null).show()
                    }
                }
            }
            templateRow.addView(
                button,
                LinearLayout.LayoutParams(
                    views.dp(180),
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    if (index > 0) marginStart = views.dp(8)
                },
            )
            templateButtons += button
        }
        val cancelCreateButton =
            views.secondaryButton(R.string.skills_library_back, actions.onBackToLibrary)
        templateButtons += cancelCreateButton
        val templateBody = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(views.text(R.string.skills_templates_body, 12f, R.color.sense_secondary))
            addView(
                HorizontalScrollView(activity).apply {
                    isHorizontalScrollBarEnabled = false
                    isFillViewport = false
                    addView(templateRow)
                }.withTop(views.dp(12)),
            )
            listOf(
                "插入常用语 · 键盘设置中的快捷短语" to actions.onOpenPhrases,
                "查询 API · 0 模型 token" to actions.onOpenActions,
            ).forEach { (label, open) ->
                val entry = views.secondaryButton(R.string.skills_library_back, open).apply { text = label }
                templateButtons += entry
                addView(entry.withTop(views.dp(8)))
            }
            addView(cancelCreateButton.withTop(views.dp(10)))
        }
        val templateSection =
            views.card(R.string.skills_templates_title, templateBody).withTop(views.dp(12))
        root.addView(templateSection)

        val id = views.editField(R.string.skills_id, "lowercase_id").apply {
            isSaveEnabled = false
        }
        val name = views.editField(R.string.skills_name, activity.getString(R.string.skills_editor_name_hint)).apply {
            isSaveEnabled = false
        }
        val description = views.editField(
            R.string.skills_description,
            activity.getString(R.string.skills_editor_description_hint),
        ).apply {
            isSaveEnabled = false
        }
        val content = views.multiLineEditField(
            R.string.skills_content,
            activity.getString(R.string.skills_editor_content_hint),
        ).apply {
            isSaveEnabled = false
        }
        val intent = views.accessibleSpinner(R.string.skills_base_intent).apply {
            adapter = ArrayAdapter(
                activity,
                android.R.layout.simple_spinner_dropdown_item,
                intents.map(::intentLabel),
            )
        }

        val creationProgress =
            views.text(R.string.skills_creation_progress_start, 12f, R.color.sense_accent).apply {
                typeface = Typeface.DEFAULT_BOLD
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            }
        val identityBody = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(creationProgress)
            addView(views.text(R.string.skills_identity_body, 12f, R.color.sense_secondary)
                .withTop(views.dp(5)))
            addView(views.labeledField(R.string.skills_name, name).withTop(views.dp(12)))
            addView(
                views.labeledField(R.string.skills_description, description).withTop(views.dp(10)),
            )
        }
        root.addView(
            views.card(R.string.skills_identity_title, identityBody).withTop(views.dp(12)),
        )

        val documentBody = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(views.text(R.string.skills_document_body, 12f, R.color.sense_secondary))
            addView(views.labeledField(R.string.skills_content, content).withTop(views.dp(12)))
        }
        root.addView(
            views.card(R.string.skills_document_title, documentBody).withTop(views.dp(12)),
        )

        val advanced = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            addView(views.text(R.string.skills_id_hint, 11f, R.color.sense_secondary))
            addView(views.labeledField(R.string.skills_id, id).withTop(views.dp(8)))
            addView(views.labeledField(R.string.skills_base_intent, intent).withTop(views.dp(10)))
        }
        root.addView(views.secondaryButton(R.string.skills_editor_advanced) {
            advanced.visibility = if (advanced.visibility == View.GONE) View.VISIBLE else View.GONE
        }.withTop(views.dp(12)))
        root.addView(advanced.withTop(views.dp(8)))

        val bindingPicker = SkillKeyboardBindingPicker(activity, views)
        val slotOccupancy =
            views.text(R.string.skills_slot_unbound, 12f, R.color.sense_secondary).apply {
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            }
        val bindingBody = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(views.text(R.string.skills_binding_hint, 12f, R.color.sense_secondary))
            addView(bindingPicker.withTop(views.dp(12)))
            addView(slotOccupancy.withTop(views.dp(10)))
        }
        bindingBody.visibility = View.GONE
        root.addView(views.secondaryButton(R.string.skills_editor_binding) {
            bindingBody.visibility = if (bindingBody.visibility == View.GONE) View.VISIBLE else View.GONE
        }.withTop(views.dp(12)))
        root.addView(bindingBody.withTop(views.dp(8)))

        val saveButton = views.primaryButton(R.string.skills_save, actions.onSave)
        val bindButton = views.secondaryButton(R.string.skills_bind, actions.onBind)
        val unbindSlotButton =
            views.secondaryButton(R.string.skills_unbind_slot, actions.onUnbindSlot)
        val unbindAllButton =
            views.secondaryButton(R.string.skills_unbind_all, actions.onUnbindAll)
        val bindingSummary =
            views.text(R.string.skills_bindings_none, 12f, R.color.sense_secondary)
        val actionsBody = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(saveButton)
            addView(bindingSummary.withTop(views.dp(12)))
        }
        bindingBody.addView(bindButton.withTop(views.dp(8)))
        bindingBody.addView(unbindSlotButton.withTop(views.dp(8)))
        bindingBody.addView(unbindAllButton.withTop(views.dp(8)))
        root.addView(
            views.card(R.string.skills_actions_title, actionsBody).withTop(views.dp(12)),
        )

        val revisionSelector = views.accessibleSpinner(R.string.skills_history_select)
        val viewRevisionButton =
            views.secondaryButton(R.string.skills_history_view, actions.onViewRevision)
        val restoreRevisionButton =
            views.secondaryButton(R.string.skills_history_restore, actions.onRestoreRevision)
        val historyPreview =
            views.text(
                R.string.skills_history_preview_empty,
                12f,
                R.color.sense_secondary,
            ).apply {
                setTextIsSelectable(true)
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            }
        val historyContent = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            addView(
                views.labeledField(R.string.skills_history_select, revisionSelector)
                    .withTop(views.dp(10)),
            )
            addView(viewRevisionButton.withTop(views.dp(8)))
            addView(restoreRevisionButton.withTop(views.dp(8)))
            addView(historyPreview.withTop(views.dp(10)))
        }
        val historyToggleButton =
            views.secondaryButton(R.string.skills_history_show) {}
        historyToggleButton.setOnClickListener {
            val show = historyContent.visibility != View.VISIBLE
            historyContent.visibility = if (show) View.VISIBLE else View.GONE
            historyToggleButton.setText(
                if (show) R.string.skills_history_hide else R.string.skills_history_show,
            )
        }
        val historyBody = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(views.text(R.string.skills_history_body, 12f, R.color.sense_secondary))
            addView(historyToggleButton.withTop(views.dp(8)))
            addView(historyContent)
        }
        val historySection =
            views.card(R.string.skills_history_title, historyBody).withTop(views.dp(12))
        root.addView(historySection)
        root.addView(manageSection)

        val status =
            views.text(R.string.skills_loading_body, 12f, R.color.sense_secondary).apply {
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                setPadding(views.dp(14), views.dp(12), views.dp(14), views.dp(12))
                background = views.rounded(
                    activity.getColor(R.color.sense_surface),
                    views.dp(14).toFloat(),
                )
            }
        val library = SkillsLibraryView(activity, views, createButton,
            actions.onLibrarySkillSelected, actions.onResumeDraft, actions.onOpenActions)
        val shell = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(library)
            addView(root)
            addView(status.withTop(views.dp(12)))
        }
        root.visibility = View.GONE

        val binding = SkillSettingsViewBinding(
            root = shell,
            editorRoot = root,
            library = library,
            editorTitle = editorTitle,
            selector = selector,
            id = id,
            name = name,
            description = description,
            content = content,
            intent = intent,
            bindingPicker = bindingPicker,
            manageSection = manageSection,
            templateSection = templateSection,
            templateButtons = templateButtons,
            creationProgress = creationProgress,
            historySection = historySection,
            historyContent = historyContent,
            historyToggleButton = historyToggleButton,
            revisionSelector = revisionSelector,
            historyPreview = historyPreview,
            restoreRevisionButton = restoreRevisionButton,
            viewRevisionButton = viewRevisionButton,
            createButton = createButton,
            discardButton = discardButton,
            saveButton = saveButton,
            bindButton = bindButton,
            unbindSlotButton = unbindSlotButton,
            unbindAllButton = unbindAllButton,
            slotOccupancy = slotOccupancy,
            bindingSummary = bindingSummary,
            status = status,
        )
        attachListeners(binding, actions, isApplyingState)
        return binding
    }

    fun applyInputCapacity(
        binding: SkillSettingsViewBinding,
        draft: SkillSettingsDraft,
        onRejected: (String) -> Unit,
    ) {
        fun EditText.rejectBeyond(
            policyLimit: Int,
            retainedLength: Int,
            fieldLabel: String,
        ) {
            val maximumAcceptedLength = SkillDraftInputCapacity.maximumAcceptedLength(
                policyLimit = policyLimit,
                retainedLength = retainedLength,
            )
            filters = arrayOf(
                InputFilter { source, start, end, destination, destinationStart, destinationEnd ->
                    val accepted = SkillDraftInputCapacity.acceptsWholeEdit(
                        maximumAcceptedLength = maximumAcceptedLength,
                        currentLength = destination.length,
                        replacedLength = destinationEnd - destinationStart,
                        incomingLength = end - start,
                    )
                    if (accepted) {
                        null
                    } else {
                        binding.status.post {
                            onRejected("$fieldLabel 最多 $policyLimit 个字符；本次输入未写入")
                        }
                        destination.subSequence(destinationStart, destinationEnd)
                    }
                },
            )
        }
        binding.id.rejectBeyond(AgentSkillPolicy.MAX_ID_CHARS, draft.id.length, "Skill ID")
        binding.name.rejectBeyond(AgentSkillPolicy.MAX_NAME_CHARS, draft.name.length, "名称")
        binding.description.rejectBeyond(
            AgentSkillPolicy.MAX_DESCRIPTION_CHARS,
            draft.description.length,
            "简短描述",
        )
        binding.content.rejectBeyond(
            AgentSkillPolicy.MAX_CONTENT_CHARS,
            draft.content.length,
            "Skill 文档",
        )
    }

    fun readDraft(binding: SkillSettingsViewBinding): SkillSettingsDraft =
        SkillSettingsDraft(
            id = binding.id.text.toString(),
            name = binding.name.text.toString(),
            description = binding.description.text.toString(),
            content = binding.content.text.toString(),
            baseIntent = intentAt(binding.intent.selectedItemPosition),
            bindingSlot = selectedSlot(binding),
        )

    fun selectedSlot(binding: SkillSettingsViewBinding): AgentSkillSlot? =
        binding.bindingPicker.selectedSlot()

    fun renderCatalogSelector(
        binding: SkillSettingsViewBinding,
        catalog: AgentSkillCatalog,
        selectedSkillId: String?,
    ) {
        binding.selector.adapter = ArrayAdapter(
            activity,
            android.R.layout.simple_spinner_dropdown_item,
            catalog.definitions.map { definition ->
                activity.getString(
                    R.string.skills_selector_item,
                    definition.name,
                    definition.revision,
                )
            },
        )
        selectedSkillId?.let { selectedId ->
            val index = catalog.definitions.indexOfFirst { it.id == selectedId }
            if (index >= 0) binding.selector.setSelection(index)
        }
        binding.bindingPicker.renderCatalog(catalog, selectedSkillId)
    }

    fun renderDraftFields(
        binding: SkillSettingsViewBinding,
        record: SkillEditorDraftRecord,
    ) {
        binding.creating = record.creating
        binding.id.setText(record.draft.id)
        binding.id.isEnabled = record.creating
        binding.name.setText(record.draft.name)
        binding.description.setText(record.draft.description)
        binding.content.setText(record.draft.content)
        binding.intent.setSelection(intentIndex(record.draft.baseIntent))
        binding.bindingPicker.setSelection(record.bindingSelection.slot)
        binding.manageSection.visibility = View.VISIBLE
        binding.templateSection.visibility = if (record.creating) View.VISIBLE else View.GONE
        binding.editorTitle.text = if (record.creating) activity.getString(R.string.skills_editor_new)
            else record.draft.name.ifBlank { activity.getString(R.string.skills_editor_edit) }
        binding.creationProgress.visibility = if (record.creating) View.VISIBLE else View.GONE
        binding.historySection.visibility = if (record.creating) View.GONE else View.VISIBLE
        if (record.creating) {
            binding.historyContent.visibility = View.GONE
            binding.historyToggleButton.setText(R.string.skills_history_show)
        }
        binding.bindButton.visibility = if (record.creating) View.GONE else View.VISIBLE
        binding.unbindSlotButton.visibility = if (record.creating) View.GONE else View.VISIBLE
        binding.unbindAllButton.visibility = if (record.creating) View.GONE else View.VISIBLE
        renderCreationProgress(binding)
    }

    fun renderSlotOccupancy(
        binding: SkillSettingsViewBinding,
        occupancy: SkillSlotOccupancy,
    ) {
        val slot = occupancy.slot
        val reservedCommand = SkillBindingSlotPolicy.reservedCommand(slot)
        binding.slotOccupancy.text = when {
            slot == null -> activity.getString(R.string.skills_slot_not_selected)
            reservedCommand != null -> activity.getString(
                R.string.skills_binding_reserved_slot,
                SkillKeyOptions.labelOf(slot.keyCode),
                directionLabel(slot.direction),
                reservedCommand,
            )
            occupancy.kind == SkillSlotOccupancyKind.EMPTY -> activity.getString(
                R.string.skills_slot_empty,
                SkillKeyOptions.labelOf(slot.keyCode),
                directionLabel(slot.direction),
            )
            occupancy.kind == SkillSlotOccupancyKind.CURRENT_SKILL -> activity.getString(
                R.string.skills_slot_current,
                SkillKeyOptions.labelOf(slot.keyCode),
                directionLabel(slot.direction),
                occupancy.incumbentSkillName.orEmpty(),
            )
            else -> activity.getString(
                R.string.skills_slot_occupied,
                SkillKeyOptions.labelOf(slot.keyCode),
                directionLabel(slot.direction),
                occupancy.incumbentSkillName.orEmpty(),
            )
        }
        binding.slotOccupancy.setTextColor(
            activity.getColor(
                if (occupancy.requiresReplacement || reservedCommand != null) {
                    R.color.sense_accent
                } else {
                    R.color.sense_secondary
                },
            ),
        )
    }

    fun renderBindingSummary(
        binding: SkillSettingsViewBinding,
        catalog: AgentSkillCatalog?,
        skillId: String?,
    ) {
        binding.bindingPicker.renderCatalog(catalog, skillId)
        if (skillId == null) {
            binding.bindingSummary.setText(R.string.skills_bindings_new)
            return
        }
        val bindings = catalog?.bindings.orEmpty().filter { it.skillId == skillId }
        binding.bindingSummary.text = if (bindings.isEmpty()) {
            activity.getString(R.string.skills_bindings_none)
        } else {
            bindings.joinToString(
                prefix = activity.getString(R.string.skills_bindings_prefix),
                separator = "\n",
            ) {
                "${SkillKeyOptions.labelOf(it.slot.keyCode)} \u00b7 " +
                    directionLabel(it.slot.direction)
            }
        }
    }

    fun renderMutationControls(
        binding: SkillSettingsViewBinding,
        state: SkillMutationState,
    ) {
        binding.saveButton.setText(
            if (
                state.pendingDocumentConflict != null ||
                state.pendingSlotReplacement?.operation == SkillReplacementOperation.CREATE
            ) {
                R.string.skills_save_confirm
            } else if (binding.creating) {
                R.string.skills_create_and_save
            } else {
                R.string.skills_save
            },
        )
        binding.bindButton.setText(
            if (state.pendingSlotReplacement?.operation == SkillReplacementOperation.BIND) {
                R.string.skills_bind_confirm
            } else {
                R.string.skills_bind
            },
        )
    }

    fun renderHistory(
        binding: SkillSettingsViewBinding,
        state: SkillHistoryState,
        mutationRunning: Boolean,
    ) {
        when (state.phase) {
            SkillHistoryPhase.EMPTY -> {
                renderHistorySelector(binding, emptyList())
                binding.historyPreview.setText(R.string.skills_history_preview_new)
                binding.historyPreview.setTextColor(activity.getColor(R.color.sense_secondary))
            }
            SkillHistoryPhase.LOADING_LIST -> {
                binding.historyPreview.setText(R.string.skills_history_preview_empty)
                binding.historyPreview.setTextColor(activity.getColor(R.color.sense_secondary))
            }
            SkillHistoryPhase.READY,
            SkillHistoryPhase.READING_REVISION,
            SkillHistoryPhase.READ_FAILED,
            -> {
                val labels = state.revisions.map { revision ->
                    activity.getString(
                        if (revision == state.currentRevision) {
                            R.string.skills_history_item_current
                        } else {
                            R.string.skills_history_item
                        },
                        revision,
                    )
                }
                val selectedIndex = state.revisions.indexOf(state.selectedRevision)
                renderHistorySelector(
                    binding = binding,
                    labels = labels,
                    selectedIndex = selectedIndex.takeIf { it >= 0 },
                )
                val viewed = state.viewedRevision
                if (state.phase == SkillHistoryPhase.READ_FAILED) {
                    binding.historyPreview.text = activity.getString(
                        R.string.skills_history_degraded,
                        state.failure?.message.orEmpty(),
                    )
                    binding.historyPreview.setTextColor(
                        activity.getColor(android.R.color.holo_red_dark),
                    )
                } else if (viewed == null) {
                    binding.historyPreview.setText(R.string.skills_history_preview_empty)
                    binding.historyPreview.setTextColor(activity.getColor(R.color.sense_secondary))
                } else {
                    binding.historyPreview.text = activity.getString(
                        R.string.skills_history_preview,
                        viewed.revision,
                        viewed.name,
                        viewed.description,
                        intentLabel(viewed.baseIntent),
                        viewed.content,
                    )
                    binding.historyPreview.setTextColor(activity.getColor(R.color.sense_primary))
                }
                if (state.currentRevisionMissing) {
                    binding.status.text = activity.getString(
                        R.string.skills_history_degraded,
                        historyDegradedMessage(state).orEmpty(),
                    )
                    binding.status.setTextColor(activity.getColor(android.R.color.holo_red_dark))
                }
            }
            SkillHistoryPhase.LIST_FAILED -> {
                renderHistorySelector(binding, emptyList())
                binding.status.text = activity.getString(
                    R.string.skills_history_degraded,
                    state.failure?.message.orEmpty(),
                )
                binding.status.setTextColor(activity.getColor(android.R.color.holo_red_dark))
                binding.historyPreview.text = binding.status.text
                binding.historyPreview.setTextColor(
                    activity.getColor(android.R.color.holo_red_dark),
                )
            }
        }
        binding.viewRevisionButton.isEnabled = state.canView && !mutationRunning
        binding.restoreRevisionButton.isEnabled = state.canRestore && !mutationRunning
    }

    private fun renderHistorySelector(
        binding: SkillSettingsViewBinding,
        labels: List<String>,
        selectedIndex: Int? = null,
    ) {
        val selector = binding.revisionSelector
        val currentAdapter = selector.adapter
        val itemsUnchanged =
            currentAdapter != null &&
                currentAdapter.count == labels.size &&
                labels.indices.all { index -> currentAdapter.getItem(index) == labels[index] }
        if (!itemsUnchanged) {
            selector.adapter = historyAdapter(labels)
        }
        if (
            selectedIndex != null &&
            selector.selectedItemPosition != selectedIndex
        ) {
            selector.setSelection(selectedIndex)
        }
    }

    fun historyDegradedMessage(state: SkillHistoryState): String? = when {
        state.currentRevisionMissing -> activity.getString(
            R.string.skills_history_current_missing,
            state.currentRevision ?: 0L,
        )
        else -> state.listFailureMessage
    }

    fun setEditorEnabled(
        binding: SkillSettingsViewBinding,
        enabled: Boolean,
        creating: Boolean,
        history: SkillHistoryState,
    ) {
        binding.editorControls.forEach { it.isEnabled = enabled }
        binding.library.setActionsEnabled(enabled)
        binding.id.isEnabled = enabled && creating
        binding.saveButton.isEnabled = enabled
        binding.bindButton.isEnabled = enabled
        binding.viewRevisionButton.isEnabled = enabled && history.canView
        binding.restoreRevisionButton.isEnabled = enabled && history.canRestore
    }

    fun renderCreationProgress(binding: SkillSettingsViewBinding) {
        if (!binding.creating) return
        val missing = buildList {
            if (binding.name.text.isBlank()) add(activity.getString(R.string.skills_name))
            if (binding.description.text.isBlank()) {
                add(activity.getString(R.string.skills_description))
            }
            if (binding.content.text.isBlank()) add(activity.getString(R.string.skills_content))
            if (binding.id.text.isBlank()) add(activity.getString(R.string.skills_id))
        }
        binding.creationProgress.text = if (missing.isEmpty()) {
            activity.getString(R.string.skills_creation_progress_ready)
        } else {
            activity.getString(
                R.string.skills_creation_progress_missing,
                missing.joinToString("、"),
            )
        }
        binding.creationProgress.setTextColor(
            activity.getColor(
                if (missing.isEmpty()) R.color.sense_success else R.color.sense_accent,
            ),
        )
    }

    private fun historyAdapter(labels: List<String>): ArrayAdapter<String> =
        ArrayAdapter(
            activity,
            android.R.layout.simple_spinner_dropdown_item,
            labels,
        )

    fun intentAt(position: Int): EditorIntent =
        intents[position.coerceIn(0, intents.lastIndex)]

    fun intentIndex(intent: EditorIntent): Int =
        intents.indexOf(intent).coerceAtLeast(0)

    fun directionLabel(direction: AgentSkillDirection): String = when (direction) {
        AgentSkillDirection.UP -> "上滑"
        AgentSkillDirection.RIGHT -> "右滑"
        AgentSkillDirection.DOWN -> "下滑"
        AgentSkillDirection.LEFT -> "左滑"
    }

    private fun attachListeners(
        binding: SkillSettingsViewBinding,
        actions: SkillsSettingsViewActions,
        isApplyingState: () -> Boolean,
    ) {
        // Library taps carry stable ids. Spinner adapter callbacks must not select a hidden draft.
        val documentWatcher = object : TextWatcher {
            override fun beforeTextChanged(
                s: CharSequence?,
                start: Int,
                count: Int,
                after: Int,
            ) = Unit

            override fun onTextChanged(
                s: CharSequence?,
                start: Int,
                before: Int,
                count: Int,
            ) = Unit

            override fun afterTextChanged(s: Editable?) {
                if (!isApplyingState()) {
                    renderCreationProgress(binding)
                    actions.onDraftEdited()
                }
            }
        }
        binding.editableFields.forEach { it.addTextChangedListener(documentWatcher) }
        binding.intent.onItemSelectedListener =
            selectionListener(isApplyingState) { actions.onDraftEdited() }
        binding.bindingPicker.setOnSelectionChangedListener {
            if (!isApplyingState()) actions.onSlotSelectionChanged()
        }
        binding.revisionSelector.onItemSelectedListener =
            selectionListener(isApplyingState, actions.onRevisionSelectionChanged)
    }

    private fun selectionListener(
        isApplyingState: () -> Boolean,
        action: (Int) -> Unit,
    ): AdapterView.OnItemSelectedListener =
        object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(
                parent: AdapterView<*>?,
                view: View?,
                position: Int,
                id: Long,
            ) {
                if (!isApplyingState()) action(position)
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }

    fun intentLabel(intent: EditorIntent): String = when (intent) {
        EditorIntent.SMART_EDIT -> "智能编辑"
        EditorIntent.ANSWER -> "回答"
        EditorIntent.REWRITE -> "改写"
        EditorIntent.CONTINUE -> "续写"
        EditorIntent.TRANSLATE -> "翻译"
        EditorIntent.FORMAT -> "整理格式"
        EditorIntent.NO_CHANGE -> "不修改"
    }

    private fun templateIcon(template: SkillCreationTemplate): String = when (template.key) {
        "blank" -> "＋"
        "polish" -> "✨"
        "translate" -> "中↔EN"
        "summary" -> "≡"
        "reply" -> "↗"
        else -> "◆"
    }
}
