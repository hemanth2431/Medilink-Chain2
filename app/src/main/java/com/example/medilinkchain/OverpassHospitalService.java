package com.example.medilinkchain;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import okhttp3.Call;
import okhttp3.FormBody;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * OverpassHospitalService — Real-time nearby hospital and clinic discovery service.
 *
 * Discovery pipeline (real API results only, no hardcoded/dummy data):
 *   1. Overpass API mirrors (POST QL query with strict JSON & error/remark checks)
 *   2. Nominatim Search API (bounded around coordinates, hospitals + clinics with extratags)
 *   3. Photon GeoJSON Search API (radius/location-biased fallback)
 *
 * Also supports manual city/area geocoding fallback via Nominatim.
 * All callbacks are guaranteed to run on the Android main thread.
 */
public class OverpassHospitalService {

    private static final String TAG = "OverpassHospitalService";
    private static final String USER_AGENT =
            "MediLinkChain-Android-App/1.0 (healthcare-discovery; support@medilinkchain.org)";

    private static final String[] OVERPASS_ENDPOINTS = {
            "https://overpass-api.de/api/interpreter",
            "https://overpass.kumi.systems/api/interpreter",
            "https://lz4.overpass-api.de/api/interpreter",
            "https://overpass.private.coffee/api/interpreter",
            "https://maps.mail.ru/osm/tools/overpass/api/interpreter"
    };

    private static final String NOMINATIM_SEARCH_URL = "https://nominatim.openstreetmap.org/search";
    private static final String PHOTON_SEARCH_URL = "https://photon.komoot.io/api/";

    private static final int INITIAL_RADIUS_METERS = 5000;    // 5 km
    private static final int EXPANDED_RADIUS_METERS = 15000;  // 15 km
    private static final int MAX_RADIUS_METERS = 25000;       // 25 km
    private static final long CACHE_TTL_MS = 120_000L;        // 2 minutes

    private final OkHttpClient httpClient;
    private final OkHttpClient overpassClient;
    private final Handler mainHandler;
    private final ExecutorService executor;

    // Freshness cache
    private static double cachedLat = 0;
    private static double cachedLon = 0;
    private static long cacheTimestamp = 0;
    private static int cachedRadiusMeters = INITIAL_RADIUS_METERS;
    private static List<OsmHospital> cachedHospitals = null;

    public interface HospitalCallback {
        void onSuccess(List<OsmHospital> hospitals, int searchRadiusMeters);
        void onError(String errorMessage);
    }

    public interface CitySearchCallback {
        void onSuccess(List<OsmHospital> hospitals, double resolvedLat, double resolvedLon, String resolvedLabel, int searchRadiusMeters);
        void onError(String errorMessage);
    }

    public OverpassHospitalService() {
        this(new Handler(Looper.getMainLooper()));
    }

    OverpassHospitalService(Handler handler) {
        this.httpClient = new OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .writeTimeout(10, TimeUnit.SECONDS)
                .build();
        this.overpassClient = new OkHttpClient.Builder()
                .connectTimeout(4, TimeUnit.SECONDS)
                .readTimeout(6, TimeUnit.SECONDS)
                .writeTimeout(4, TimeUnit.SECONDS)
                .build();
        this.mainHandler = handler;
        this.executor = Executors.newCachedThreadPool();
    }

    public void clearCache() {
        cachedHospitals = null;
        cacheTimestamp = 0;
    }

    /**
     * Fetch nearby hospitals around (userLat, userLon) using real medical facility APIs.
     */
    public void fetchNearbyHospitals(final double userLat, final double userLon, final HospitalCallback callback) {
        if (!isValidCoordinate(userLat, userLon)) {
            postError(callback, "Invalid GPS coordinates received. Please try again.");
            return;
        }

        // Return cached data only if non-empty, fresh, and within 200m
        long now = System.currentTimeMillis();
        if (cachedHospitals != null && !cachedHospitals.isEmpty() && (now - cacheTimestamp < CACHE_TTL_MS)) {
            if (computeDistanceMeters(userLat, userLon, cachedLat, cachedLon) < 200f) {
                List<OsmHospital> updated = new ArrayList<>(cachedHospitals.size());
                for (OsmHospital h : cachedHospitals) {
                    float d = computeDistanceMeters(userLat, userLon, h.getLatitude(), h.getLongitude());
                    updated.add(new OsmHospital(
                            h.getId(), h.getName(), h.getAddress(),
                            h.getLatitude(), h.getLongitude(), d,
                            h.getPhone(), h.getFacilityType(), h.getSpecialty()));
                }
                Collections.sort(updated, Comparator.comparingDouble(OsmHospital::getDistanceMeters));
                postSuccess(callback, updated, cachedRadiusMeters, userLat, userLon, false);
                return;
            }
        }

        Log.d(TAG, String.format(Locale.US, "Starting nearby hospital discovery at lat=%.6f, lon=%.6f", userLat, userLon));

        executor.execute(() -> executeNearbyDiscovery(userLat, userLon, callback));
    }

