package io.ledgermall.core.service;

import io.ledgermall.core.model.PickupModels;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import java.util.ArrayList;
import java.util.List;

/** Shared JSON request parsers for admin and merchant pickup endpoints. */
public final class PickupRequests {
    private PickupRequests() {}

    public static PickupModels.StoreCommand parseStoreCommand(JsonObject body) {
        JsonObject b = body == null ? new JsonObject() : body;
        return new PickupModels.StoreCommand(
                b.getString("storeNo"),
                b.getString("name"),
                b.getString("contactName"),
                b.getString("contactMobile"),
                b.getString("provinceName"),
                b.getString("cityName"),
                b.getString("districtName"),
                b.getString("detailAddress"),
                b.getString("regionCode"),
                parseHours(b.getJsonArray("businessHours")),
                parseStoreStatus(b.getString("status")));
    }

    public static PickupModels.StaffCommand parseStaffCommand(JsonObject body) {
        JsonObject b = body == null ? new JsonObject() : body;
        return new PickupModels.StaffCommand(
                b.getString("staffNo"),
                b.getString("name"),
                b.getString("mobile"),
                parseStaffRole(b.getString("roleCode")),
                parseOptionalPositiveLong(b.getValue("operatorId"), "operatorId"),
                parseStaffStatus(b.getString("status")));
    }

    public static List<PickupModels.BusinessHours> parseHours(JsonArray raw) {
        if (raw == null) {
            return List.of();
        }
        List<PickupModels.BusinessHours> out = new ArrayList<>(raw.size());
        for (int i = 0; i < raw.size(); i++) {
            JsonObject o = raw.getJsonObject(i);
            if (o == null) {
                out.add(null);
                continue;
            }
            out.add(new PickupModels.BusinessHours(
                    o.getInteger("dayOfWeek", 0),
                    o.getString("openTime", ""),
                    o.getString("closeTime", ""),
                    Boolean.TRUE.equals(o.getBoolean("closed"))));
        }
        return out;
    }

    public static PickupModels.StoreStatus parseStoreStatus(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return PickupModels.StoreStatus.valueOf(raw.strip().toUpperCase());
    }

    public static PickupModels.StaffStatus parseStaffStatus(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return PickupModels.StaffStatus.valueOf(raw.strip().toUpperCase());
    }

    public static PickupModels.StaffRole parseStaffRole(String raw) {
        if (raw == null || raw.isBlank()) {
            return PickupModels.StaffRole.VERIFIER;
        }
        return PickupModels.StaffRole.valueOf(raw.strip().toUpperCase());
    }

    private static Long parseOptionalPositiveLong(Object value, String field) {
        if (value == null) {
            return null;
        }
        long parsed;
        try {
            parsed = value instanceof Number n ? n.longValue() : Long.parseLong(String.valueOf(value));
        } catch (RuntimeException bad) {
            throw new io.ledgermall.core.error.MallException(
                    io.ledgermall.core.error.MallErrorCode.INVALID_ARGUMENT, field,
                    "Invalid " + field + ": " + value);
        }
        if (parsed <= 0L) {
            throw new io.ledgermall.core.error.MallException(
                    io.ledgermall.core.error.MallErrorCode.INVALID_ARGUMENT, field,
                    field + " must be positive");
        }
        return parsed;
    }
}
