package rw.tjo.api.location;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.CommandLineRunner;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.io.InputStream;

@Component
public class LocationSeeder implements CommandLineRunner {
    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    public LocationSeeder(JdbcTemplate jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    @Override
    public void run(String... args) throws Exception {
        try (InputStream input = new ClassPathResource("rwanda_locations.json").getInputStream()) {
            JsonNode provinces = objectMapper.readTree(input).path("provinces");
            for (JsonNode province : provinces) {
                String provinceName = province.path("name").asText();
                String provinceCode = provinceName.toUpperCase().replaceAll("[^A-Z0-9]+", "_");
                jdbc.update("INSERT INTO provinces(code,name) VALUES(?,?) "
                                + "ON DUPLICATE KEY UPDATE code=VALUES(code)",
                        provinceCode, provinceName);
                long provinceId = id("SELECT id FROM provinces WHERE name=?", provinceName);
                for (JsonNode district : province.path("districts")) {
                    String districtName = district.path("name").asText();
                    jdbc.update("INSERT INTO districts(province_id,name) VALUES(?,?) "
                                    + "ON DUPLICATE KEY UPDATE name=VALUES(name)",
                            provinceId, districtName);
                    long districtId = id("SELECT id FROM districts "
                            + "WHERE province_id=? AND name=?", provinceId, districtName);
                    for (JsonNode sector : district.path("sectors")) {
                        String sectorName = sector.asText();
                        jdbc.update("INSERT INTO sectors(district_id,name) VALUES(?,?) "
                                        + "ON DUPLICATE KEY UPDATE name=VALUES(name)",
                                districtId, sectorName);
                    }
                }
            }
        }
    }

    private long id(String sql, Object... args) {
        Long result = jdbc.queryForObject(sql, Long.class, args);
        if (result == null) throw new IllegalStateException("Rwanda location seed is incomplete.");
        return result;
    }
}