    /**
     * Fallback: geocode a manual city/area query and discover real hospitals near that location.
     */
    public void fetchHospitalsByCity(final String cityQuery, final CitySearchCallback callback) {
        if (cityQuery == null || cityQuery.trim().isEmpty()) {
            mainHandler.post(() -> callback.onError("Please enter a city or area name."));
            return;
        }

        final String trimmed = cityQuery.trim();
        Log.d(TAG, "Starting manual city hospital search for: " + trimmed);

        executor.execute(() -> {
            try {
                HttpUrl url = HttpUrl.parse(NOMINATIM_SEARCH_URL).newBuilder()
                        .addQueryParameter("q", trimmed)
                        .addQueryParameter("format", "jsonv2")
                        .addQueryParameter("limit", "1")
                        .build();

                Log.d(TAG, "City geocode request URL: " + url);
                ApiCallResult geoRes = executeGet(url);
                if (!geoRes.success) {
                    String err = geoRes.isNetworkError
                            ? "Unable to connect. Please try again."
                            : "Unable to locate \"" + trimmed + "\" (HTTP " + geoRes.httpCode + "). Please try again.";
                    mainHandler.post(() -> callback.onError(err));
                    return;
                }

                JSONArray geoArr = new JSONArray(geoRes.body);
                if (geoArr.length() == 0) {
                    mainHandler.post(() -> callback.onError("Location \"" + trimmed + "\" not found. Please check the city or area name."));
                    return;
                }

                JSONObject first = geoArr.getJSONObject(0);
                double cityLat = Double.parseDouble(first.getString("lat"));
                double cityLon = Double.parseDouble(first.getString("lon"));
                String displayLabel = first.optString("display_name", trimmed);
                if (displayLabel.contains(",")) {
                    displayLabel = displayLabel.substring(0, displayLabel.indexOf(",")).trim();
                }

                Log.d(TAG, String.format(Locale.US, "Resolved city '%s' -> lat=%.6f, lon=%.6f", displayLabel, cityLat, cityLon));
                final String finalLabel = displayLabel;

                DiscoveryOutcome outcome = discoverAroundCoordinates(cityLat, cityLon);
                if (outcome.errorMessage != null && outcome.hospitals.isEmpty()) {
                    mainHandler.post(() -> callback.onError(outcome.errorMessage));
                } else {
                    mainHandler.post(() -> callback.onSuccess(outcome.hospitals, cityLat, cityLon, finalLabel, outcome.radiusMeters));
                }
            } catch (Exception e) {
                Log.e(TAG, "Manual city search failed: " + e.getMessage(), e);
                mainHandler.post(() -> callback.onError("Unable to search hospitals for \"" + trimmed + "\". Please try again."));
            }
        });
    }

    private void executeNearbyDiscovery(double userLat, double userLon, HospitalCallback callback) {
        DiscoveryOutcome outcome = discoverAroundCoordinates(userLat, userLon);
        if (outcome.errorMessage != null && outcome.hospitals.isEmpty()) {
            postError(callback, outcome.errorMessage);
        } else {
            postSuccess(callback, outcome.hospitals, outcome.radiusMeters, userLat, userLon, !outcome.hospitals.isEmpty());
        }
    }

    private static final class DiscoveryOutcome {
        final List<OsmHospital> hospitals;
        final int radiusMeters;
        final String errorMessage;

        DiscoveryOutcome(List<OsmHospital> hospitals, int radiusMeters, String errorMessage) {
            this.hospitals = hospitals;
            this.radiusMeters = radiusMeters;
            this.errorMessage = errorMessage;
        }
    }

