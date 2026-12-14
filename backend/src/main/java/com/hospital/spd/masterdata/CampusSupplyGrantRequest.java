package com.hospital.spd.masterdata;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;

public record CampusSupplyGrantRequest(
        @NotNull Long sourceWarehouseId, @NotNull Long sourceCampusId, @NotNull Long targetCampusId,
        @NotBlank String scope, Long targetDeptId, Long targetWarehouseId,
        @NotNull LocalDate validFrom, @NotNull LocalDate validUntil,
        @NotBlank @Size(max = 200) String approvalRef) {
}
