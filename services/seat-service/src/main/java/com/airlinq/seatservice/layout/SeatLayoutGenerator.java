package com.airlinq.seatservice.layout;

import com.airlinq.seatservice.enums.SeatType;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Expands cabin sections into individual seats. Pure function: no Spring state, no I/O.
 *
 * Seat type comes from position: the outermost letter of the row is WINDOW, a letter next to
 * an aisle ('-') is AISLE, everything else is MIDDLE.
 */
@Component
public class SeatLayoutGenerator {
    /** Letters A-K without I (airlines skip I to avoid confusion with 1), groups split by '-'. */
    private static final Pattern LAYOUT = Pattern.compile("^[A-HJK]+(-[A-HJK]+){0,3}$");
    public static final int MAX_ROW = 99;

    public List<GeneratedSeat> generate(List<CabinSection> sections) {
        if (sections == null || sections.isEmpty()) throw new IllegalArgumentException("AT_LEAST_ONE_SECTION_REQUIRED");
        validateNoOverlap(sections);

        List<GeneratedSeat> seats = new ArrayList<>();
        for (CabinSection section : sections) {
            validate(section);
            String[] groups = section.layout().split("-");
            for (int row = section.firstRow(); row <= section.lastRow(); row++) {
                boolean legroom = section.extraLegroomRows() != null && section.extraLegroomRows().contains(row);
                for (int g = 0; g < groups.length; g++) {
                    String group = groups[g];
                    for (int i = 0; i < group.length(); i++) {
                        String letter = String.valueOf(group.charAt(i));
                        seats.add(new GeneratedSeat(row + letter, row, letter, section.cabinClass(),
                                seatType(g, groups.length, i, group.length()), legroom));
                    }
                }
            }
        }
        seats.sort(Comparator.comparingInt(GeneratedSeat::rowNumber).thenComparing(GeneratedSeat::columnLetter));
        return seats;
    }

    static SeatType seatType(int groupIndex, int groupCount, int indexInGroup, int groupLength) {
        boolean firstOfRow = groupIndex == 0 && indexInGroup == 0;
        boolean lastOfRow = groupIndex == groupCount - 1 && indexInGroup == groupLength - 1;
        if (firstOfRow || lastOfRow) return SeatType.WINDOW;
        if (indexInGroup == 0 || indexInGroup == groupLength - 1) return SeatType.AISLE;
        return SeatType.MIDDLE;
    }

    private static void validate(CabinSection section) {
        if (section.cabinClass() == null) throw new IllegalArgumentException("CABIN_CLASS_REQUIRED");
        if (section.firstRow() < 1 || section.lastRow() > MAX_ROW || section.firstRow() > section.lastRow()) {
            throw new IllegalArgumentException("INVALID_ROW_RANGE");
        }
        String layout = section.layout() == null ? "" : section.layout().toUpperCase();
        if (!LAYOUT.matcher(layout).matches() || !layout.equals(section.layout())) {
            throw new IllegalArgumentException("INVALID_LAYOUT");
        }
        Set<Character> letters = new HashSet<>();
        for (char c : layout.replace("-", "").toCharArray()) {
            if (!letters.add(c)) throw new IllegalArgumentException("DUPLICATE_SEAT_LETTER");
        }
        if (section.extraLegroomRows() != null && section.extraLegroomRows().stream()
                .anyMatch(row -> row < section.firstRow() || row > section.lastRow())) {
            throw new IllegalArgumentException("EXTRA_LEGROOM_ROW_OUTSIDE_SECTION");
        }
    }

    private static void validateNoOverlap(List<CabinSection> sections) {
        List<CabinSection> sorted = sections.stream().sorted(Comparator.comparingInt(CabinSection::firstRow)).toList();
        for (int i = 1; i < sorted.size(); i++) {
            if (sorted.get(i).firstRow() <= sorted.get(i - 1).lastRow()) throw new IllegalArgumentException("OVERLAPPING_ROWS");
        }
    }
}
