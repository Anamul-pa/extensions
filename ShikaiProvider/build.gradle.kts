import com.lagradost.cloudstream3.gradle.CloudstreamExtension

plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

android {
    compileSdk = 34
    namespace = "com.shikai"

    defaultConfig {
        minSdk = 21
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }

    kotlinOptions {
        jvmTarget = "1.8"
    }
}

dependencies {
    val cloudstream by configurations
    cloudstream("com.lagradost.cloudstream3:cloudstream:pre-release")
    implementation("org.json:json:20240303")
}

configure<CloudstreamExtension> {
    description = "Watch Anime with Sub & Dub from Shikai"
    status = 1
    tvTypes = listOf("Anime", "TvSeries", "Movie")
    language = "en"
    iconUrl = "https://shikai.biz/favicon-512x512.png"
}
