package io.ledgermall.core.model;

import java.time.Instant;
import java.util.Objects;

public record MemberAddress(
        long id,
        String tenantId,
        long memberId,
        String receiverName,
        String receiverMobile,
        long provinceId,
        String provinceName,
        String provinceCode,
        long cityId,
        String cityName,
        String cityCode,
        long districtId,
        String districtName,
        String districtCode,
        String detailAddress,
        String postalCode,
        boolean isDefault,
        long version,
        Instant deletedAt,
        Instant createdAt,
        Instant updatedAt) {
    public MemberAddress {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(receiverName, "receiverName");
        Objects.requireNonNull(receiverMobile, "receiverMobile");
        Objects.requireNonNull(provinceName, "provinceName");
        Objects.requireNonNull(provinceCode, "provinceCode");
        Objects.requireNonNull(cityName, "cityName");
        Objects.requireNonNull(cityCode, "cityCode");
        Objects.requireNonNull(districtName, "districtName");
        Objects.requireNonNull(districtCode, "districtCode");
        Objects.requireNonNull(detailAddress, "detailAddress");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
    }

    public String fullAddress() {
        return provinceName + " " + cityName + " " + districtName + " " + detailAddress;
    }

    public String preferredRegionCode() {
        if (!districtCode.isBlank()) {
            return districtCode;
        }
        if (!cityCode.isBlank()) {
            return cityCode;
        }
        if (!provinceCode.isBlank()) {
            return provinceCode;
        }
        return Long.toUnsignedString(provinceId);
    }
}
