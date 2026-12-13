package com.airlinq.seatservice.layout;

import com.airlinq.seatservice.enums.SeatType;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

@Component
public class SeatLayoutGenerator {
    private static final Pattern LAYOUT = Pattern.compile("^[A-HJK]+(-[A-HJK]+){0,3}$");
    public static final int MAX_ROW = 99;

    public List<GeneratedSeat> generate(List<CabinSection> sections) {
        if (sections == null || sections.isEmpty()) throw new IllegalArgumentException("AT_LEAST_ONE_SECTION_REQUIRED");
        validateNoOverlap(sections);

        List<GeneratedSeat> seats = new ArrayList<>();
        for (CabinSection section : sections) {
            validate(section);
            String[] groups = section.getLayout().split("-");
            for (int row = section.getFirstRow(); row <= section.getLastRow(); row++) {
                boolean legroom = section.getExtraLegroomRows() != null && section.getExtraLegroomRows().contains(row);
                for (int g = 0; g < groups.length; g++) {
                    String group = groups[g];
                    for (int i = 0; i < group.length(); i++) {
                        String letter = String.valueOf(group.charAt(i));
                        seats.add(new GeneratedSeat(row + letter, row, letter, section.getCabinClass(),
                                seatType(g, groups.length, i, group.length()), legroom));
                    }
                }
            }
        }
        seats.sort(Comparator.comparingInt(GeneratedSeat::getRowNumber).thenComparing(GeneratedSeat::getColumnLetter));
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
        if (section.getCabinClass() == null) throw new IllegalArgumentException("CABIN_CLASS_REQUIRED");
        if (section.getFirstRow() < 1 || section.getLastRow() > MAX_ROW || section.getFirstRow() > section.getLastRow()) {
            throw new IllegalArgumentException("INVALID_ROW_RANGE");
        }
        String layout = section.getLayout() == null ? "" : section.getLayout().toUpperCase();
        if (!LAYOUT.matcher(layout).matches() || !layout.equals(section.getLayout())) {
            throw new IllegalArgumentException("INVALID_LAYOUT");
        }
        Set<Character> letters = new HashSet<>();
        for (char c : layout.replace("-", "").toCharArray()) {
            if (!letters.add(c)) throw new IllegalArgumentException("DUPLICATE_SEAT_LETTER");
        }
        if (section.getExtraLegroomRows() != null && section.getExtraLegroomRows().stream()
                .anyMatch(row -> row < section.getFirstRow() || row > section.getLastRow())) {
            throw new IllegalArgumentException("EXTRA_LEGROOM_ROW_OUTSIDE_SECTION");
        }
    }

    private static void validateNoOverlap(List<CabinSection> sections) {
        List<CabinSection> sorted = sections.stream().sorted(Comparator.comparingInt(CabinSection::getFirstRow)).toList();
        for (int i = 1; i < sorted.size(); i++) {
            if (sorted.get(i).getFirstRow() <= sorted.get(i - 1).getLastRow()) throw new IllegalArgumentException("OVERLAPPING_ROWS");
        }
    }
}
