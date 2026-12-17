package com.hospital.spd.system.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class InsuranceSyncTest {
    @Test void scheduledAtMostOnceOnConfiguredDay() {
        var config = new HashMap<String,Object>(Map.of("enabled",1,"frequency","daily","runTime","02:00"));
        var monday = LocalDateTime.of(2026,6,1,2,0);
        assertThat(InsuranceSyncService.due(config,monday.minusMinutes(1))).isFalse();
        assertThat(InsuranceSyncService.due(config,monday)).isTrue();
        config.put("lastScheduled","2026-06-01");
        assertThat(InsuranceSyncService.due(config,monday.plusHours(1))).isFalse();
        config.put("frequency","weekly");
        assertThat(InsuranceSyncService.due(config,monday.plusDays(1))).isFalse();
        assertThat(InsuranceSyncService.due(config,monday.plusWeeks(1))).isTrue();
        config.put("frequency","monthly");
        assertThat(InsuranceSyncService.due(config,monday.plusWeeks(1))).isFalse();
        assertThat(InsuranceSyncService.due(config,monday.plusMonths(1))).isTrue();
        config.put("enabled",0);
        assertThat(InsuranceSyncService.due(config,monday.plusMonths(1))).isFalse();
    }

    @Test void directoryOnlyUsesDatedRegularFiles(@TempDir Path root) throws Exception {
        var reader = new InsuranceDirectorySource(root.toString());
        var today = LocalDate.of(2026,6,1);
        assertThatThrownBy(() -> reader.latest("../elsewhere",today)).hasMessageContaining("子目录");
        Files.writeString(root.resolve("~$copy.xlsx"),"ignore");
        assertThat(reader.latest("",today)).isEmpty();
        Files.writeString(root.resolve("2026-05-31_new.xlsx"),"new");
        Files.writeString(root.resolve("2025-01-01_old.xlsx"),"old");
        assertThat(reader.latest("",today).orElseThrow().name()).isEqualTo("2026-05-31_new.xlsx");
        Files.writeString(root.resolve("2026-05-31_copy.xlsx"),"other");
        assertThatThrownBy(() -> reader.latest("",today)).hasMessageContaining("多个文件");
    }
}