    private DiscoveryOutcome discoverAroundCoordinates(double userLat, double userLon) {
        boolean sawNetworkFailure = false;
        boolean sawApiSuccess = false;
        String lastApiError = null;

        // Stage 1: Overpass API — race all mirrors concurrently at 8 km (6s ceiling)
        int overpassRadius = 8000;
        OverpassAttemptResult attempt = tryOverpassMirrorsParallel(userLat, userLon, overpassRadius);
        if (attempt.apiSucceeded) {
            sawApiSuccess = true;
            if (!attempt.hospitals.isEmpty()) {
                Log.d(TAG, "Overpass succeeded with " + attempt.hospitals.size() + " hospitals within " + overpassRadius + "m");
                return new DiscoveryOutcome(attempt.hospitals, overpassRadius, null);
            }
        } else {
            if (attempt.networkFailure) sawNetworkFailure = true;
            if (attempt.errorDetail != null) lastApiError = attempt.errorDetail;
        }

        // Stage 2: Nominatim bounded search (reliable failover when Overpass mirrors are banned/down/at capacity)
        int[] searchRadii = {INITIAL_RADIUS_METERS, EXPANDED_RADIUS_METERS, MAX_RADIUS_METERS};
        for (int radius : searchRadii) {
            ApiAttempt nominatim = fetchFromNominatim(userLat, userLon, radius);
            if (nominatim.apiSucceeded) {
                sawApiSuccess = true;
                if (!nominatim.hospitals.isEmpty()) {
                    Log.d(TAG, "Nominatim succeeded with " + nominatim.hospitals.size() + " hospitals within " + radius + "m");
                    return new DiscoveryOutcome(nominatim.hospitals, radius, null);
                }
            } else {
                if (nominatim.networkFailure) sawNetworkFailure = true;
                if (nominatim.errorDetail != null) lastApiError = nominatim.errorDetail;
            }
        }

        // Stage 3: Photon GeoJSON search fallback
        ApiAttempt photon = fetchFromPhoton(userLat, userLon, MAX_RADIUS_METERS);
        if (photon.apiSucceeded) {
            sawApiSuccess = true;
            if (!photon.hospitals.isEmpty()) {
                Log.d(TAG, "Photon succeeded with " + photon.hospitals.size() + " hospitals");
                return new DiscoveryOutcome(photon.hospitals, MAX_RADIUS_METERS, null);
            }
        } else {
            if (photon.networkFailure) sawNetworkFailure = true;
            if (photon.errorDetail != null) lastApiError = photon.errorDetail;
        }

        if (sawApiSuccess) {
            // At least one API responded cleanly with 0 medical facilities nearby
            return new DiscoveryOutcome(new ArrayList<>(), MAX_RADIUS_METERS, null);
        }

        if (sawNetworkFailure && lastApiError == null) {
            return new DiscoveryOutcome(new ArrayList<>(), INITIAL_RADIUS_METERS, "Unable to connect. Please try again.");
        }

        String finalError = sawNetworkFailure
                ? "Unable to connect. Please try again."
                : ("Hospital API error: " + (lastApiError != null ? lastApiError : "Please try again."));
        return new DiscoveryOutcome(new ArrayList<>(), INITIAL_RADIUS_METERS, finalError);
    }

    // =========================================================================
    // Stage 1: Overpass API
    // =========================================================================

    private static final class OverpassAttemptResult {
        boolean apiSucceeded;
        boolean networkFailure;
        String errorDetail;
        List<OsmHospital> hospitals = new ArrayList<>();
    }

    private OverpassAttemptResult tryOverpassMirrorsParallel(double lat, double lon, int radiusMeters) {
        OverpassAttemptResult aggregate = new OverpassAttemptResult();

        String query = String.format(Locale.US,
                "[out:json][timeout:6];" +
                        "(" +
                        "  node[\"amenity\"=\"hospital\"](around:%d,%.6f,%.6f);" +
                        "  way[\"amenity\"=\"hospital\"](around:%d,%.6f,%.6f);" +
                        "  relation[\"amenity\"=\"hospital\"](around:%d,%.6f,%.6f);" +
                        "  node[\"amenity\"=\"clinic\"](around:%d,%.6f,%.6f);" +
                        "  way[\"amenity\"=\"clinic\"](around:%d,%.6f,%.6f);" +
                        "  node[\"healthcare\"=\"hospital\"](around:%d,%.6f,%.6f);" +
                        "  way[\"healthcare\"=\"hospital\"](around:%d,%.6f,%.6f);" +
                        ");" +
                        "out center tags 60;",
                radiusMeters, lat, lon,
                radiusMeters, lat, lon,
                radiusMeters, lat, lon,
                radiusMeters, lat, lon,
                radiusMeters, lat, lon,
                radiusMeters, lat, lon,
                radiusMeters, lat, lon
        );

        CompletionService<OverpassAttemptResult> completion = new ExecutorCompletionService<>(executor);
        List<Call> activeCalls = Collections.synchronizedList(new ArrayList<>());
        AtomicBoolean raceWon = new AtomicBoolean(false);

        for (String endpoint : OVERPASS_ENDPOINTS) {
            completion.submit(() -> querySingleOverpassMirror(endpoint, query, lat, lon, radiusMeters, activeCalls, raceWon));
        }

        OverpassAttemptResult emptySuccess = null;
        for (int i = 0; i < OVERPASS_ENDPOINTS.length; i++) {
            try {
                Future<OverpassAttemptResult> future = completion.take();
                OverpassAttemptResult single = future.get();
                if (single.apiSucceeded) {
                    if (!single.hospitals.isEmpty()) {
                        raceWon.set(true);
                        cancelAllCalls(activeCalls);
                        return single;
                    }
                    emptySuccess = single;
                } else {
                    if (single.networkFailure) aggregate.networkFailure = true;
                    if (single.errorDetail != null) aggregate.errorDetail = single.errorDetail;
                }
            } catch (Exception ignored) {
                // Continue collecting remaining mirror attempts
            }
        }

        return emptySuccess != null ? emptySuccess : aggregate;
    }

