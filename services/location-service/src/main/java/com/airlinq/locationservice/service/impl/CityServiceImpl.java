package com.airlinq.locationservice.service.impl;

import com.airlinq.locationservice.dto.request.CityRequest;
import com.airlinq.locationservice.dto.response.CityResponse;
import com.airlinq.locationservice.dto.response.PageResponse;
import com.airlinq.locationservice.entities.City;
import com.airlinq.locationservice.exception.DuplicateResourceException;
import com.airlinq.locationservice.exception.ResourceInUseException;
import com.airlinq.locationservice.exception.ResourceNotFoundException;
import com.airlinq.locationservice.repository.AirportRepository;
import com.airlinq.locationservice.repository.CityRepository;
import com.airlinq.locationservice.service.CityService;
import jakarta.transaction.Transactional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
@Transactional
public class CityServiceImpl implements CityService {

    private final CityRepository cityRepository;
    private final AirportRepository airportRepository;

    public CityServiceImpl(
	    CityRepository cityRepository,
	    AirportRepository airportRepository)
    {
	    this.cityRepository = cityRepository;
	    this.airportRepository = airportRepository;
    }

    @Override
	public CityResponse create(CityRequest request) {
	String cityCode = request.getCityCode().toUpperCase();

	if (cityRepository.existsByCityCode(cityCode)) {
			throw new DuplicateResourceException(
		    "City with code already exists: " + cityCode
	    );
	}

	City city = new City();
	city.setName(request.getName());
	city.setCityCode(cityCode);
	city.setCountryName(request.getCountryName());
	city.setCountryCode(request.getCountryCode().toUpperCase());
	city.setStateOrRegion(request.getStateOrRegion());
	city.setTimezone(request.getTimezone());
	city.setLatitude(request.getLatitude());
	city.setLongitude(request.getLongitude());
	city.setActive(true);

	City savedCity = cityRepository.save(city);

	return toResponse(savedCity);
    }

	@Override
	public CityResponse update(Long id, CityRequest request) {
		City city = cityRepository.findById(id)
				.orElseThrow(() -> new ResourceNotFoundException(
						"City not found with id: " + id
				));

		String cityCode = request.getCityCode().toUpperCase();
		if (cityRepository.existsByCityCodeAndIdNot(cityCode, id)) {
			throw new DuplicateResourceException(
					"City with code already exists: " + cityCode
			);
		}

		city.setName(request.getName());
		city.setCityCode(cityCode);
		city.setCountryName(request.getCountryName());
		city.setCountryCode(request.getCountryCode().toUpperCase());
		city.setStateOrRegion(request.getStateOrRegion());
		city.setTimezone(request.getTimezone());
		city.setLatitude(request.getLatitude());
		city.setLongitude(request.getLongitude());

		return toResponse(cityRepository.save(city));
	}

    @Override
    public CityResponse getById(Long id) {
	City city = cityRepository.findById(id)
				.orElseThrow(() -> new ResourceNotFoundException(
			"City not found with id: " + id
		));

	return toResponse(city);
    }

    @Override
    public PageResponse<CityResponse> getAll(Pageable pageable) {
	Page<City> cityPage = cityRepository.findAll(pageable);

	List<CityResponse> content = cityPage.getContent()
		.stream()
		.map(this::toResponse)
		.toList();

	return toPageResponse(cityPage, content);
    }

    @Override
    public PageResponse<CityResponse> getByCountry(
	    String countryCode,
	    Pageable pageable
    ) {
	Page<City> cityPage = cityRepository.findByCountryCodeIgnoreCase(
		countryCode,
		pageable
	);

	List<CityResponse> content = cityPage.getContent()
		.stream()
		.map(this::toResponse)
		.toList();

	return toPageResponse(cityPage, content);
    }

    @Override
    public boolean existsByCityCode(String cityCode) {
	return cityRepository.existsByCityCode(cityCode.toUpperCase());
    }

    @Override
    public void delete(Long id) {
	City city = cityRepository.findById(id)
				.orElseThrow(() -> new ResourceNotFoundException(
			"City not found with id: " + id
		));

	if (airportRepository.existsByCityId(id)) {
			throw new ResourceInUseException(
		    "City cannot be deleted while airports are associated with it"
	    );
	}

	city.setActive(false);
	cityRepository.save(city);
    }

    private CityResponse toResponse(City city) {
	return CityResponse.builder()
		.id(city.getId())
		.name(city.getName())
		.cityCode(city.getCityCode())
		.countryName(city.getCountryName())
		.countryCode(city.getCountryCode())
		.stateOrRegion(city.getStateOrRegion())
		.timezone(city.getTimezone())
		.latitude(city.getLatitude())
		.longitude(city.getLongitude())
		.active(city.isActive())
		.airportCount(airportRepository.countByCityId(city.getId()))
		.createdAt(city.getCreatedAt())
		.build();
    }

    private PageResponse<CityResponse> toPageResponse(
	    Page<City> cityPage,
	    List<CityResponse> content) 
    {
	return PageResponse.<CityResponse>builder()
		.content(content)
		.page(cityPage.getNumber())
		.size(cityPage.getSize())
		.totalElements(cityPage.getTotalElements())
		.totalPages(cityPage.getTotalPages())
		.last(cityPage.isLast())
		.build();
    }

}
