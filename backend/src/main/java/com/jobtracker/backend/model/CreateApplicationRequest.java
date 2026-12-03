package com.jobtracker.backend.model;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDate;

@Getter
@Setter
public class CreateApplicationRequest {

    // Limits match the database columns (see db/migration), so oversized input
    // gets a 400 with a clear message instead of a database error.
    @NotBlank(message = "Company name is required")
    @Size(max = 255, message = "Company name must be at most 255 characters")
    private String companyName;

    @NotBlank(message = "Role is required")
    @Size(max = 255, message = "Role must be at most 255 characters")
    private String role;

    @Size(max = 2048, message = "Job URL must be at most 2048 characters")
    private String jobUrl;

    private LocalDate appliedDate;

    @Size(max = 10000, message = "Notes must be at most 10,000 characters")
    private String notes;
}