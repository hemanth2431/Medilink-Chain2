package com.example.medilinkchain;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.Log;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.gms.location.FusedLocationProviderClient;
import com.google.android.gms.location.LocationServices;
import com.google.android.gms.location.Priority;
import com.google.android.gms.tasks.CancellationTokenSource;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.floatingactionbutton.FloatingActionButton;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

public class HospitalActivity extends AppCompatActivity {

    private static final String TAG = "HospitalActivity";
    private static final long LOCATION_TIMEOUT_MS = 10_000L;

    // Views
    private RecyclerView rvNearbyHospitals;
    private EditText searchHospitalInput;
    private ImageView btnClearSearch;
    private TextView hospitalCountText;
    private TextView tvLocationStatus;
    private TextView btnManualCity;
    private LinearLayout layoutLoading;
    private TextView tvLoadingMessage;
    private LinearLayout layoutEmptyError;
    private TextView tvEmptyTitle;
    private TextView tvEmptySubtitle;
    private MaterialButton btnRetry;
    private MaterialButton btnEmptySearchCity;
    private MaterialCardView cardPermissionBanner;
    private TextView tvBannerTitle;
    private TextView tvBannerMessage;
    private MaterialButton btnBannerAction;
    private MaterialButton btnBannerCity;
    private FloatingActionButton fabMyLocation;
    private ChipGroup chipGroupFilters;

    // Location & Data
    private FusedLocationProviderClient fusedLocationClient;
    private Location currentUserLocation = null;
    private OverpassHospitalService overpassService;
    private NearbyHospitalAdapter hospitalAdapter;
    private final List<OsmHospital> masterHospitalList = new ArrayList<>();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private CancellationTokenSource activeLocationTokenSource;
    private Runnable locationTimeoutRunnable;
    private String lastManualCity = null;
    private boolean hasRequestedPermissionOnStart = false;

    // Runtime permission launcher
    private final ActivityResultLauncher<String[]> locationPermissionLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestMultiplePermissions(), result -> {
                Boolean fineGranted = result.getOrDefault(Manifest.permission.ACCESS_FINE_LOCATION, false);
                Boolean coarseGranted = result.getOrDefault(Manifest.permission.ACCESS_COARSE_LOCATION, false);

                if (Boolean.TRUE.equals(fineGranted) || Boolean.TRUE.equals(coarseGranted)) {
                    cardPermissionBanner.setVisibility(View.GONE);
                    checkGpsAndFetchLocation();
                } else {
                    showPermissionDeniedState();
                }
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_hospital);

        initViews();
        setupListeners();
        setupRecyclerView();

        fusedLocationClient = LocationServices.getFusedLocationProviderClient(this);
        overpassService = new OverpassHospitalService();