    private OverpassAttemptResult querySingleOverpassMirror(
            String endpoint, String query, double lat, double lon, int radiusMeters,
            List<Call> activeCalls, AtomicBoolean raceWon) {
        OverpassAttemptResult single = new OverpassAttemptResult();
        if (raceWon.get()) return single;

        Log.d(TAG, String.format(Locale.US, "Overpass request URL: %s (radius=%dm, lat=%.6f, lon=%.6f)",
                endpoint, radiusMeters, lat, lon));

        RequestBody formBody = new FormBody.Builder()
                .add("data", query)
                .build();

        Request request = new Request.Builder()
                .url(endpoint)
                .post(formBody)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json")
                .build();

        Call call = overpassClient.newCall(request);
        activeCalls.add(call);
        if (raceWon.get()) {
            call.cancel();
            return single;
        }
        try (Response response = call.execute()) {
            int code = response.code();
            String body = response.body() != null ? response.body().string() : "";
            Log.d(TAG, "Overpass HTTP " + code + " from " + endpoint + " (bytes=" + body.length() + ")");

            if (!response.isSuccessful()) {
                single.errorDetail = "HTTP " + code;
                return single;
            }

            String trimmed = body.trim();
            if (!trimmed.startsWith("{")) {
                Log.w(TAG, "Overpass non-JSON response from " + endpoint + ": " + preview(trimmed));
                single.errorDetail = "Invalid non-JSON response from Overpass mirror";
                return single;
            }

            JSONObject root = new JSONObject(trimmed);
            if (root.has("error") && !root.isNull("error")) {
                String err = root.optString("error", "Overpass error");
                Log.w(TAG, "Overpass error payload from " + endpoint + ": " + err);
                single.errorDetail = err;
                return single;
            }
            if (root.has("remark") && !root.optString("remark", "").isEmpty() && !root.has("elements")) {
                String remark = root.optString("remark");
                Log.w(TAG, "Overpass remark from " + endpoint + ": " + remark);
                single.errorDetail = remark;
                return single;
            }

            single.hospitals = parseOverpassJson(root, lat, lon);
            single.apiSucceeded = true;
            return single;
        } catch (IOException ioEx) {
            if (!call.isCanceled()) {
                Log.w(TAG, "Overpass network failure on " + endpoint + ": " + ioEx.getMessage());
                single.networkFailure = true;
            }
            return single;
        } catch (Exception ex) {
            Log.e(TAG, "Overpass parsing/call error on " + endpoint + ": " + ex.getMessage(), ex);
            single.errorDetail = ex.getMessage();
            return single;
        }
    }

    private void cancelAllCalls(List<Call> activeCalls) {
        synchronized (activeCalls) {
            for (Call c : activeCalls) {
                try {
                    if (!c.isCanceled()) c.cancel();
                } catch (Exception ignored) {}
            }
        }
    }

