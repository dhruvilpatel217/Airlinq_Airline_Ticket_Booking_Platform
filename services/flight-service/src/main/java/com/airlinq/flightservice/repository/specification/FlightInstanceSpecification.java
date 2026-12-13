package com.airlinq.flightservice.repository.specification;

import com.airlinq.flightservice.entity.FlightInstance;
import com.airlinq.flightservice.enums.FlightInstanceStatus;
import org.springframework.data.jpa.domain.Specification;

import java.time.LocalDate;

public final class FlightInstanceSpecification {
    private FlightInstanceSpecification() {}

    public static Specification<FlightInstance> none() {
        return (root, query, cb) -> cb.conjunction();
    }

    public static Specification<FlightInstance> origin(Long id) {
        return id == null ? none() : (root, query, cb) -> cb.equal(root.get("originAirportId"), id);
    }
    public static Specification<FlightInstance> destination(Long id) {
        return id == null ? none() : (root, query, cb) -> cb.equal(root.get("destinationAirportId"), id);
    }
    public static Specification<FlightInstance> airline(Long id) {
        return id == null ? none() : (root, query, cb) -> cb.equal(root.get("airlineId"), id);
    }
    public static Specification<FlightInstance> status(FlightInstanceStatus status) {
        return status == null ? none() : (root, query, cb) -> cb.equal(root.get("status"), status);
    }
    public static Specification<FlightInstance> date(LocalDate date) {
        if (date == null) return none();
        return (root, query, cb) -> cb.equal(root.get("flightDate"), date);
    }
    public static Specification<FlightInstance> notCancelled() {
        return (root, query, cb) -> cb.notEqual(root.get("status"), FlightInstanceStatus.CANCELLED);
    }
}
