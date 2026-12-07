package com.airlinq.airlineservice.service.impl;

import com.airlinq.airlineservice.client.dto.UserResponse;
import com.airlinq.airlineservice.config.UserLookupService;
import com.airlinq.airlineservice.dto.request.CreateAirlineRequest;
import com.airlinq.airlineservice.dto.request.StatusUpdateRequest;
import com.airlinq.airlineservice.dto.request.UpdateAirlineRequest;
import com.airlinq.airlineservice.dto.response.AirlineResponse;
import com.airlinq.airlineservice.dto.response.AirlineSummaryResponse;
import com.airlinq.airlineservice.entity.Airline;
import com.airlinq.airlineservice.enums.AirlineStatus;
import com.airlinq.airlineservice.exception.*;
import com.airlinq.airlineservice.repository.AirlineRepository;
import com.airlinq.airlineservice.service.AirlineService;
import com.airlinq.airlineservice.util.CurrentUser;
import jakarta.transaction.Transactional;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;

@Service
public class AirlineServiceImpl implements AirlineService {

    private final AirlineRepository airlineRepository;
    private final UserLookupService userLookupService;
    private final CurrentUser currentUser;

    public AirlineServiceImpl(AirlineRepository airlineRepository, UserLookupService userLookupService, CurrentUser currentUser) {
        this.airlineRepository = airlineRepository;
        this.userLookupService = userLookupService;
        this.currentUser = currentUser;
    }

    @Override
    @Transactional
    public AirlineResponse create(CreateAirlineRequest request) {
        Long ownerId = currentUser.id();
        assertAuthenticatedUser(ownerId);
        assertAirlineOwner(ownerId);

        if (airlineRepository.existsByOwnerId(ownerId)) {
            throw new DuplicateResourceException("AIRLINE_ALREADY_EXISTS_FOR_OWNER");
        }

        if (airlineRepository.existsByCode(request.getCode().toUpperCase())) {
            throw new DuplicateResourceException("AIRLINE_CODE_EXISTS");
        }

        Airline airline = new Airline();
        airline.setName(request.getName());
        airline.setCode(request.getCode().toUpperCase());
        airline.setIcaoCode(request.getIcaoCode() != null ? request.getIcaoCode().toUpperCase() : null);
        airline.setOwnerId(ownerId);
        airline.setLogoUrl(request.getLogoUrl());
        airline.setContactEmail(request.getContactEmail());
        airline.setContactPhone(request.getContactPhone());
        airline.setCountryCode(request.getCountryCode().toUpperCase());
        airline.setDescription(request.getDescription());
        airline.setStatus(AirlineStatus.PENDING);

        Airline saved = airlineRepository.save(airline);
        return toResponse(saved);
    }

