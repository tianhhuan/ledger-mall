package io.ledgermall.extension;

import io.ledgermall.core.model.Member;
import io.ledgermall.core.model.PageResult;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;

final class MallJson {
    private static final DateTimeFormatter UTC_MILLIS =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSX").withZone(ZoneOffset.UTC);

    private MallJson() {}

    static JsonObject member(Member member) {
        var json = new JsonObject()
                .put("id", Long.toUnsignedString(member.id()))
                .put("tenantId", member.tenantId())
                .put("memberNo", member.memberNo())
                .put("mobile", member.mobile())
                .put("nickname", member.nickname())
                .put("status", member.status().name())
                .put("registerChannel", member.registerChannel().name())
                .put("tokenVersion", member.tokenVersion())
                .put("version", member.version())
                .put("createdAt", utc(member.createdAt()))
                .put("updatedAt", utc(member.updatedAt()));
        if (member.avatarUrl() != null) {
            json.put("avatarUrl", member.avatarUrl());
        }
        if (member.ledgerAccountNo() != null) {
            json.put("ledgerAccountNo", member.ledgerAccountNo());
        }
        if (member.lastLoginAt() != null) {
            json.put("lastLoginAt", utc(member.lastLoginAt()));
        }
        return json;
    }

    static JsonObject memberPage(PageResult<Member> page) {
        var items = new JsonArray();
        for (Member member : page.items()) {
            items.add(member(member));
        }
        return new JsonObject()
                .put("items", items)
                .put("total", page.total())
                .put("page", page.page())
                .put("pageSize", page.pageSize());
    }

    static String utc(Instant instant) {
        return UTC_MILLIS.format(instant.truncatedTo(ChronoUnit.MILLIS));
    }
}
