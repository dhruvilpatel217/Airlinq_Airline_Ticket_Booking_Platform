package com.airlinq.pricingservice.dto.response;

import lombok.Builder;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
@Builder
public class BaggagePolicyResponse {
    private Long id;
    private Long fareId;
    private Integer cabinBagPieces;
    private Integer cabinBagMaxKg;
    private Integer checkedBagPieces;
    private Integer checkedBagMaxKg;
    private BigDecimal extraBagFee;
    private String notes;
    private Long version;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
