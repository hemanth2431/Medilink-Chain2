import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    id("com.google.gms.google-services")
}

// Read local.properties safely
val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) load(f.inputStream())
}
val rawSupabaseUrl: String = localProps.getProperty("SUPABASE_URL", localProps.getProperty("supabase.url", System.getenv("SUPABASE_URL") ?: "https://jpnnsyatozetlgkwchuy.supabase.co")).trim().trimEnd('/')
val supabaseUrl: String = listOf("/rest/v1", "/storage/v1", "/auth/v1", "/realtime/v1")
    .fold(rawSupabaseUrl) { acc, suffix -> if (acc.endsWith(suffix, ignoreCase = true)) acc.dropLast(suffix.length) else acc }
    .trimEnd('/')
val supabaseAnonKey: String = localProps.getProperty("SUPABASE_ANON_KEY", localProps.getProperty("supabase.publishable.key", System.getenv("SUPABASE_ANON_KEY") ?: "sb_publishable_rlpcxBn8tKCobSjYQJFrvw_p-U2ZzM8")).trim()
val mapsApiKey: String = localProps.getProperty("MAPS_API_KEY", localProps.getProperty("google.maps.key", System.getenv("MAPS_API_KEY") ?: ""))
val smtpUser: String = localProps.getProperty("SMTP_USER", System.getenv("SMTP_USER") ?: "")
val smtpPass: String = localProps.getProperty("SMTP_PASS", System.getenv("SMTP_PASS") ?: "")
val resendApiKey: String = localProps.getProperty("RESEND_API_KEY", System.getenv("RESEND_API_KEY") ?: "")

android {
    namespace = "com.example.medilinkchain"

    compileSdk = 35

    defaultConfig {
        applicationId = "com.example.medilinkchain"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner =
            "androidx.test.runner.AndroidJUnitRunner"

        // Inject Supabase URL and anon key from local.properties into BuildConfig
        buildConfigField("String", "SUPABASE_URL", "\"$supabaseUrl\"")
        buildConfigField("String", "SUPABASE_ANON_KEY", "\"$supabaseAnonKey\"")

        // Inject Google Maps API key into BuildConfig and Manifest placeholders
        buildConfigField("String", "MAPS_API_KEY", "\"$mapsApiKey\"")
        manifestPlaceholders["MAPS_API_KEY"] = mapsApiKey

        // Inject Email OTP delivery settings from local.properties
        buildConfigField("String", "SMTP_USER", "\"$smtpUser\"")
        buildConfigField("String", "SMTP_PASS", "\"$smtpPass\"")
        buildConfigField("String", "RESEND_API_KEY", "\"$resendApiKey\"")
    }

    buildTypes {
        release {
            isMinifyEnabled = false

            proguardFiles(
                getDefaultProguardFile(
                    "proguard-android-optimize.txt"
                ),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    buildFeatures {
        buildConfig = true
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

dependencies {

    implementation(libs.activity.ktx)
    implementation(libs.appcompat)
    implementation(libs.constraintlayout)
    implementation(libs.material)
    implementation("androidx.biometric:biometric:1.1.0")

    testImplementation(libs.junit)

    androidTestImplementation(libs.espresso.core)
    androidTestImplementation(libs.ext.junit)

    // Firebase
    implementation(
        platform(
            "com.google.firebase:firebase-bom:33.5.1"
        )
    )

    implementation("com.google.firebase:firebase-auth")
    implementation("com.google.firebase:firebase-firestore")

    // Firebase Storage removed
    // implementation("com.google.firebase:firebase-storage")

    // Supabase / HTTP
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // JSON
    implementation("org.json:json:20240303")

    // QR Code
    implementation(
        "com.journeyapps:zxing-android-embedded:4.3.0"
    )

    implementation(
        "com.google.zxing:core:3.5.1"
    )

    // Google Maps & Location Services
    implementation("com.google.android.gms:play-services-maps:19.0.0")
    implementation(
        "com.google.android.gms:play-services-location:21.0.1"
    )

    // OpenStreetMap removed — list-based hospital UI uses no embedded map
}
