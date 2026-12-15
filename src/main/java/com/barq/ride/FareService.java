package com.barq.ride;

import com.barq.config.SettingsRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;

@Service
public class FareService {

    public record Price(BigDecimal suggested, BigDecimal min, BigDecimal max) {}

    private final JdbcTemplate jdbc;

    public FareService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Price price(SettingsRepository.Country country, int distanceMetres) {
        return jdbc.queryForObject("SELECT * FROM fare_rules WHERE country_code = ?", (rs, i) -> {
            int decimals = country.currencyDecimals();
            BigDecimal floor = rs.getBigDecimal("minimum_fare");
            BigDecimal km = BigDecimal.valueOf(distanceMetres).movePointLeft(3);
            BigDecimal suggested = rs.getBigDecimal("base_fare").add(rs.getBigDecimal("per_km").multiply(km))
                .max(floor).setScale(decimals, RoundingMode.HALF_UP);
            return new Price(suggested,
                suggested.multiply(rs.getBigDecimal("min_ratio")).max(floor).setScale(decimals, RoundingMode.HALF_UP),
                suggested.multiply(rs.getBigDecimal("max_ratio")).setScale(decimals, RoundingMode.HALF_UP));
        }, country.code());
    }
}
