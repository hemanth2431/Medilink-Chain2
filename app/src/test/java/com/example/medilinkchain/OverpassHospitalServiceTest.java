package com.example.medilinkchain;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.*;

/**
 * Unit tests for OverpassHospitalService JSON parsing, error-payload filtering,
 * deduplication, distance calculation, and Nominatim medical-POI filtering.
 */
public class OverpassHospitalServiceTest {

    @Test
    public void parseOverpassJson_parsesNodeAndWayAndDeduplicates() throws Exception {
        OverpassHospitalService service = new OverpassHospitalService(null);
        String json = "{"
                + "\"elements\": ["
                + "  {\"type\":\"node\",\"id\":101,\"lat\":17.4156,\"lon\":78.4124,"
                + "   \"tags\":{\"amenity\":\"hospital\",\"name\":\"Apollo Hospitals\",\"addr:street\":\"Road No 72\",\"addr:city\":\"Hyderabad\",\"phone\":\"+914023607777\",\"emergency\":\"yes\"}},"
                + "  {\"type\":\"way\",\"id\":102,\"center\":{\"lat\":17.4156,\"lon\":78.4124},"
                + "   \"tags\":{\"amenity\":\"hospital\",\"name\":\"Apollo Hospitals\"}},"
                + "  {\"type\":\"way\",\"id\":103,\"center\":{\"lat\":17.4375,\"lon\":78.4878},"
                + "   \"tags\":{\"amenity\":\"clinic\",\"name\":\"City Care Clinic\",\"addr:suburb\":\"Begumpet\",\"contact:phone\":\"+914044885000\"}}"
                + "]}";

        List<OsmHospital> list = service.parseOverpassJson(new JSONObject(json), 17.4150, 78.4120);

        assertEquals(2, list.size());
        assertEquals("Apollo Hospitals", list.get(0).getName());
        assertEquals("Hospital", list.get(0).getFacilityType());
        assertEquals("Emergency Care", list.get(0).getSpecialty());
        assertEquals("+914023607777", list.get(0).getPhone());
        assertTrue(list.get(0).getDistanceMeters() < list.get(1).getDistanceMeters());

        assertEquals("City Care Clinic", list.get(1).getName());
        assertEquals("Clinic", list.get(1).getFacilityType());
        assertEquals("+914044885000", list.get(1).getPhone());
    }

    @Test
    public void parseNominatimArray_filtersNonMedicalAndExtractsContactAndAddress() throws Exception {
        OverpassHospitalService service = new OverpassHospitalService(null);
        String nominatimJson = "["
                + "{\"place_id\":249719306,\"lat\":\"17.4149358\",\"lon\":\"78.4131784\","
                + " \"category\":\"amenity\",\"type\":\"hospital\",\"name\":\"Apollo Hospitals\","
                + " \"display_name\":\"Apollo Hospitals, Apollo Hospital Road, Film Nagar, Hyderabad\","
                + " \"address\":{\"road\":\"Apollo Hospital Road\",\"neighbourhood\":\"Film Nagar\",\"city\":\"Hyderabad\",\"state\":\"Telangana\",\"postcode\":\"500033\"},"
                + " \"extratags\":{\"phone\":\"040 23607777;040 23605555\",\"emergency\":\"yes\",\"healthcare:speciality\":\"multi speciality\"}},"
                + "{\"place_id\":253093450,\"lat\":\"17.4160000\",\"lon\":\"78.4140000\","
                + " \"category\":\"highway\",\"type\":\"bus_stop\",\"name\":\"Hospital Bus Stop\","
                + " \"display_name\":\"Hospital Bus Stop\"},"
                + "{\"place_id\":247529505,\"lat\":\"17.4390010\",\"lon\":\"78.4406410\","
                + " \"category\":\"amenity\",\"type\":\"clinic\",\"name\":\"Sai Orthopaedic Clinic\","
                + " \"address\":{\"road\":\"Madhuranagar Main Road\",\"suburb\":\"Vengal Rao Nagar\",\"city\":\"Hyderabad\"},"
                + " \"extratags\":{\"healthcare\":\"clinic\",\"contact:mobile\":\"8019880520\"}}"
                + "]";

        List<OsmHospital> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        service.parseNominatimArray(new JSONArray(nominatimJson), 17.4150, 78.4130, 15000, "hospital", seen, out);

        assertEquals(2, out.size());
        OsmHospital first = out.get(0);
        assertEquals("Apollo Hospitals", first.getName());
        assertEquals("Hospital", first.getFacilityType());
        assertEquals("040 23607777", first.getPhone());
        assertTrue(first.getAddress().contains("Apollo Hospital Road"));
        assertTrue(first.getSpecialty().contains("Emergency"));

        OsmHospital second = out.get(1);
        assertEquals("Sai Orthopaedic Clinic", second.getName());
        assertEquals("Clinic", second.getFacilityType());
        assertEquals("8019880520", second.getPhone());
    }

    @Test
    public void computeDistanceMeters_returnsReasonableDistance() {
        float dist = OverpassHospitalService.computeDistanceMeters(17.385044, 78.486671, 17.4149358, 78.4131784);
        assertTrue("Expected ~8.5 km between Charminar and Jubilee Hills, got " + dist, dist > 7000f && dist < 10000f);
    }
}
