package com.airlinq.seatservice.layout;

import com.airlinq.seatservice.enums.CabinClass;

import java.util.Set;

/**
 * One block of identical rows, e.g. rows 1-5, BUSINESS, layout "AB-CD".
 *
 * @param layout seat letters per row; '-' marks an aisle. "ABC-DEF" = 3 + 3 narrow-body,
 *               "AB-DEFG-HK" = 2-4-2 wide-body.
 */
public record CabinSection(CabinClass cabinClass, int firstRow, int lastRow, String layout, Set<Integer> extraLegroomRows) {
}
