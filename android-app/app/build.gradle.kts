plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.lyon1.calendar"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.lyon1.calendar"
        minSdk = 34
        targetSdk = 34
        versionCode = (System.getenv("APP_VERSION_CODE")?.toIntOrNull() ?: 220)
        versionName = (System.getenv("APP_VERSION_NAME")?.takeIf { it.isNotBlank() } ?: "2.2.0")
    }

    buildFeatures {
        buildConfig = true
    }

    androidResources {
        ignoreAssetsPattern = "!.svn:!.git:!.ds_store:!*.scc:!CVS:!thumbs.db:!picasa.ini:!*~"
    }

    signingConfigs {
        create("release") {
            val keystorePath = System.getenv("KEYSTORE_PATH")
            if (!keystorePath.isNullOrBlank()) {
                storeFile = file(keystorePath)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS")
                keyPassword = System.getenv("KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isDebuggable = false
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            val keystorePath = System.getenv("KEYSTORE_PATH")
            if (!keystorePath.isNullOrBlank()) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    sourceSets.named("main") {
        java.srcDir(rootProject.file("../android-widget"))
        res.srcDir(rootProject.file("../android-widget/res"))
    }

    packaging {
        resources {
            excludes += listOf(
                "META-INF/NOTICE.md",
                "META-INF/LICENSE.md",
                "META-INF/DEPENDENCIES"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        // Keep Android's bundled lint and R8 compatible with the emitted Kotlin metadata.
        languageVersion.set(org.jetbrains.kotlin.gradle.dsl.KotlinVersion.KOTLIN_2_0)
        apiVersion.set(org.jetbrains.kotlin.gradle.dsl.KotlinVersion.KOTLIN_2_0)
    }
}

dependencies {
    implementation("org.jetbrains.kotlin:kotlin-stdlib:2.0.21")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.activity:activity-ktx:1.9.1")
    implementation("androidx.webkit:webkit:1.11.0")
    implementation("androidx.security:security-crypto:1.1.0")
    implementation("com.google.crypto.tink:tink-android:1.17.0")
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation(project(":mail-provider"))
    implementation("jakarta.mail:jakarta.mail-api:2.1.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    testImplementation("junit:junit:4.13.2")
}

tasks.register("listAuditDependencies") {
    doLast {
        val audited = listOf(
            configurations.getByName("releaseRuntimeClasspath"),
            project(":mail-provider").configurations.getByName("upstreamBinary"),
            rootProject.buildscript.configurations.getByName("classpath")
        )
        val coordinates = audited.flatMap { configuration ->
            configuration.incoming.resolutionResult.allComponents.mapNotNull { it.moduleVersion }
        }.filter { it.group.isNotBlank() }
            .map { "${it.group}:${it.name}:${it.version}" }
            .distinct()
            .sorted()
        coordinates.forEach { println("DOUAPP-MAVEN $it") }
    }
}
