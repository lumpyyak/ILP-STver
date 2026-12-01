package de.campusshop.dispatch.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/**
 * The carrier block of an inbound manifest.
 */
public record CarrierDto(
        @NotBlank @Pattern(regexp = "[A-Za-z0-9-]{1,64}") String carrierId,
        String name,
        @NotBlank @Email String contactEmail) {
}
