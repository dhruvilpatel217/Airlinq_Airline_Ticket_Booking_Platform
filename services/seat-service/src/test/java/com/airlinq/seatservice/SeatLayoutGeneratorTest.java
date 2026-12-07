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
        return seats.stream().collect(Collectors.toMap(GeneratedSeat::seatNumber, seat -> seat));
    }

    @Test
    void narrowBodyThreeThreeGetsWindowMiddleAisle() {
        List<GeneratedSeat> seats = generator.generate(List.of(
                new CabinSection(CabinClass.ECONOMY, 1, 2, "ABC-DEF", Set.of())));
        Map<String, GeneratedSeat> seat = bySeatNumber(seats);

        assertEquals(12, seats.size());
        assertEquals(SeatType.WINDOW, seat.get("1A").seatType());
        assertEquals(SeatType.MIDDLE, seat.get("1B").seatType());
        assertEquals(SeatType.AISLE, seat.get("1C").seatType());
        assertEquals(SeatType.AISLE, seat.get("1D").seatType());
        assertEquals(SeatType.MIDDLE, seat.get("1E").seatType());
        assertEquals(SeatType.WINDOW, seat.get("1F").seatType());
    }

    @Test
    void wideBodyTwoFourTwoWithBusinessAndExtraLegroom() {
        List<GeneratedSeat> seats = generator.generate(List.of(
                new CabinSection(CabinClass.BUSINESS, 1, 2, "AB-HK", Set.of()),
                new CabinSection(CabinClass.ECONOMY, 10, 11, "AB-DEFG-HK", Set.of(10))));
        Map<String, GeneratedSeat> seat = bySeatNumber(seats);

        assertEquals(8 + 16, seats.size());
        assertEquals(SeatType.AISLE, seat.get("10D").seatType());   // first of middle block
        assertEquals(SeatType.MIDDLE, seat.get("10E").seatType());
        assertEquals(SeatType.AISLE, seat.get("10G").seatType());   // last of middle block
        assertEquals(SeatType.WINDOW, seat.get("10K").seatType());
        assertTrue(seat.get("10A").extraLegroom());
        assertFalse(seat.get("11A").extraLegroom());
        assertEquals(CabinClass.BUSINESS, seat.get("1A").cabinClass());
        assertEquals("1A", seats.get(0).seatNumber());               // sorted by row, then letter
    }

    @Test
    void rejectsLetterIDuplicatesLowercaseAndOverlaps() {
        assertThrows(IllegalArgumentException.class, () -> generator.generate(List.of(
                new CabinSection(CabinClass.ECONOMY, 1, 5, "ABC-DEI", null))));          // no seat "I"
        assertThrows(IllegalArgumentException.class, () -> generator.generate(List.of(
                new CabinSection(CabinClass.ECONOMY, 1, 5, "ABC-CDE", null))));          // duplicate C
        assertThrows(IllegalArgumentException.class, () -> generator.generate(List.of(
                new CabinSection(CabinClass.ECONOMY, 1, 5, "abc-def", null))));          // must be uppercase
        IllegalArgumentException overlap = assertThrows(IllegalArgumentException.class, () -> generator.generate(List.of(
                new CabinSection(CabinClass.BUSINESS, 1, 5, "AB-CD", null),
                new CabinSection(CabinClass.ECONOMY, 5, 20, "ABC-DEF", null))));
        assertEquals("OVERLAPPING_ROWS", overlap.getMessage());
    }
}
