package com.jobtracker.backend.model;

import com.jobtracker.backend.enums.ApplicationStatus;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class UpdateApplicationRequest {

    // Same limits as CreateApplicationRequest; fields are optional on update.
    @Size(max = 255, message = "Company name must be at most 255 characters")
    private String companyName;

    @Size(max = 255, message = "Role must be at most 255 characters")
    private String role;

    @Size(max = 2048, message = "Job URL must be at most 2048 characters")
    private String jobUrl;

    @Size(max = 10000, message = "Notes must be at most 10,000 characters")
    private String notes;

    private ApplicationStatus status;
}
