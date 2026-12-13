package com.airlinq.seatservice.layout;

import com.airlinq.seatservice.enums.CabinClass;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.util.Set;

@Getter
@AllArgsConstructor
public class CabinSection {
    private final CabinClass cabinClass;
    private final int firstRow;
    private final int lastRow;
    private final String layout;
    private final Set<Integer> extraLegroomRows;
}