    List<OsmHospital> parseOverpassJson(JSONObject root, double userLat, double userLon) {
        List<OsmHospital> hospitalList = new ArrayList<>();
        Set<String> seenKeys = new HashSet<>();

        JSONArray elements = root.optJSONArray("elements");
        if (elements == null) return hospitalList;

        for (int i = 0; i < elements.length(); i++) {
            JSONObject elem = elements.optJSONObject(i);
            if (elem == null) continue;

            long id = elem.optLong("id", i + 1L);
            double lat;
            double lon;

            if (elem.has("lat") && elem.has("lon")) {
                lat = elem.optDouble("lat", Double.NaN);
                lon = elem.optDouble("lon", Double.NaN);
            } else if (elem.has("center")) {
                JSONObject center = elem.optJSONObject("center");
                if (center == null) continue;
                lat = center.optDouble("lat", Double.NaN);
                lon = center.optDouble("lon", Double.NaN);
            } else {
                continue;
            }

            if (!isValidCoordinate(lat, lon)) continue;

            JSONObject tags = elem.optJSONObject("tags");
            String name = "";
            String street = "";
            String suburb = "";
            String city = "";
            String fullAddr = "";
            String phone = "";
            String amenity = "hospital";
            String emergency = "";
            String specialtyRaw = "";

            if (tags != null) {
                name = firstNonEmpty(
                        tags.optString("name", ""),
                        tags.optString("name:en", ""),
                        tags.optString("official_name", ""),
                        tags.optString("operator", "")
                );

                fullAddr = tags.optString("addr:full", "");
                street = tags.optString("addr:street", "");
                suburb = tags.optString("addr:suburb", "");
                city = tags.optString("addr:city", "");

                phone = firstNonEmpty(
                        tags.optString("phone", ""),
                        tags.optString("contact:phone", ""),
                        tags.optString("contact:mobile", ""),
                        tags.optString("emergency:phone", "")
                );

                amenity = firstNonEmpty(tags.optString("amenity", ""), tags.optString("healthcare", ""), "hospital");
                emergency = tags.optString("emergency", "");
                specialtyRaw = tags.optString("healthcare:speciality", "");
            }

            if (name.trim().isEmpty()) {
                name = "clinic".equalsIgnoreCase(amenity) ? "Medical Clinic" : "Hospital / Medical Center";
            }

            String dedupKey = buildDedupKey(name, lat, lon);
            if (!seenKeys.add(dedupKey)) continue;

            String address = buildAddress(fullAddr, street, suburb, city, "", lat, lon);

            float distMeters = computeDistanceMeters(userLat, userLon, lat, lon);

            String facilityType = "clinic".equalsIgnoreCase(amenity) ? "Clinic" : "Hospital";
            String specialty = buildSpecialty(emergency, specialtyRaw);

            hospitalList.add(new OsmHospital(
                    id, name, address, lat, lon, distMeters,
                    normalizePhone(phone), facilityType, specialty
            ));
        }

        Collections.sort(hospitalList, Comparator.comparingDouble(OsmHospital::getDistanceMeters));
        return hospitalList;
    }

    // =========================================================================
    // Stage 2: Nominatim Search API
    // =========================================================================

    private static final class ApiAttempt {
        boolean apiSucceeded;
        boolean networkFailure;
        String errorDetail;
        List<OsmHospital> hospitals = new ArrayList<>();
    }

    private ApiAttempt fetchFromNominatim(double userLat, double userLon, int radiusMeters) {
        ApiAttempt attempt = new ApiAttempt();

        double latDelta = radiusMeters / 111320.0;
        double cosLat = Math.max(0.15, Math.cos(Math.toRadians(userLat)));
        double lonDelta = radiusMeters / (111320.0 * cosLat);

        String viewbox = String.format(Locale.US, "%.6f,%.6f,%.6f,%.6f",
                userLon - lonDelta, userLat + latDelta,
                userLon + lonDelta, userLat - latDelta);

        List<OsmHospital> combined = new ArrayList<>();
        Set<String> seenKeys = new HashSet<>();

        String[] queries = {"hospital", "clinic"};
        for (int qIdx = 0; qIdx < queries.length; qIdx++) {
            String queryTerm = queries[qIdx];
            HttpUrl url = HttpUrl.parse(NOMINATIM_SEARCH_URL).newBuilder()
                    .addQueryParameter("q", queryTerm)
                    .addQueryParameter("format", "jsonv2")
                    .addQueryParameter("limit", "30")
                    .addQueryParameter("bounded", "1")
                    .addQueryParameter("viewbox", viewbox)
                    .addQueryParameter("extratags", "1")
                    .addQueryParameter("addressdetails", "1")
                    .build();

            Log.d(TAG, "Nominatim request URL: " + url);
            ApiCallResult res = executeGet(url);
            Log.d(TAG, "Nominatim response HTTP " + res.httpCode + " (success=" + res.success + ", bytes=" + res.body.length() + ")");

            if (!res.success) {
                if (res.isNetworkError) attempt.networkFailure = true;
                else attempt.errorDetail = "HTTP " + res.httpCode;
                continue;
            }

            try {
                JSONArray arr = new JSONArray(res.body);
                attempt.apiSucceeded = true;
                parseNominatimArray(arr, userLat, userLon, radiusMeters, queryTerm, seenKeys, combined);
            } catch (Exception e) {
                Log.e(TAG, "Nominatim JSON parse error: " + e.getMessage(), e);
                attempt.errorDetail = "JSON parse error: " + e.getMessage();
            }

            // Respect Nominatim rate etiquette briefly between hospital and clinic requests
            if (qIdx == 0) {
                try {
                    Thread.sleep(300);
                } catch (InterruptedException ignored) {}
            }
        }

        Collections.sort(combined, Comparator.comparingDouble(OsmHospital::getDistanceMeters));
        attempt.hospitals = combined;
        return attempt;
    }

