package io.ledgermall.core.command;

import java.util.List;

public record CreateReviewCommand(
        String orderNo,
        long orderItemId,
        int rating,
        String content,
        List<String> images,
        boolean anonymous) {
    public CreateReviewCommand {
        images = images == null ? List.of() : List.copyOf(images);
    }
}
