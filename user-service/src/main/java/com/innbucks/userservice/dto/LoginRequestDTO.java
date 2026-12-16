package com.innbucks.userservice.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
@Schema(
        name = "LoginRequest",
        description = "Login payload. Supply the account's `identifier` (either an email address or a phone number) " +
                "together with `password`. Tier-1 customers typically use their phone number; system users " +
                "(EVENT_ORGANIZER, MERCHANT_ADMIN) use their email."
)
public class LoginRequestDTO {

    @NotBlank(message = "Identifier is required")
    // TIC-183: an email is at most 254 characters; anything longer is no
    // account, and an unbounded value used to reach Redis as a key name.
    @Size(max = 254, message = "Identifier must be at most 254 characters")
    @Schema(
            description = "Email address OR phone number for the account. The server picks the matching lookup " +
                    "based on whether the value contains an `@`.",
            example = "jane@example.com",
            requiredMode = Schema.RequiredMode.REQUIRED
    )
    private String identifier;

    @NotBlank(message = "Password is required")
    // Every password we set is at most 72 characters; 128 leaves room and
    // stops a megabyte reaching the password hash.
    @Size(max = 128, message = "Password must be at most 128 characters")
    @Schema(
            description = "Account password.",
            example = "S3cret!",
            requiredMode = Schema.RequiredMode.REQUIRED
    )
    private String password;
}
