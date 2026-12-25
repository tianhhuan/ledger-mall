package io.ledgermall.core.model;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

public final class PickupModels {
    private PickupModels() {}

    public enum StoreStatus { ACTIVE, DISABLED }
    public enum StaffStatus { ACTIVE, DISABLED }
    public enum StaffRole { VERIFIER, MANAGER }

    public record BusinessHours(int dayOfWeek, String openTime, String closeTime, boolean closed) {
        public BusinessHours {
            Objects.requireNonNull(openTime, "openTime");
            Objects.requireNonNull(closeTime, "closeTime");
        }
    }

    public record StoreCommand(
            String storeNo,
            String name,
            String contactName,
            String contactMobile,
            String provinceName,
            String cityName,
            String districtName,
            String detailAddress,
            String regionCode,
            List<BusinessHours> businessHours,
            StoreStatus status) {
        public StoreCommand {
            businessHours = businessHours == null ? List.of() : List.copyOf(businessHours);
        }
    }

    public record StaffCommand(
            String staffNo,
            String name,
            String mobile,
            StaffRole roleCode,
            Long operatorId,
            StaffStatus status) {}

    public record Setting(boolean enabled, long version, Instant updatedAt) {}

    public record Staff(
            long id,
            String tenantId,
            long merchantId,
            long storeId,
            String staffNo,
            String name,
            String mobile,
            StaffRole roleCode,
            Long operatorId,
            StaffStatus status,
            long version,
            Instant createdAt,
            Instant updatedAt) {
        public Staff {
            Objects.requireNonNull(staffNo, "staffNo");
            Objects.requireNonNull(roleCode, "roleCode");
            Objects.requireNonNull(status, "status");
        }
    }

    public record Store(
            long id,
            String tenantId,
            long merchantId,
            String storeNo,
            String name,
            String contactName,
            String contactMobile,
            String provinceName,
            String cityName,
            String districtName,
            String detailAddress,
            String regionCode,
            List<BusinessHours> businessHours,
            StoreStatus status,
            long version,
            Instant createdAt,
            Instant updatedAt,
            List<Long> productSpuIds,
            List<Staff> staff) {
        public Store {
            Objects.requireNonNull(storeNo, "storeNo");
            businessHours = businessHours == null ? List.of() : List.copyOf(businessHours);
            productSpuIds = productSpuIds == null ? List.of() : List.copyOf(productSpuIds);
            staff = staff == null ? List.of() : List.copyOf(staff);
        }
    }

    public record StoreSnapshot(
            long storeId,
            String storeNo,
            long merchantId,
            String name,
            String contactName,
            String contactMobile,
            String provinceName,
            String cityName,
            String districtName,
            String detailAddress,
            String regionCode,
            List<BusinessHours> businessHours) {
        public StoreSnapshot {
            Objects.requireNonNull(storeNo, "storeNo");
            businessHours = businessHours == null ? List.of() : List.copyOf(businessHours);
        }
    }

    public record Options(boolean pickupEnabled, List<Store> stores) {
        public Options {
            stores = stores == null ? List.of() : List.copyOf(stores);
        }
    }
}
