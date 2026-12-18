plugins {
    id("com.android.application")
    kotlin("android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

val privateAudio = providers.gradleProperty("cineviaLocalAudio").orNull == "true"

android {
    namespace = "tv.cinevia"
    compileSdk = 36
    defaultConfig {
        applicationId = "tv.cinevia"
        minSdk = 26
        targetSdk = 36
        versionCode = 9
        versionName = "0.1.8"
        buildConfigField("String", "VIDEO_SOURCE", "\"https://torrentio.strem.fun\"")
        buildConfigField("boolean", "PRIVATE_AUDIO", "false")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    buildTypes {
        getByName("debug") {
            buildConfigField("boolean", "PRIVATE_AUDIO", privateAudio.toString())
            // Only a public, credential-free add-on can be embedded in a local APK.
            val base = providers.environmentVariable("CINEVIA_VIDEO_SOURCE").orNull?.trimEnd('/')
            if (!base.isNullOrEmpty()) {
                require(
                    base.matches(
                        Regex("""https://[a-zA-Z0-9.-]+(?::[0-9]+)?(?:/[a-zA-Z0-9._=,-]+)*""")
                    )
                )
                buildConfigField("String", "VIDEO_SOURCE", "\"$base\"")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    lint { checkDependencies = true }
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

ksp { arg("room.schemaLocation", "$projectDir/schemas") }

dependencies {
    implementation(project(":core"))
    // Optional decoder for private TV testing only. No release or shared build dependency.
    if (privateAudio) debugRuntimeOnly("org.jellyfin.media3:media3-ffmpeg-decoder:1.8.0+1")
    implementation(platform("androidx.compose:compose-bom:2025.10.01"))
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.tv:tv-material:1.0.1")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.9.4")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.datastore:datastore-preferences:1.1.7")
    implementation("androidx.room:room-runtime:2.8.3")
    implementation("androidx.room:room-ktx:2.8.3")
    ksp("androidx.room:room-compiler:2.8.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    for (module in
        listOf("exoplayer", "exoplayer-hls", "exoplayer-dash", "ui", "datasource-okhttp")) {
        implementation("androidx.media3:media3-$module:1.8.0")
    }
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.4.1")
}