    void parseNominatimArray(
            JSONArray arr, double userLat, double userLon, int maxRadiusMeters,
            String fallbackKind, Set<String> seenKeys, List<OsmHospital> outList) {

        for (int i = 0; i < arr.length(); i++) {
            JSONObject obj = arr.optJSONObject(i);
            if (obj == null) continue;

            String category = obj.optString("category", "").toLowerCase(Locale.ROOT);
            String type = obj.optString("type", "").toLowerCase(Locale.ROOT);
            JSONObject extratags = obj.optJSONObject("extratags");
            JSONObject addrObj = obj.optJSONObject("address");

            // Filter strictly to medical facilities (ignore bus stops, roads, residences, etc.)
            boolean isMedicalCategory = "amenity".equals(category) || "healthcare".equals(category);
            boolean isMedicalType = "hospital".equals(type) || "clinic".equals(type)
                    || "doctors".equals(type) || "medical_center".equals(type);
            boolean hasHealthcareTag = extratags != null && (
                    extratags.has("healthcare")
                            || "hospital".equalsIgnoreCase(extratags.optString("building", ""))
                            || "hospital".equalsIgnoreCase(extratags.optString("landuse", "")));
            boolean hasHospitalAddressTag = addrObj != null && (addrObj.has("amenity") || addrObj.has("healthcare"));

            if (!isMedicalCategory && !isMedicalType && !hasHealthcareTag) {
                continue;
            }
            if ("highway".equals(category) || "bus_stop".equals(type) || "residential".equals(type)) {
                continue;
            }

            double lat = obj.optDouble("lat", Double.NaN);
            double lon = obj.optDouble("lon", Double.NaN);
            if (Double.isNaN(lat)) {
                try { lat = Double.parseDouble(obj.optString("lat", "")); } catch (Exception ignored) { continue; }
            }
            if (Double.isNaN(lon)) {
                try { lon = Double.parseDouble(obj.optString("lon", "")); } catch (Exception ignored) { continue; }
            }
            if (!isValidCoordinate(lat, lon)) continue;

            float distMeters = computeDistanceMeters(userLat, userLon, lat, lon);
            if (distMeters > maxRadiusMeters * 1.25f) {
                continue;
            }

            String rawName = firstNonEmpty(
                    obj.optString("name", ""),
                    addrObj != null ? addrObj.optString("amenity", "") : "",
                    addrObj != null ? addrObj.optString("healthcare", "") : "",
                    extratags != null ? extratags.optString("operator", "") : ""
            ).trim();

            if (rawName.isEmpty() || "hospital".equalsIgnoreCase(rawName) || "clinic".equalsIgnoreCase(rawName)) {
                String locality = addrObj != null ? firstNonEmpty(
                        addrObj.optString("neighbourhood", ""),
                        addrObj.optString("suburb", ""),
                        addrObj.optString("city", "")
                ) : "";
                String baseLabel = ("clinic".equals(type) || "clinic".equals(fallbackKind)) ? "Medical Clinic" : "Hospital";
                rawName = locality.isEmpty() ? baseLabel : (locality + " " + baseLabel);
            }

            String dedupKey = buildDedupKey(rawName, lat, lon);
            if (!seenKeys.add(dedupKey)) continue;

            String address = formatNominatimAddress(obj.optString("display_name", ""), addrObj, rawName, lat, lon);

            String phone = "";
            String emergency = "";
            String specialtyRaw = "";
            if (extratags != null) {
                phone = firstNonEmpty(
                        extratags.optString("phone", ""),
                        extratags.optString("contact:phone", ""),
                        extratags.optString("contact:mobile", ""),
                        extratags.optString("emergency:phone", "")
                );
                emergency = extratags.optString("emergency", "");
                specialtyRaw = extratags.optString("healthcare:speciality", "");
            }

            String facilityType = ("clinic".equals(type) || "doctors".equals(type)
                    || (extratags != null && "clinic".equalsIgnoreCase(extratags.optString("healthcare", "")))
                    || ("clinic".equals(fallbackKind) && !"hospital".equals(type)))
                    ? "Clinic"
                    : "Hospital";

            if (!hasHospitalAddressTag && !isMedicalType && !hasHealthcareTag && "building".equals(category)) {
                facilityType = "Clinic";
            }

            long id = obj.optLong("place_id", obj.optLong("osm_id", System.nanoTime()));
            outList.add(new OsmHospital(
                    id,
                    rawName,
                    address,
                    lat,
                    lon,
                    distMeters,
                    normalizePhone(phone),
                    facilityType,
                    buildSpecialty(emergency, specialtyRaw)
            ));
        }
    }

    // =========================================================================
    // Stage 3: Photon GeoJSON API
    // =========================================================================

