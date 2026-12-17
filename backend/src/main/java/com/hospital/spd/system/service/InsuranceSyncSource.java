package com.hospital.spd.system.service;

import java.io.IOException;
import java.time.LocalDate;
import java.util.Optional;

/** A future authorized API adapter can supply the same dated workbook as the directory reader. */
public interface InsuranceSyncSource {
    record Input(String name, LocalDate date, byte[] bytes) {}
    Optional<Input> latest(String folder, LocalDate today) throws IOException;
    String rootDirectory();
}
