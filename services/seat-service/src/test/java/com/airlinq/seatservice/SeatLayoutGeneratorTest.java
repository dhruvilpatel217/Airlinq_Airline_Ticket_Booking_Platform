package com.airlinq.seatservice;

import com.airlinq.seatservice.enums.CabinClass;
import com.airlinq.seatservice.enums.SeatType;
import com.airlinq.seatservice.layout.CabinSection;
import com.airlinq.seatservice.layout.GeneratedSeat;
import com.airlinq.seatservice.layout.SeatLayoutGenerator;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class SeatLayoutGeneratorTest {
    private final SeatLayoutGenerator generator = new SeatLayoutGenerator();

    private Map<String, GeneratedSeat> bySeatNumber(List<GeneratedSeat> seats) {
        return seats.stream().collect(Collectors.toMap(GeneratedSeat::getSeatNumber, seat -> seat));
    }

    @Test
    void narrowBodyThreeThreeGetsWindowMiddleAisle() {
        List<GeneratedSeat> seats = generator.generate(List.of(
                new CabinSection(CabinClass.ECONOMY, 1, 2, "ABC-DEF", Set.of())));
        Map<String, GeneratedSeat> seat = bySeatNumber(seats);

        assertEquals(12, seats.size());
        assertEquals(SeatType.WINDOW, seat.get("1A").getSeatType());
        assertEquals(SeatType.MIDDLE, seat.get("1B").getSeatType());
        assertEquals(SeatType.AISLE, seat.get("1C").getSeatType());
        assertEquals(SeatType.AISLE, seat.get("1D").getSeatType());
        assertEquals(SeatType.MIDDLE, seat.get("1E").getSeatType());
        assertEquals(SeatType.WINDOW, seat.get("1F").getSeatType());
    }

    @Test
    void wideBodyTwoFourTwoWithBusinessAndExtraLegroom() {
        List<GeneratedSeat> seats = generator.generate(List.of(
                new CabinSection(CabinClass.BUSINESS, 1, 2, "AB-HK", Set.of()),
                new CabinSection(CabinClass.ECONOMY, 10, 11, "AB-DEFG-HK", Set.of(10))));
        Map<String, GeneratedSeat> seat = bySeatNumber(seats);

        assertEquals(8 + 16, seats.size());
        assertEquals(SeatType.AISLE, seat.get("10D").getSeatType());
        assertEquals(SeatType.MIDDLE, seat.get("10E").getSeatType());
        assertEquals(SeatType.AISLE, seat.get("10G").getSeatType());
        assertEquals(SeatType.WINDOW, seat.get("10K").getSeatType());
        assertTrue(seat.get("10A").isExtraLegroom());
        assertFalse(seat.get("11A").isExtraLegroom());
        assertEquals(CabinClass.BUSINESS, seat.get("1A").getCabinClass());
        assertEquals("1A", seats.get(0).getSeatNumber());
    }

    @Test
    void rejectsLetterIDuplicatesLowercaseAndOverlaps() {
        assertThrows(IllegalArgumentException.class, () -> generator.generate(List.of(
                new CabinSection(CabinClass.ECONOMY, 1, 5, "ABC-DEI", null))));
        assertThrows(IllegalArgumentException.class, () -> generator.generate(List.of(
                new CabinSection(CabinClass.ECONOMY, 1, 5, "ABC-CDE", null))));
        assertThrows(IllegalArgumentException.class, () -> generator.generate(List.of(
                new CabinSection(CabinClass.ECONOMY, 1, 5, "abc-def", null))));
        IllegalArgumentException overlap = assertThrows(IllegalArgumentException.class, () -> generator.generate(List.of(
                new CabinSection(CabinClass.BUSINESS, 1, 5, "AB-CD", null),
                new CabinSection(CabinClass.ECONOMY, 5, 20, "ABC-DEF", null))));
        assertEquals("OVERLAPPING_ROWS", overlap.getMessage());
    }
}
