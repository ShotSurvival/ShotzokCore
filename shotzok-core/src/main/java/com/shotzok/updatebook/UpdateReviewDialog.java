package com.shotzok.updatebook;

import com.shotzok.core.text.ConfigText;
import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import io.papermc.paper.registry.data.dialog.input.TextDialogInput;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.kyori.adventure.text.event.ClickCallback;
import org.bukkit.entity.Player;

/**
 * The Paper dialog for a review: a multi-line text box and, when ratings are
 * asked, a 1-5 slider. Only opened for players the shared client-support rule
 * ({@code ShotzokCorePlugin#shouldUseDialog}) allows; everyone else gets the
 * chat prompt in {@link UpdateBookReviews}.
 */
final class UpdateReviewDialog {
    private static final String TEXT = "update_review_text";
    private static final String RATING = "update_review_rating";

    private final UpdateBookReviews reviews;

    UpdateReviewDialog(UpdateBookReviews reviews) {
        this.reviews = reviews;
    }

    void open(Player player, UpdateBookSettings settings, String initialText) {
        UpdateReviewSettings review = settings.reviews();
        UpdateReviewSettings.Dialog labels = review.dialog();
        String edition = settings.edition();
        Map<String, String> values = Map.of("player", player.getName(), "edition", edition,
                "min", String.valueOf(review.minLength()),
                "max", String.valueOf(review.maxLength()));

        List<DialogInput> inputs = new ArrayList<>();
        inputs.add(DialogInput.text(TEXT, ConfigText.parse(labels.reviewLabel(), values))
                .width(380)
                .initial(initialText == null ? "" : initialText)
                .maxLength(review.maxLength())
                .multiline(TextDialogInput.MultilineOptions.create(8, 120))
                .build());
        if (review.askRating()) {
            inputs.add(DialogInput.numberRange(RATING,
                            ConfigText.parse(labels.ratingLabel(), values), 1f, 5f)
                    .width(380)
                    .step(1f)
                    .initial(5f)
                    .build());
        }

        ClickCallback.Options once = ClickCallback.Options.builder()
                .uses(1).lifetime(Duration.ofMinutes(10)).build();
        ActionButton submit = ActionButton.builder(ConfigText.parse(labels.submit(), values))
                .width(150)
                .action(DialogAction.customClick((response, audience) -> {
                    if (!(audience instanceof Player clicked)) {
                        return;
                    }
                    String text = response.getText(TEXT);
                    int rating = review.askRating()
                            ? UpdateReviewPolicy.rating(response.getFloat(RATING))
                            : UpdateReview.NO_RATING;
                    reviews.onMain(() -> reviews.submit(clicked, edition, text, rating, true));
                }, once))
                .build();
        ActionButton cancel = ActionButton.builder(ConfigText.parse(labels.cancel(), values))
                .width(150)
                .action(DialogAction.customClick((response, audience) -> {
                    if (audience instanceof Player clicked) {
                        reviews.onMain(() -> reviews.cancelled(clicked));
                    }
                }, once))
                .build();

        List<DialogBody> body = labels.body().isBlank()
                ? List.of()
                : List.of(DialogBody.plainMessage(ConfigText.parse(labels.body(), values)));
        player.showDialog(Dialog.create(factory -> factory.empty()
                .base(DialogBase.builder(ConfigText.parse(labels.title(), values))
                        .canCloseWithEscape(true)
                        .pause(false)
                        .afterAction(DialogBase.DialogAfterAction.CLOSE)
                        .body(body)
                        .inputs(inputs)
                        .build())
                .type(DialogType.multiAction(List.of(submit, cancel), null, 2))));
    }
}
