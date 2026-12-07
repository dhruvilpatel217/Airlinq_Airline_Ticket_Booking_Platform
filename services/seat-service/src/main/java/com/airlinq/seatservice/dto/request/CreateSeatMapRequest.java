package com.airlinq.seatservice.dto.request;

import com.airlinq.seatservice.enums.CabinClass;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.List;
import java.util.Set;

@Data
public class CreateSeatMapRequest {
    @NotNull
    private Long aircraftId;

    @NotBlank
    @Size(max = 100)
    private String name;

    @NotEmpty
    @Size(max = 10)
    @Valid
    private List<Section> sections;

    @Data
    public static class Section {
        @NotNull
        private CabinClass cabinClass;
        @NotNull @Min(1) @Max(99)
        private Integer firstRow;
        @NotNull @Min(1) @Max(99)
        private Integer lastRow;
        /** e.g. "ABC-DEF" (3-3) or "AB-DEFG-HK" (2-4-2); '-' is an aisle. */
        @NotBlank
        @Size(max = 13)
        private String layout;
        private Set<Integer> extraLegroomRows;
    }
}
