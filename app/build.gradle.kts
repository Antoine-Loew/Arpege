plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Version de NewPipeExtractor : le workflow CI passe la dernière release automatiquement.
val npeVersion = (findProperty("npeVersion") as String?)?.takeIf { it.isNotBlank() && it != "null" } ?: "v0.26.5"

android {
    namespace = "fr.bgtube"
    compileSdk = 36

    defaultConfig {
        applicationId = "fr.bgtube"
        minSdk = 28 // Android 9 : nécessaire pour la rotation de clé de signature
        targetSdk = 35
        versionCode = (findProperty("versionCode") as String?)?.toIntOrNull() ?: 1
        versionName = "0.${versionCode}"
        // Dépôt GitHub où chercher les mises à jour (la CI passe le sien : un fork vérifie son propre dépôt)
        val updateRepo = (findProperty("updateRepo") as String?)?.takeIf { it.matches(Regex("[\\w.-]+/[\\w.-]+")) }
            ?: "Antoine-Loew/Bgtube"
        buildConfigField("String", "UPDATE_REPO", "\"$updateRepo\"")
    }

    buildTypes {
        // L'APK publié est une version "release" (non débogable). Il est signé par la CI
        // avec la clé privée stockée dans les secrets GitHub, jamais dans le repo.
        release {
            // Réduction du code et des ressources inutilisés (APK beaucoup plus léger)
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging {
        resources {
            excludes += setOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
                "META-INF/*.kotlin_module",
            )
        }
    }
}

dependencies {
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs_nio:2.1.5")

    // Extraction YouTube / YouTube Music (même lib que NewPipe)
    implementation("com.github.teamnewpipe:NewPipeExtractor:$npeVersion")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // Lecture en arrière-plan + notification + contrôles écran verrouillé
    val media3 = "1.10.1"
    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-exoplayer-hls:$media3")
    implementation("androidx.media3:media3-session:$media3")
    implementation("androidx.media3:media3-datasource-okhttp:$media3")
    implementation("androidx.media3:media3-database:$media3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-guava:1.10.2")

    // Interface
    implementation(platform("androidx.compose:compose-bom:2026.04.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core:1.7.8")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.4")
    implementation("io.coil-kt:coil-compose:2.7.0")
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}