        checkLocationPermissionAndStart();
    }

    private void initViews() {
        rvNearbyHospitals = findViewById(R.id.rvNearbyHospitals);
        searchHospitalInput = findViewById(R.id.searchHospitalInput);
        btnClearSearch = findViewById(R.id.btnClearSearch);
        hospitalCountText = findViewById(R.id.hospitalCountText);
        tvLocationStatus = findViewById(R.id.tvLocationStatus);
        btnManualCity = findViewById(R.id.btnManualCity);
        layoutLoading = findViewById(R.id.layoutLoading);
        tvLoadingMessage = findViewById(R.id.tvLoadingMessage);
        layoutEmptyError = findViewById(R.id.layoutEmptyError);
        tvEmptyTitle = findViewById(R.id.tvEmptyTitle);
        tvEmptySubtitle = findViewById(R.id.tvEmptySubtitle);
        btnRetry = findViewById(R.id.btnRetry);
        btnEmptySearchCity = findViewById(R.id.btnEmptySearchCity);
        cardPermissionBanner = findViewById(R.id.cardPermissionBanner);
        tvBannerTitle = findViewById(R.id.tvBannerTitle);
        tvBannerMessage = findViewById(R.id.tvBannerMessage);
        btnBannerAction = findViewById(R.id.btnBannerAction);
        btnBannerCity = findViewById(R.id.btnBannerCity);
        fabMyLocation = findViewById(R.id.fabMyLocation);
        chipGroupFilters = findViewById(R.id.chipGroupFilters);
    }

    private void setupListeners() {
        View backArrow = findViewById(R.id.backArrow);
        if (backArrow != null) {
            backArrow.setOnClickListener(v -> finish());
        }

        View refreshBtn = findViewById(R.id.refreshBtn);
        if (refreshBtn != null) {
            refreshBtn.setOnClickListener(v -> retryCurrentDiscovery(true));
        }

        if (fabMyLocation != null) {
            fabMyLocation.setOnClickListener(v -> {
                lastManualCity = null;
                overpassService.clearCache();
                checkLocationPermissionAndStart();
            });
        }

        if (btnManualCity != null) {
            btnManualCity.setOnClickListener(v -> showCitySearchDialog());
        }

        if (btnBannerCity != null) {
            btnBannerCity.setOnClickListener(v -> showCitySearchDialog());
        }

        if (btnEmptySearchCity != null) {
            btnEmptySearchCity.setOnClickListener(v -> showCitySearchDialog());
        }

        searchHospitalInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (btnClearSearch != null) {
                    btnClearSearch.setVisibility(s.length() > 0 ? View.VISIBLE : View.GONE);
                }
                filterHospitals();
            }
            @Override public void afterTextChanged(Editable s) {}
        });

        if (btnClearSearch != null) {
            btnClearSearch.setOnClickListener(v -> {
                searchHospitalInput.setText("");
                filterHospitals();
            });
        }

        setupFilterChips();

        if (btnRetry != null) {
            btnRetry.setOnClickListener(v -> retryCurrentDiscovery(true));
        }
    }

    private void retryCurrentDiscovery(boolean clearCache) {
        if (clearCache) {
            overpassService.clearCache();
        }
        if (lastManualCity != null && !lastManualCity.isEmpty()) {
            searchByCityName(lastManualCity);
        } else {
            checkLocationPermissionAndStart();
        }
    }

    private void setupFilterChips() {
        if (chipGroupFilters == null) return;

        Chip chipAll = findViewById(R.id.chipAll);
        Chip chipHospitals = findViewById(R.id.chipHospitals);
        Chip chipClinics = findViewById(R.id.chipClinics);
        Chip chipEmergency = findViewById(R.id.chipEmergency);

        chipGroupFilters.setOnCheckedStateChangeListener((group, checkedIds) -> {
            if (checkedIds.isEmpty()) return;
            int checkedId = checkedIds.get(0);
            updateChipStyles(chipAll, checkedId == R.id.chipAll);
            updateChipStyles(chipHospitals, checkedId == R.id.chipHospitals);
            updateChipStyles(chipClinics, checkedId == R.id.chipClinics);
            updateChipStyles(chipEmergency, checkedId == R.id.chipEmergency);
            applyCategoryFilter(checkedId);
        });
    }

    private void updateChipStyles(Chip chip, boolean isSelected) {
        if (chip == null) return;
        if (isSelected) {
            chip.setTextColor(0xFFFFFFFF);
            chip.setChipBackgroundColor(android.content.res.ColorStateList.valueOf(0xFF8E24AA));
            chip.setChipStrokeWidth(0f);
        } else {
            chip.setTextColor(0xFF8E24AA);
            chip.setChipBackgroundColor(android.content.res.ColorStateList.valueOf(0xFFF3E5F5));
            chip.setChipStrokeColor(android.content.res.ColorStateList.valueOf(0xFF8E24AA));
            chip.setChipStrokeWidth(2f);
        }
    }

    private void applyCategoryFilter(int checkedId) {
        if (masterHospitalList.isEmpty()) {
            hospitalAdapter.updateList(new ArrayList<>());
            return;
        }

        List<OsmHospital> filtered = new ArrayList<>();
        String currentSearch = searchHospitalInput.getText().toString().trim().toLowerCase(Locale.ROOT);

        for (OsmHospital h : masterHospitalList) {
            boolean matchesSearch = currentSearch.isEmpty()
                    || h.getName().toLowerCase(Locale.ROOT).contains(currentSearch)
                    || h.getAddress().toLowerCase(Locale.ROOT).contains(currentSearch)
                    || h.getSpecialty().toLowerCase(Locale.ROOT).contains(currentSearch);

            if (!matchesSearch) continue;

            if (checkedId == R.id.chipHospitals) {
                if ("Hospital".equalsIgnoreCase(h.getFacilityType())) filtered.add(h);
            } else if (checkedId == R.id.chipClinics) {
                if ("Clinic".equalsIgnoreCase(h.getFacilityType())) filtered.add(h);
            } else if (checkedId == R.id.chipEmergency) {
                if (h.getSpecialty().toLowerCase(Locale.ROOT).contains("emergency")) filtered.add(h);
            } else {
                filtered.add(h);
            }
        }

        hospitalAdapter.updateList(filtered);
        hospitalCountText.setText(filtered.size() + " found");

        if (filtered.isEmpty()) {
            rvNearbyHospitals.setVisibility(View.GONE);
            showEmptyOrErrorState(
                    "No matching hospitals found.",
                    "Try clearing the search query or selecting \"All Facilities\"."
            );
        } else {
            layoutEmptyError.setVisibility(View.GONE);
            rvNearbyHospitals.setVisibility(View.VISIBLE);
        }
    }

    private void filterHospitals() {
        int checkedChipId = chipGroupFilters != null ? chipGroupFilters.getCheckedChipId() : R.id.chipAll;
        applyCategoryFilter(checkedChipId);
    }

    private void setupRecyclerView() {
        rvNearbyHospitals.setLayoutManager(new LinearLayoutManager(this));
        hospitalAdapter = new NearbyHospitalAdapter(new ArrayList<>(), new NearbyHospitalAdapter.OnHospitalActionListener() {
            @Override
            public void onHospitalSelected(OsmHospital hospital, int position) {
                // Card highlight managed by adapter
            }

            @Override
            public void onDirectionsClicked(OsmHospital hospital) {
                openDirections(hospital);
            }

            @Override
            public void onCallClicked(OsmHospital hospital) {
                callHospital(hospital);
            }
        });
        rvNearbyHospitals.setAdapter(hospitalAdapter);
    }

    // =========================================================================
    // Location Permissions & GPS Handling
    // =========================================================================

    private boolean hasLocationPermission() {
        boolean fineGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
        boolean coarseGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
        return fineGranted || coarseGranted;
    }

    private void checkLocationPermissionAndStart() {
        if (hasLocationPermission()) {
            cardPermissionBanner.setVisibility(View.GONE);
            checkGpsAndFetchLocation();
        } else if (!hasRequestedPermissionOnStart) {
            hasRequestedPermissionOnStart = true;
            showPermissionRequiredBanner();
            locationPermissionLauncher.launch(new String[]{
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
            });
        } else {
            showPermissionRequiredBanner();
        }
    }

    private void showPermissionRequiredBanner() {
        showLoading(false, "");
        cardPermissionBanner.setVisibility(View.VISIBLE);
        tvBannerTitle.setText("Location Permission Required");
        tvBannerMessage.setText("Please enable location permission.");
        tvLocationStatus.setText("Location permission required");
        btnBannerAction.setText("Allow Location");
        btnBannerAction.setOnClickListener(v -> locationPermissionLauncher.launch(new String[]{
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION
        }));

        if (masterHospitalList.isEmpty()) {
            hospitalCountText.setText("Permission needed");
            showEmptyOrErrorState(
                    "Please enable location permission.",
                    "Allow location access to find hospitals near you, or tap \"Enter City\" to search manually."
            );
        }
    }

    private void showPermissionDeniedState() {
        showLoading(false, "");
        cardPermissionBanner.setVisibility(View.VISIBLE);
        tvBannerTitle.setText("Location Permission Denied");
        tvBannerMessage.setText("Please enable location permission.");
        tvLocationStatus.setText("Permission denied");
        btnBannerAction.setText("Enable in Settings");
        btnBannerAction.setOnClickListener(v -> {
            if (shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_FINE_LOCATION)) {
                locationPermissionLauncher.launch(new String[]{
                        Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION
                });
            } else {
                Intent intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
                intent.setData(Uri.fromParts("package", getPackageName(), null));
                startActivity(intent);
            }
        });

        masterHospitalList.clear();
        hospitalAdapter.updateList(new ArrayList<>());
        rvNearbyHospitals.setVisibility(View.GONE);
        hospitalCountText.setText("0 found");
        showEmptyOrErrorState(
                "Please enable location permission.",
                "Grant location access in settings, or enter your city manually to find hospitals."
        );
    }

    private void checkGpsAndFetchLocation() {
        LocationManager locationManager = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
        boolean gpsEnabled = false;
        boolean networkEnabled = false;

        if (locationManager != null) {
            try { gpsEnabled = locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER); } catch (Exception ignored) {}
            try { networkEnabled = locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER); } catch (Exception ignored) {}
        }

        if (!gpsEnabled && !networkEnabled) {
            showGpsDisabledState();
            return;
        }

        cardPermissionBanner.setVisibility(View.GONE);
        fetchCurrentLocation();
    }

    private void showGpsDisabledState() {
        showLoading(false, "");
        cardPermissionBanner.setVisibility(View.VISIBLE);
        tvBannerTitle.setText("Location Services Disabled");
        tvBannerMessage.setText("Please enable location services.");
        tvLocationStatus.setText("GPS disabled");
        btnBannerAction.setText("Enable Location");
        btnBannerAction.setOnClickListener(v -> startActivity(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)));

        if (masterHospitalList.isEmpty()) {
            rvNearbyHospitals.setVisibility(View.GONE);
            hospitalCountText.setText("GPS off");
            showEmptyOrErrorState(
                    "Please enable location services.",
                    "Turn on GPS/location services and tap Retry, or enter your city manually."
            );
        }
    }

    private void fetchCurrentLocation() {
        if (!hasLocationPermission()) {
            showPermissionRequiredBanner();
            return;
        }

        if (!isNetworkAvailable()) {
            showLoading(false, "");
            masterHospitalList.clear();
            hospitalAdapter.updateList(new ArrayList<>());
            rvNearbyHospitals.setVisibility(View.GONE);
            hospitalCountText.setText("Offline");
            showEmptyOrErrorState(
                    "Unable to connect. Please try again.",
                    "No internet connection detected. Check Wi-Fi or mobile data and tap Retry."
            );
            return;
        }

        layoutEmptyError.setVisibility(View.GONE);
        showLoading(true, "Finding nearby hospitals...");
        tvLocationStatus.setText("Acquiring current GPS coordinates...");

        cancelPendingLocationLookup();
        activeLocationTokenSource = new CancellationTokenSource();
        final boolean[] resolved = {false};

        locationTimeoutRunnable = () -> {
            if (!resolved[0]) {
                resolved[0] = true;
                Log.w(TAG, "Current GPS request timed out after " + LOCATION_TIMEOUT_MS + "ms; falling back to last known location.");
                if (activeLocationTokenSource != null) {
                    activeLocationTokenSource.cancel();
                }
                fallbackLastKnownLocation();
            }
        };
        mainHandler.postDelayed(locationTimeoutRunnable, LOCATION_TIMEOUT_MS);

        try {
            fusedLocationClient.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, activeLocationTokenSource.getToken())
                    .addOnSuccessListener(this, location -> {
                        if (resolved[0]) return;
                        resolved[0] = true;
                        cancelLocationTimeout();
                        if (location != null) {
                            onLocationObtained(location);
                        } else {
                            fallbackLastKnownLocation();
                        }
                    })
                    .addOnFailureListener(e -> {
                        if (resolved[0]) return;
                        resolved[0] = true;
                        cancelLocationTimeout();
                        Log.w(TAG, "FusedLocationClient error: " + e.getMessage());
                        fallbackLastKnownLocation();
                    });
        } catch (SecurityException se) {
            cancelPendingLocationLookup();
            showPermissionRequiredBanner();
        }
    }

    private void fallbackLastKnownLocation() {
        if (!hasLocationPermission()) {
            showPermissionRequiredBanner();
            return;
        }
        try {
            fusedLocationClient.getLastLocation()
                    .addOnSuccessListener(this, lastLocation -> {
                        if (lastLocation != null) {
                            onLocationObtained(lastLocation);
                        } else {
                            fallbackSystemLocationManager();
                        }
                    })
                    .addOnFailureListener(e -> fallbackSystemLocationManager());
        } catch (SecurityException se) {
            showPermissionRequiredBanner();
        }
    }

    private void fallbackSystemLocationManager() {
        try {
            LocationManager locationManager = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
            if (locationManager != null && hasLocationPermission()) {
                Location loc = locationManager.getLastKnownLocation(LocationManager.GPS_PROVIDER);
                if (loc == null) loc = locationManager.getLastKnownLocation(LocationManager.NETWORK_PROVIDER);
                if (loc == null) loc = locationManager.getLastKnownLocation(LocationManager.PASSIVE_PROVIDER);
                if (loc != null) {
                    onLocationObtained(loc);
                    return;
                }
            }
        } catch (SecurityException ignored) {}

        showLoading(false, "");
        tvLocationStatus.setText("GPS signal unavailable");
        if (masterHospitalList.isEmpty()) {
            rvNearbyHospitals.setVisibility(View.GONE);
            hospitalCountText.setText("Location unavailable");
            showEmptyOrErrorState(
                    "Unable to determine your GPS location.",
                    "Move to an open area and tap Retry, or tap \"Enter City\" to search nearby hospitals."
            );
        }
    }

    private void onLocationObtained(@NonNull Location location) {
        currentUserLocation = location;
        lastManualCity = null;
        double lat = location.getLatitude();
        double lon = location.getLongitude();

        Log.d(TAG, String.format(Locale.US, "User location obtained: lat=%.6f, lon=%.6f", lat, lon));
        tvLocationStatus.setText(String.format(Locale.US, "GPS: %.4f, %.4f", lat, lon));

        discoverNearbyHospitals(lat, lon);
    }

    // =========================================================================
    // Real Hospital API Discovery
    // =========================================================================

    private void discoverNearbyHospitals(double lat, double lon) {
        if (!isNetworkAvailable()) {
            showLoading(false, "");
            masterHospitalList.clear();
            hospitalAdapter.updateList(new ArrayList<>());
            rvNearbyHospitals.setVisibility(View.GONE);
            hospitalCountText.setText("Offline");
            showEmptyOrErrorState(
                    "Unable to connect. Please try again.",
                    "Please check your internet connection and tap Retry."
            );
            return;
        }

        showLoading(true, "Finding nearby hospitals...");
        layoutEmptyError.setVisibility(View.GONE);
        hospitalCountText.setText("Searching...");

        overpassService.fetchNearbyHospitals(lat, lon, new OverpassHospitalService.HospitalCallback() {
            @Override
            public void onSuccess(List<OsmHospital> hospitals, int searchRadiusMeters) {
                showLoading(false, "");
                handleDiscoveryResults(hospitals, searchRadiusMeters, null);
            }

            @Override
            public void onError(String errorMessage) {
                showLoading(false, "");
                masterHospitalList.clear();
                hospitalAdapter.updateList(new ArrayList<>());
                rvNearbyHospitals.setVisibility(View.GONE);
                hospitalCountText.setText("Error");
                showEmptyOrErrorState(
                        errorMessage != null && !errorMessage.isEmpty()
                                ? errorMessage
                                : "Unable to connect. Please try again.",
                        "Tap Retry to try again, or search by city name."
                );
            }
        });
    }

    private void showCitySearchDialog() {
        EditText input = new EditText(this);
        input.setHint("e.g. Hyderabad, Bengaluru, Mumbai");
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        if (lastManualCity != null) {
            input.setText(lastManualCity);
            input.setSelection(lastManualCity.length());
        }

        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        FrameLayout container = new FrameLayout(this);
        container.setPadding(pad, pad / 2, pad, 0);
        container.addView(input);

        new MaterialAlertDialogBuilder(this)
                .setTitle("Enter City or Area")
                .setMessage("Find real hospitals and clinics around a specific city or neighborhood:")
                .setView(container)
                .setPositiveButton("Search", (dialog, which) -> {
                    String city = input.getText().toString().trim();
                    if (city.isEmpty()) {
                        Toast.makeText(this, "Please enter a city or area name.", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    searchByCityName(city);
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void searchByCityName(String city) {
        if (!isNetworkAvailable()) {
            showLoading(false, "");
            showEmptyOrErrorState(
                    "Unable to connect. Please try again.",
                    "No internet connection detected. Check your network and tap Retry."
            );
            return;
        }

        lastManualCity = city;
        cardPermissionBanner.setVisibility(View.GONE);
        layoutEmptyError.setVisibility(View.GONE);
        showLoading(true, "Finding nearby hospitals...");
        tvLocationStatus.setText("Searching in " + city + "...");
        hospitalCountText.setText("Searching...");

        overpassService.fetchHospitalsByCity(city, new OverpassHospitalService.CitySearchCallback() {
            @Override
            public void onSuccess(List<OsmHospital> hospitals, double resolvedLat, double resolvedLon,
                                  String resolvedLabel, int searchRadiusMeters) {
                showLoading(false, "");
                tvLocationStatus.setText("City: " + resolvedLabel);

                // If we also have the user's real GPS location, compute distance from user's GPS
                if (currentUserLocation != null && hospitals != null) {
                    for (OsmHospital h : hospitals) {
                        float[] dist = new float[1];
                        Location.distanceBetween(
                                currentUserLocation.getLatitude(), currentUserLocation.getLongitude(),
                                h.getLatitude(), h.getLongitude(), dist);
                        h.setDistanceMeters(dist[0]);
                    }
                    Collections.sort(hospitals, Comparator.comparingDouble(OsmHospital::getDistanceMeters));
                }

                handleDiscoveryResults(hospitals, searchRadiusMeters, resolvedLabel);
            }

            @Override
            public void onError(String errorMessage) {
                showLoading(false, "");
                masterHospitalList.clear();
                hospitalAdapter.updateList(new ArrayList<>());
                rvNearbyHospitals.setVisibility(View.GONE);
                hospitalCountText.setText("Error");
                showEmptyOrErrorState(
                        errorMessage != null && !errorMessage.isEmpty()
                                ? errorMessage
                                : "Unable to connect. Please try again.",
                        "Check the city name or tap Retry."
                );
            }
        });
    }

    private void handleDiscoveryResults(List<OsmHospital> hospitals, int searchRadiusMeters, String cityLabel) {
        masterHospitalList.clear();
        if (hospitals != null) {
            masterHospitalList.addAll(hospitals);
        }

        if (masterHospitalList.isEmpty()) {
            hospitalAdapter.updateList(new ArrayList<>());
            rvNearbyHospitals.setVisibility(View.GONE);
            hospitalCountText.setText("0 found");
            String msg = cityLabel != null
                    ? "No hospitals found near " + cityLabel + "."
                    : "No hospitals found near your location.";
            showEmptyOrErrorState(msg, "Tap Retry or search another city or area.");
            return;
        }

        layoutEmptyError.setVisibility(View.GONE);
        rvNearbyHospitals.setVisibility(View.VISIBLE);
        applyCategoryFilter(chipGroupFilters != null ? chipGroupFilters.getCheckedChipId() : R.id.chipAll);
        hospitalCountText.setText(masterHospitalList.size() + " found (" + Math.max(1, searchRadiusMeters / 1000) + " km)");
        Toast.makeText(this, "Hospitals found.", Toast.LENGTH_SHORT).show();
    }

    // =========================================================================
    // Actions: Call & Directions
    // =========================================================================

    private void callHospital(OsmHospital hospital) {
        if (hospital.getPhone() != null && !hospital.getPhone().trim().isEmpty()) {
            try {
                Intent callIntent = new Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + hospital.getPhone().trim()));
                startActivity(callIntent);
            } catch (Exception e) {
                Toast.makeText(this, "Unable to open phone dialer.", Toast.LENGTH_SHORT).show();
            }
        } else {
            Toast.makeText(this, "Contact number not available for this hospital.", Toast.LENGTH_SHORT).show();
        }
    }

    private void openDirections(OsmHospital hospital) {
        if (hospital == null) return;
        Double originLat = currentUserLocation != null ? currentUserLocation.getLatitude() : null;
        Double originLng = currentUserLocation != null ? currentUserLocation.getLongitude() : null;
        String label = hospital.getName();
        if (hospital.getAddress() != null && !hospital.getAddress().isEmpty() && !hospital.getAddress().startsWith("Lat:")) {
            label = hospital.getName() + ", " + hospital.getAddress();
        }
        GoogleMapsHelper.openNavigation(this, originLat, originLng,
                hospital.getLatitude(), hospital.getLongitude(), label);
    }

    // =========================================================================
    // Network & UI Helpers
    // =========================================================================

    private boolean isNetworkAvailable() {
        ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return true;
        Network active = cm.getActiveNetwork();
        if (active == null) return false;
        NetworkCapabilities caps = cm.getNetworkCapabilities(active);
        return caps != null && (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                || caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
                || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET));
    }

    private void showEmptyOrErrorState(String title, String subtitle) {
        if (layoutEmptyError != null) {
            layoutEmptyError.setVisibility(View.VISIBLE);
            if (tvEmptyTitle != null) tvEmptyTitle.setText(title);
            if (tvEmptySubtitle != null) tvEmptySubtitle.setText(subtitle);
        }
    }

    private void showLoading(boolean show, String message) {
        if (layoutLoading != null) {
            layoutLoading.setVisibility(show ? View.VISIBLE : View.GONE);
            if (show && message != null && tvLoadingMessage != null) {
                tvLoadingMessage.setText(message);
            }
        }
    }

    private void cancelLocationTimeout() {
        if (locationTimeoutRunnable != null) {
            mainHandler.removeCallbacks(locationTimeoutRunnable);
            locationTimeoutRunnable = null;
        }
    }

    private void cancelPendingLocationLookup() {
        cancelLocationTimeout();
        if (activeLocationTokenSource != null) {
            activeLocationTokenSource.cancel();
            activeLocationTokenSource = null;
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        // If returning from Location Settings or App Settings and nothing is loaded yet, re-check
        if (masterHospitalList.isEmpty() && lastManualCity == null && hasLocationPermission()) {
            LocationManager lm = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
            boolean enabled = lm != null && (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)
                    || lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER));
            if (enabled && cardPermissionBanner.getVisibility() == View.VISIBLE) {
                cardPermissionBanner.setVisibility(View.GONE);
                fetchCurrentLocation();
            }
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        cancelPendingLocationLookup();
    }
}