    private ApiAttempt fetchFromPhoton(double userLat, double userLon, int maxRadiusMeters) {
        ApiAttempt attempt = new ApiAttempt();
        List<OsmHospital> results = new ArrayList<>();
        Set<String> seenKeys = new HashSet<>();

        String[] queries = {"hospital", "clinic"};
        for (String q : queries) {
            HttpUrl url = HttpUrl.parse(PHOTON_SEARCH_URL).newBuilder()
                    .addQueryParameter("q", q)
                    .addQueryParameter("lat", String.format(Locale.US, "%.6f", userLat))
                    .addQueryParameter("lon", String.format(Locale.US, "%.6f", userLon))
                    .addQueryParameter("limit", "25")
                    .build();

            Log.d(TAG, "Photon request URL: " + url);
            ApiCallResult res = executeGet(url);
            Log.d(TAG, "Photon response HTTP " + res.httpCode + " (success=" + res.success + ", bytes=" + res.body.length() + ")");

            if (!res.success) {
                if (res.isNetworkError) attempt.networkFailure = true;
                else attempt.errorDetail = "HTTP " + res.httpCode;
                continue;
            }

            try {
                JSONObject root = new JSONObject(res.body);
                JSONArray features = root.optJSONArray("features");
                if (features == null) continue;
                attempt.apiSucceeded = true;

                for (int i = 0; i < features.length(); i++) {
                    JSONObject feat = features.optJSONObject(i);
                    if (feat == null) continue;

                    JSONObject props = feat.optJSONObject("properties");
                    JSONObject geom = feat.optJSONObject("geometry");
                    if (props == null || geom == null) continue;

                    String osmKey = props.optString("osm_key", "").toLowerCase(Locale.ROOT);
                    String osmVal = props.optString("osm_value", "").toLowerCase(Locale.ROOT);
                    if (!"amenity".equals(osmKey) && !"healthcare".equals(osmKey)) continue;
                    if (!"hospital".equals(osmVal) && !"clinic".equals(osmVal) && !"doctors".equals(osmVal)) continue;

                    JSONArray coords = geom.optJSONArray("coordinates");
                    if (coords == null || coords.length() < 2) continue;
                    double lon = coords.optDouble(0, Double.NaN);
                    double lat = coords.optDouble(1, Double.NaN);
                    if (!isValidCoordinate(lat, lon)) continue;

                    float distMeters = computeDistanceMeters(userLat, userLon, lat, lon);
                    if (distMeters > maxRadiusMeters) continue;

                    String name = props.optString("name", "").trim();
                    String locality = firstNonEmpty(props.optString("locality", ""), props.optString("district", ""), props.optString("city", ""));
                    if (name.isEmpty() || "hospital".equalsIgnoreCase(name) || "clinic".equalsIgnoreCase(name)) {
                        String fallback = "clinic".equals(osmVal) ? "Medical Clinic" : "Hospital";
                        name = locality.isEmpty() ? fallback : (locality + " " + fallback);
                    }

                    String dedupKey = buildDedupKey(name, lat, lon);
                    if (!seenKeys.add(dedupKey)) continue;

                    String address = buildAddress(
                            "",
                            props.optString("street", ""),
                            firstNonEmpty(props.optString("locality", ""), props.optString("district", "")),
                            props.optString("city", ""),
                            props.optString("state", ""),
                            lat, lon
                    );

                    String facilityType = "clinic".equals(osmVal) || "doctors".equals(osmVal) ? "Clinic" : "Hospital";
                    long id = props.optLong("osm_id", System.nanoTime());

                    results.add(new OsmHospital(
                            id, name, address, lat, lon, distMeters,
                            "", facilityType, "General & Specialist"
                    ));
                }
            } catch (Exception e) {
                Log.e(TAG, "Photon parse error: " + e.getMessage(), e);
                attempt.errorDetail = "JSON parse error";
            }
        }

        Collections.sort(results, Comparator.comparingDouble(OsmHospital::getDistanceMeters));
        attempt.hospitals = results;
        return attempt;
    }

    // =========================================================================
    // HTTP & Parsing Helpers
    // =========================================================================

    private static final class ApiCallResult {
        boolean success;
        boolean isNetworkError;
        int httpCode;
        String body = "";
    }

    private ApiCallResult executeGet(HttpUrl url) {
        ApiCallResult out = new ApiCallResult();
        Request request = new Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json")
                .build();

        try (Response response = httpClient.newCall(request).execute()) {
            out.httpCode = response.code();
            out.body = response.body() != null ? response.body().string() : "";
            out.success = response.isSuccessful() && !out.body.trim().isEmpty();
            if (!response.isSuccessful()) {
                Log.w(TAG, "HTTP error " + out.httpCode + " from " + url.host() + ": " + preview(out.body));
            }
        } catch (IOException e) {
            Log.e(TAG, "Network exception calling " + url.host() + ": " + e.getMessage(), e);
            out.isNetworkError = true;
        }
        return out;
    }

