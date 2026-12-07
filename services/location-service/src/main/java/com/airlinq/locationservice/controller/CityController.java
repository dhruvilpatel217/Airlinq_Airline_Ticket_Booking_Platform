package com.airlinq.locationservice.controller;

import com.airlinq.locationservice.dto.request.CityRequest;
import com.airlinq.locationservice.dto.response.CityResponse;
import com.airlinq.locationservice.dto.response.PageResponse;
import com.airlinq.locationservice.service.CityService;
import jakarta.validation.Valid;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/cities")
public class CityController {

    private final CityService cityService;

    public CityController(CityService cityService) {
        this.cityService = cityService;
    }

    @PostMapping
    @PreAuthorize("hasRole('SYSTEM_ADMIN')")
    @ResponseStatus(HttpStatus.CREATED)
    public CityResponse create(@Valid @RequestBody CityRequest request) {
        return cityService.create(request);
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasRole('SYSTEM_ADMIN')")
    public CityResponse update(
            @PathVariable Long id,
            @Valid @RequestBody CityRequest request
    ) {
        return cityService.update(id, request);
    }

    @GetMapping("/{id}")
    public CityResponse getById(@PathVariable Long id) {
        return cityService.getById(id);
    }

    @GetMapping("/all")
    public PageResponse<CityResponse> getAll(
            @PageableDefault(size = 20, sort = "name") Pageable pageable) 
    {
        return cityService.getAll(pageable);
    }

    @GetMapping("/country/{countryCode}")
    public PageResponse<CityResponse> getByCountry(
            @PathVariable String countryCode,
            @PageableDefault(size = 20, sort = "name") Pageable pageable) 
    {
        return cityService.getByCountry(countryCode, pageable);
    }

    @GetMapping("/exists/{cityCode}")
    public CityExistsResponse existsByCityCode(@PathVariable String cityCode) {
        return new CityExistsResponse(
                cityCode,
                cityService.existsByCityCode(cityCode)
        );
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasRole('SYSTEM_ADMIN')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable Long id) 
    {
        cityService.delete(id);
    }

    public record CityExistsResponse(String cityCode, boolean exists) {
    }
}
