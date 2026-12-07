package com.airlinq.locationservice.service.impl;

import com.airlinq.locationservice.dto.request.AirportRequest;
import com.airlinq.locationservice.dto.response.AirportResponse;
import com.airlinq.locationservice.dto.response.CitySummaryResponse;
import com.airlinq.locationservice.entities.Airport;
import com.airlinq.locationservice.entities.City;
import com.airlinq.locationservice.exception.DuplicateResourceException;
import com.airlinq.locationservice.exception.ResourceNotFoundException;
import com.airlinq.locationservice.repository.AirportRepository;
import com.airlinq.locationservice.repository.CityRepository;
import com.airlinq.locationservice.service.AirportService;
import jakarta.transaction.Transactional;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
@Transactional
public class AirportServiceImpl implements AirportService {

    private final AirportRepository airportRepository;
    private final CityRepository cityRepository;

    public AirportServiceImpl(
            AirportRepository airportRepository,
            CityRepository cityRepository
    ) {
        this.airportRepository = airportRepository;
        this.cityRepository = cityRepository;
    }

    @Override
    public AirportResponse create(AirportRequest request) {
        String iataCode = request.getIataCode().toUpperCase();

        if (airportRepository.existsByIataCode(iataCode)) {
            throw new DuplicateResourceException(
                    "Airport with IATA code already exists: " + iataCode
            );
        }

        City city = findCity(request.getCityId());
        Airport airport = new Airport();
        applyRequest(airport, request, city, iataCode);
        airport.setActive(true);

        return toResponse(airportRepository.save(airport));
    }

    @Override
    public AirportResponse update(Long id, AirportRequest request) {
        Airport airport = airportRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Airport not found with id: " + id
                ));

        String iataCode = request.getIataCode().toUpperCase();
        if (airportRepository.existsByIataCodeAndIdNot(iataCode, id)) {
            throw new DuplicateResourceException(
                    "Airport with IATA code already exists: " + iataCode
            );
        }

        City city = findCity(request.getCityId());
        applyRequest(airport, request, city, iataCode);

        return toResponse(airportRepository.save(airport));
    }

    @Override
    public AirportResponse getById(Long id) {
        Airport airport = airportRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Airport not found with id: " + id
                ));

        return toResponse(airport);
    }

    @Override
    public List<AirportResponse> getByCityId(Long cityId) {
        return airportRepository.findByCityIdAndActiveTrue(cityId)
                .stream()
                .map(this::toResponse)
                .toList();
    }

    @Override
    public void delete(Long id) {
        Airport airport = airportRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Airport not found with id: " + id
                ));

        airport.setActive(false);
        airportRepository.save(airport);
    }

    private City findCity(Long cityId) {
        return cityRepository.findById(cityId)
                .orElseThrow(() -> new ResourceNotFoundException(
                        "City not found with id: " + cityId
                ));
    }

    private void applyRequest(
            Airport airport,
            AirportRequest request,
            City city,
            String iataCode
    ) {
        airport.setName(request.getName());
        airport.setIataCode(iataCode);
        airport.setIcaoCode(request.getIcaoCode());
        airport.setCity(city);
        airport.setTimezone(request.getTimezone());
        airport.setLatitude(request.getLatitude());
        airport.setLongitude(request.getLongitude());
        airport.setTerminalCount(request.getTerminalCount());
    }

    private AirportResponse toResponse(Airport airport) {
        City city = airport.getCity();

        CitySummaryResponse cityResponse = CitySummaryResponse.builder()
                .id(city.getId())
                .name(city.getName())
                .cityCode(city.getCityCode())
                .countryName(city.getCountryName())
                .countryCode(city.getCountryCode())
                .build();

        return AirportResponse.builder()
                .id(airport.getId())
                .name(airport.getName())
                .iataCode(airport.getIataCode())
                .icaoCode(airport.getIcaoCode())
                .timezone(airport.getTimezone())
                .latitude(airport.getLatitude())
                .longitude(airport.getLongitude())
                .terminalCount(airport.getTerminalCount())
                .active(airport.isActive())
                .city(cityResponse)
                .createdAt(airport.getCreatedAt())
                .build();
    }
}
