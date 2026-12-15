package com.phinix.middleware.orders;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

public record OrderRequest(
        @NotBlank @Size(max = 100) @Pattern(regexp = "[A-Za-z0-9._:-]+") String orderId,
        @NotBlank @Size(max = 20) String accession,
        @Min(1) @Max(20) Integer isolate,
        @Size(max = 20) String organismCode,
        @Valid Patient patient,
        LocalDateTime collectedAt,
        @Size(max = 20) String specimenType,
        @Size(max = 20) String bodySite,
        @NotEmpty @Size(max = 100) List<@NotNull @Valid Test> tests,
        UUID replyToQueryId) {
    public record Patient(@NotBlank @Size(max = 16) String patientId,
                          @Size(max = 40) String lastName, @Size(max = 40) String firstName,
                          LocalDate birthDate, @Size(max = 20) String sexCode) {}
    public record Test(@NotBlank @Size(max = 20) String testCode,
                       @Size(max = 17) String consumableSequence,
                       @Pattern(regexp = "[AR]") String priority) {}
}