    private void postSuccess(HospitalCallback callback, List<OsmHospital> hospitals, int radius, double lat, double lon, boolean updateCache) {
        if (updateCache) {
            cachedLat = lat;
            cachedLon = lon;
            cachedRadiusMeters = radius;
            cacheTimestamp = System.currentTimeMillis();
            cachedHospitals = new ArrayList<>(hospitals);
        }
        mainHandler.post(() -> callback.onSuccess(hospitals, radius));
    }

    private void postError(HospitalCallback callback, String error) {
        mainHandler.post(() -> callback.onError(error));
    }

    static float computeDistanceMeters(double lat1, double lon1, double lat2, double lon2) {
        final double earthRadiusMeters = 6371000.0;
        double dLat = Math.toRadians(lat2 - lat1);
        double dLon = Math.toRadians(lon2 - lon1);
        double a = Math.sin(dLat / 2.0) * Math.sin(dLat / 2.0)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLon / 2.0) * Math.sin(dLon / 2.0);
        double c = 2.0 * Math.atan2(Math.sqrt(a), Math.sqrt(1.0 - a));
        return (float) (earthRadiusMeters * c);
    }

    private static boolean isValidCoordinate(double lat, double lon) {
        return !Double.isNaN(lat) && !Double.isNaN(lon)
                && lat >= -90.0 && lat <= 90.0
                && lon >= -180.0 && lon <= 180.0
                && !(Math.abs(lat) < 0.0001 && Math.abs(lon) < 0.0001);
    }

    private static String buildDedupKey(String name, double lat, double lon) {
        String cleanName = name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
        return String.format(Locale.US, "%.4f_%.4f_%s", lat, lon,
                cleanName.length() > 14 ? cleanName.substring(0, 14) : cleanName);
    }

    private static String buildAddress(String fullAddr, String street, String suburb, String city, String state, double lat, double lon) {
        if (fullAddr != null && !fullAddr.trim().isEmpty()) {
            return fullAddr.trim();
        }
        StringBuilder sb = new StringBuilder();
        appendPart(sb, street);
        appendPart(sb, suburb);
        appendPart(sb, city);
        appendPart(sb, state);
        if (sb.length() == 0) {
            return String.format(Locale.US, "Lat: %.4f, Lon: %.4f", lat, lon);
        }
        return sb.toString();
    }

    private static String formatNominatimAddress(String displayName, JSONObject addrObj, String name, double lat, double lon) {
        if (addrObj != null) {
            StringBuilder sb = new StringBuilder();
            appendPart(sb, addrObj.optString("road", ""));
            appendPart(sb, firstNonEmpty(addrObj.optString("neighbourhood", ""), addrObj.optString("suburb", "")));
            appendPart(sb, firstNonEmpty(addrObj.optString("city", ""), addrObj.optString("town", ""), addrObj.optString("state_district", "")));
            appendPart(sb, addrObj.optString("state", ""));
            appendPart(sb, addrObj.optString("postcode", ""));
            if (sb.length() > 0) return sb.toString();
        }
        if (displayName != null && !displayName.trim().isEmpty()) {
            String cleaned = displayName.trim();
            if (cleaned.toLowerCase(Locale.ROOT).startsWith(name.toLowerCase(Locale.ROOT) + ",")) {
                cleaned = cleaned.substring(name.length() + 1).trim();
            }
            return cleaned;
        }
        return String.format(Locale.US, "Lat: %.4f, Lon: %.4f", lat, lon);
    }

    private static void appendPart(StringBuilder sb, String part) {
        if (part == null || part.trim().isEmpty()) return;
        String p = part.trim();
        if (sb.indexOf(p) >= 0) return;
        if (sb.length() > 0) sb.append(", ");
        sb.append(p);
    }

    private static String normalizePhone(String rawPhone) {
        if (rawPhone == null) return "";
        String trimmed = rawPhone.trim();
        if (trimmed.contains(";")) {
            trimmed = trimmed.split(";")[0].trim();
        }
        return trimmed;
    }

    private static String buildSpecialty(String emergency, String specialtyRaw) {
        boolean isEmergency = "yes".equalsIgnoreCase(emergency);
        if (specialtyRaw != null && !specialtyRaw.trim().isEmpty()) {
            String formatted = specialtyRaw.replace(";", ", ").replace("_", " ").trim();
            formatted = formatted.substring(0, 1).toUpperCase(Locale.ROOT) + formatted.substring(1);
            return isEmergency ? ("Emergency & " + formatted) : formatted;
        }
        return isEmergency ? "Emergency Care" : "General & Specialist";
    }

    private static String firstNonEmpty(String... values) {
        for (String v : values) {
            if (v != null && !v.trim().isEmpty()) {
                return v.trim();
            }
        }
        return "";
    }

    private static String preview(String s) {
        if (s == null) return "";
        return s.length() > 200 ? s.substring(0, 200) : s;
    }
}