    @Override
    public AirlineResponse getById(Long id) {
        Airline airline = airlineRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("AIRLINE_NOT_FOUND"));
        return toResponse(airline);
    }

    @Override
    public AirlineResponse getOwnAirline() {
        Long ownerId = currentUser.id();
        AirlinesGuard.requireOwner(ownerId);
        Airline airline = findOwnAirline(ownerId);
        return toResponse(airline);
    }

    @Override
    @Transactional
    public AirlineResponse update(UpdateAirlineRequest request) {
        Long ownerId = currentUser.id();
        AirlinesGuard.requireOwner(ownerId);
        Airline airline = findOwnAirline(ownerId);

        airline.setName(request.getName());
        airline.setContactEmail(request.getContactEmail());
        airline.setContactPhone(request.getContactPhone());
        airline.setCountryCode(request.getCountryCode() != null ? request.getCountryCode().toUpperCase() : airline.getCountryCode());
        airline.setLogoUrl(request.getLogoUrl());
        airline.setDescription(request.getDescription());

        return toResponse(airlineRepository.save(airline));
    }

    @Override
    @Transactional
    public void delete(Long id) {
        requireAdmin();
        Airline airline = airlineRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("AIRLINE_NOT_FOUND"));

        if (!airline.getAircrafts().isEmpty()) {
            throw new DuplicateResourceException("AIRLINE_HAS_AIRCRAFT");
        }

        airlineRepository.delete(airline);
    }

    @Override
    @Transactional
    public AirlineResponse approve(Long id, StatusUpdateRequest request) {
        return changeStatus(id, AirlineStatus.APPROVED, request);
    }

    @Override
    @Transactional
    public AirlineResponse suspend(Long id, StatusUpdateRequest request) {
        return changeStatus(id, AirlineStatus.SUSPENDED, request);
    }

    @Override
    @Transactional
    public AirlineResponse ban(Long id, StatusUpdateRequest request) {
        return changeStatus(id, AirlineStatus.BANNED, request);
    }

    @Override
    public List<AirlineSummaryResponse> getAllForAdmin() {
        requireAdmin();
        return airlineRepository.findAll().stream()
                .map(this::toSummaryResponse)
                .toList();
    }

    @Override
    public List<AirlineSummaryResponse> getApprovedDropdown() {
        return airlineRepository.findByStatus(AirlineStatus.APPROVED).stream()
                .map(this::toSummaryResponse)
                .toList();
    }

    private AirlineResponse changeStatus(Long id, AirlineStatus targetStatus, StatusUpdateRequest request) {
        requireAdmin();

        Airline airline = airlineRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("AIRLINE_NOT_FOUND"));

        if (!airline.getStatus().canTransitionTo(targetStatus)) {
            throw new InvalidStateTransitionException(airline.getStatus(), targetStatus);
        }

        if (request == null || request.getReason() == null || request.getReason().isBlank()) {
            if (targetStatus == AirlineStatus.SUSPENDED || targetStatus == AirlineStatus.BANNED) {
                throw new IllegalArgumentException("Reason is required for suspension or ban");
            }
        }

        airline.setStatus(targetStatus);
        airline.setStatusReason(request != null ? request.getReason() : null);
        airline.setStatusChangedBy(currentUser.id());
        if (targetStatus == AirlineStatus.APPROVED) {
            airline.setApprovedBy(currentUser.id());
        }
        airline.setStatusChangedAt(LocalDateTime.now());

        return toResponse(airlineRepository.save(airline));
    }

    private void assertAuthenticatedUser(Long ownerId) {
        if (ownerId == null) {
            throw new AccessDeniedException("AUTHENTICATION_REQUIRED");
        }
    }

    private void assertAirlineOwner(Long ownerId) {
        try {
            UserResponse user = userLookupService.getUserById(ownerId).get();
            if (user == null || user.getRole() == null || !"AIRLINE_OWNER".equals(user.getRole())) {
                throw new AccessDeniedException("USER_NOT_AIRLINE_OWNER");
            }
        } catch (Exception e) {
            if (e instanceof AccessDeniedException) {
                throw (AccessDeniedException) e;
            }
            throw new RemoteServiceException("USER_SERVICE_UNAVAILABLE");
        }
    }

    private void requireAdmin() {
        if (!currentUser.isAdmin()) {
            throw new AccessDeniedException("ACCESS_DENIED");
        }
    }

    private Airline findOwnAirline(Long ownerId) {
        return airlineRepository.findByOwnerId(ownerId)
                .orElseThrow(() -> new ResourceNotFoundException("AIRLINE_NOT_FOUND"));
    }

    private AirlineResponse toResponse(Airline airline) {
        return AirlineResponse.builder()
                .id(airline.getId())
                .name(airline.getName())
                .code(airline.getCode())
                .icaoCode(airline.getIcaoCode())
                .ownerId(airline.getOwnerId())
                .logoUrl(airline.getLogoUrl())
                .contactEmail(airline.getContactEmail())
                .contactPhone(airline.getContactPhone())
                .countryCode(airline.getCountryCode())
                .description(airline.getDescription())
                .status(airline.getStatus())
                .statusReason(airline.getStatusReason())
                .approvedBy(airline.getApprovedBy())
                .statusChangedBy(airline.getStatusChangedBy())
                .statusChangedAt(airline.getStatusChangedAt())
                .aircraftCount((long) airline.getAircrafts().size())
                .createdAt(airline.getCreatedAt())
                .updatedAt(airline.getUpdatedAt())
                .build();
    }

    private AirlineSummaryResponse toSummaryResponse(Airline airline) {
        return AirlineSummaryResponse.builder()
                .id(airline.getId())
                .name(airline.getName())
                .code(airline.getCode())
                .icaoCode(airline.getIcaoCode())
                .logoUrl(airline.getLogoUrl())
                .status(airline.getStatus())
                .ownerId(airline.getOwnerId())
                .aircraftCount((long) airline.getAircrafts().size())
                .createdAt(airline.getCreatedAt())
                .build();
    }

    private static final class AirlinesGuard {
        static void requireOwner(Long ownerId) {
            if (ownerId == null) {
                throw new AccessDeniedException("AUTHENTICATION_REQUIRED");
            }
        }
    }
}
