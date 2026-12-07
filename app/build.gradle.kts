import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Persistent signing key in the project's .local/ (never the default debug
// keystore, which is regenerated when the build machine is replaced).
val signingPropsFile = rootProject.file(".local/signing.properties")
val signingProps = Properties().apply {
    if (signingPropsFile.exists()) signingPropsFile.inputStream().use { load(it) }
}
val hasPersistentSigning = signingPropsFile.exists() &&
    rootProject.file(".local/migakeru.keystore").exists()

android {
    namespace = "com.taigashinohara.migakeru"
    compileSdk = 36
    buildToolsVersion = "35.0.0"

    defaultConfig {
        applicationId = "com.taigashinohara.migakeru"
        minSdk = 26
        targetSdk = 35
        versionCode = 30
        versionName = "0.16.1"
    }

    signingConfigs {
        if (hasPersistentSigning) {
            create("persistent") {
                storeFile = rootProject.file(".local/migakeru.keystore")
                storePassword = signingProps.getProperty("storePassword")
                keyAlias = signingProps.getProperty("keyAlias")
                keyPassword = signingProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            if (hasPersistentSigning) signingConfig = signingConfigs.getByName("persistent")
        }
        release {
            // v0.16.0: R8 stays OFF, explicitly — with it on, R8 rewrites
            // the ML Kit GenAI classes and on-device generation silently
            // dies on real hardware (proven on アイデアホリホリ).
            isMinifyEnabled = false
            isShrinkResources = false
            if (hasPersistentSigning) signingConfig = signingConfigs.getByName("persistent")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }
}

android {
    testOptions {
        // Robolectric needs the merged resources to launch the activity.
        unitTests.isIncludeAndroidResources = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.health.connect:connect-client:1.1.0")
    // v0.16.0: on-device AI (Gemini Nano via ML Kit GenAI Prompt) for
    // the buddy's line. Same version proven on personal-color-check.
    implementation("com.google.mlkit:genai-prompt:1.0.0-beta5")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    testImplementation("junit:junit:4.13.2")
    // Pre-delivery UI verification on the JVM (no emulator in the build VM):
    // Robolectric launches the real activity; Roborazzi screenshots it.
    // See docs/UI_VERIFICATION.md.
    testImplementation("org.robolectric:robolectric:4.16.1")
    testImplementation("io.github.takahirom.roborazzi:roborazzi:1.40.0")
}

// In this build VM, loopback TCP via IPv6 is intercepted and breaks the
// Gradle test worker; force IPv4 for the test JVM.
tasks.withType<Test>().configureEach {
    jvmArgs("-Djava.net.preferIPv4Stack=true")
    maxHeapSize = "1536m"
    // Robolectric resolves its android-all runtime at test time. In the
    // author's build VM the test JVM has no usable network, so it uses the
    // pre-downloaded jars in .local/robolectric-deps/ (offline mode). The
    // directory can be overridden with ROBOLECTRIC_DEPS_DIR (e.g. in a git
    // worktree, which has no .local/). Where no such directory exists (CI,
    // fresh clones) Robolectric downloads from Maven Central as usual.
    val robolectricDeps = System.getenv("ROBOLECTRIC_DEPS_DIR")?.let { file(it) }
        ?: rootProject.file(".local/robolectric-deps")
    if (robolectricDeps.isDirectory) {
        systemProperty("robolectric.offline", "true")
        systemProperty("robolectric.dependency.dir", robolectricDeps.absolutePath)
    }
    // Deterministic screenshots: pin the timezone (the sandbox clock is
    // fixed, so the date line and greeting render identically each run).
    systemProperty("user.timezone", "Asia/Tokyo")
    // Roborazzi: verify against goldens by default; re-record with
    // ROBORAZZI_RECORD=1 in the environment.
    val record = System.getenv("ROBORAZZI_RECORD") == "1"
    systemProperty("roborazzi.test.record", record.toString())
    systemProperty("roborazzi.test.verify", (!record).toString())
    // The goldens and the record switch are test inputs: without them Gradle
    // treats the task as UP-TO-DATE after a golden is edited or replaced and
    // the comparison silently never runs.
    inputs.dir("src/test/screenshots").withPropertyName("goldens")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.property("roborazziRecord", record)
}
