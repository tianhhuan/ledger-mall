package io.ledgermall.core.command;

public record SaveMemberAddressCommand(
        String receiverName,
        String receiverMobile,
        long provinceId,
        long cityId,
        long districtId,
        String detailAddress,
        String postalCode,
        boolean isDefault) {}
