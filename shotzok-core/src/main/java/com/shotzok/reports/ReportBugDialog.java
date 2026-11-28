package com.shotzok.reports;

import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import io.papermc.paper.registry.data.dialog.input.SingleOptionDialogInput;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import net.kyori.adventure.text.event.ClickCallback;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

final class ReportBugDialog {
    private static final String TARGET = "submission_target";
    private static final String CATEGORY = "submission_category";
    private static final String DETAILS = "submission_details";
    private static final String EXPECTED = "submission_expected";
    private static final String EVIDENCE = "submission_evidence";

    private final ShotzokReportsPlugin module;

    ReportBugDialog(ShotzokReportsPlugin module) {
        this.module = module;
    }

    void open(Player player, SubmissionType type, String initialTarget) {
        List<ReportCategory> categories = module.categories(type);
        List<SingleOptionDialogInput.OptionEntry> options = new ArrayList<>();
        for (int index = 0; index < categories.size(); index++) {
            ReportCategory category = categories.get(index);
            options.add(SingleOptionDialogInput.OptionEntry.create(
                    category.id(), module.text(category.name()), index == 0));
        }

        List<DialogInput> inputs = new ArrayList<>();
        if (type == SubmissionType.REPORT) {
            inputs.add(DialogInput.text(TARGET, module.text(module.string("dialog.target-label", "Player name")))
                    .width(380).initial(initialTarget == null ? "" : initialTarget).maxLength(com.shotzok.core.PlayerNames.MAX_LENGTH).build());
        }
        inputs.add(DialogInput.singleOption(
                        CATEGORY,
                        module.text(module.string("dialog.category-label", "Category")),
                        options)
                .width(380).labelVisible(true).build());
        inputs.add(DialogInput.text(DETAILS, module.text(module.string("dialog.details-label", "What happened?")))
                .width(380).maxLength(500).build());
        if (type == SubmissionType.BUG) {
            inputs.add(DialogInput.text(EXPECTED, module.text(module.string("dialog.expected-label", "What did you expect?")))
                    .width(380).maxLength(300).build());
        }
        inputs.add(DialogInput.text(EVIDENCE, module.text(module.string("dialog.evidence-label", "Evidence link (optional)")))
                .width(380).maxLength(300).build());

        ActionButton submit = ActionButton.builder(module.text(module.string("dialog.submit", "&aSubmit")))
                .width(300)
                .action(DialogAction.customClick((response, audience) -> {
                    if (!(audience instanceof Player clicked)) return;
                    String details = value(response.getText(DETAILS));
                    if (type == SubmissionType.BUG) {
                        String expected = value(response.getText(EXPECTED));
                        if (!expected.isBlank()) details += "\nExpected: " + expected;
                    }
                    String target = type == SubmissionType.REPORT ? value(response.getText(TARGET)) : "";
                    String category = value(response.getText(CATEGORY));
                    String evidence = value(response.getText(EVIDENCE));
                    String finalDetails = details;
                    Bukkit.getScheduler().runTask(module.bukkitPlugin(), () -> module.submitFromDialog(
                            clicked, type, target, category, finalDetails, evidence));
                }, ClickCallback.Options.builder().uses(1).lifetime(Duration.ofMinutes(10)).build()))
                .build();

        player.showDialog(Dialog.create(factory -> factory.empty()
                .base(DialogBase.builder(module.text(module.string(
                                type == SubmissionType.REPORT ? "dialog.report-title" : "dialog.bug-title",
                                type == SubmissionType.REPORT ? "&cReport Player" : "&6Report Bug")))
                        .canCloseWithEscape(true)
                        .pause(false)
                        .afterAction(DialogBase.DialogAfterAction.CLOSE)
                        .inputs(inputs)
                        .build())
                .type(DialogType.multiAction(List.of(submit), null, 1))));
    }

    private String value(String value) {
        return value == null ? "" : value.trim();
    }
}
