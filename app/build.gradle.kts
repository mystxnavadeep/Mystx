plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.gms.google-services")
}

val baseVersion = "2.0"

android {
    namespace = "com.mystx.app"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.mystx.app"
        minSdk = 23
        targetSdk = 37
        versionCode = (project.findProperty("versionCode") as String?)?.toIntOrNull() ?: 1
        versionName = (project.findProperty("versionName") as String?) ?: "$baseVersion-dev"
        buildConfigField("boolean", "ENABLE_UPDATER", (project.findProperty("playStore") == null).toString())
        val unityGameId = ((project.findProperty("unityGameId") as String?) ?: System.getenv("UNITY_GAME_ID") ?: "").ifBlank { "800455865" }.replace("\"", "")
        val unityPlacement = ((project.findProperty("unityRewardedPlacement") as String?) ?: System.getenv("UNITY_REWARDED_PLACEMENT") ?: "").ifBlank { "BP_Rewarded_Android" }.replace("\"", "")
        val unityTestMode = ((project.findProperty("unityTestMode") as String?) ?: System.getenv("UNITY_TEST_MODE") ?: "false").equals("true", ignoreCase = true)
        buildConfigField("String", "UNITY_GAME_ID", "\"$unityGameId\"")
        buildConfigField("String", "UNITY_REWARDED_PLACEMENT", "\"$unityPlacement\"")
        buildConfigField("boolean", "UNITY_TEST_MODE", unityTestMode.toString())

        // Ship exactly the locales that exist in res/, and nothing else.
        //
        // Derived from the directory listing on purpose. The previous hand-written
        // `resourceConfigurations` allow-list of 7 locales silently discarded the 43
        // translations contributed in #104 — they sat in the repo, were kept green by CI lint,
        // and never reached a single user, while issue #100 was answered with "Done — Italian
        // added". Deriving the list means a new values-<locale>/ ships the moment it lands, so
        // that failure mode cannot come back.
        //
        // The filter is still worth having: without it AndroidX/Compose contributes its own
        // strings for ~30 further locales that Mystx does not translate, for ~64KB of APK
        // in languages the app cannot actually speak.
        //
        // Deliberately NOT translated (removed in this commit): bn, gu, kn, ml, mr, pa, ta, te,
        // ur, fil. English is an official language in India, Pakistan and the Philippines and is
        // the default for technology there, so native-language phone UI is the exception rather
        // than the norm — especially among users who sideload an APK and paste an API key from
        // an English-only provider console. Hindi is kept as the one Indian language with broad
        // native-UI adoption. Re-add a directory and it ships automatically.
        val locales = file("src/main/res").listFiles().orEmpty()
            .filter { it.isDirectory && it.name.startsWith("values-") && it.name != "values-night" }
            .map { it.name.removePrefix("values-") }
        androidResources.localeFilters += (listOf("en") + locales)
    }

    androidResources {
        // Generates <locale-config> from the locales in res/ and references it from the
        // manifest, which is what lets Android 13+ users pick a per-app language in
        // Settings > Apps > Mystx > Language. Without it a heavily localized app is
        // still stuck following the system language.
        generateLocaleConfig = true
    }

    signingConfigs {
        val ksFile = System.getenv("KEYSTORE_FILE")
        val ksPassword = System.getenv("KEYSTORE_PASSWORD")
        val ksAlias = System.getenv("KEY_ALIAS")
        val ksKeyPassword = System.getenv("KEY_PASSWORD")
        if (ksFile != null && ksPassword != null && ksAlias != null && ksKeyPassword != null) {
            create("release") {
                storeFile = file(ksFile)
                storePassword = ksPassword
                keyAlias = ksAlias
                keyPassword = ksKeyPassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.findByName("release")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        // Installable side by side with a stable release: a different applicationId means
        // Android treats it as a separate app, so testing a pull request never touches the
        // installed stable build, its API keys, its commands or its accessibility setting.
        //
        // Shrunk and non-debuggable like release (a debuggable accessibility service is not
        // something to hand out), but signed with the local debug key so pull requests from
        // forks can build it without access to the release signing secrets.
        //
        // The label and icon are overridden in src/preview/res so the two are told apart on
        // the launcher and in Settings > Accessibility.
        create("preview") {
            initWith(getByName("release"))
            applicationIdSuffix = ".preview"
            if (!file("src/preview/google-services.json").isFile) {
                resValue("string", "default_web_client_id", "")
            }
            buildConfigField("boolean", "ENABLE_UPDATER", "false")
            buildConfigField("boolean", "UNITY_TEST_MODE", "true")
            versionNameSuffix = "-preview"
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions { unitTests.isIncludeAndroidResources = true }
    buildFeatures {
        compose = true
        buildConfig = true
        resValues = true
    }
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
    lint {
        disable += setOf("MissingTranslation", "LocalContextGetResourceValueCall")
        abortOnError = true
    }
    packaging {
        resources {
            excludes += setOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "/META-INF/DEPENDENCIES",
                "/META-INF/INDEX.LIST",
                "/META-INF/*.kotlin_module",
                "/META-INF/versions/**",
                "DebugProbesKt.bin",
                "kotlin-tooling-metadata.json",
                "kotlin/**",
                "META-INF/com.android.tools/**"
            )
        }
    }
}

// The main Google configuration only registers com.mystx.app. A preview installs under
// its own package and can use Google services when given its own client configuration.
if (!file("src/preview/google-services.json").isFile) {
    tasks.matching { it.name == "processPreviewGoogleServices" }.configureEach { enabled = false }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("androidx.webkit:webkit") {
        version { strictly("1.15.0") }
        because("The 1.18.0 release requires API 24. Mystx supports API 23.")
    }
    implementation("androidx.core:core-ktx") {
        version { strictly("1.19.0") }
        because("The 1.20.0 release requires API 24. Mystx supports API 23.")
    }
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.11.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation(platform(create("androidx.compose:compose-bom") {
        version { strictly("2026.06.01") }
        because("The 2026.12.00 release requires API 24. Mystx supports API 23.")
    }))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.navigation:navigation-compose") {
        version { strictly("2.9.8") }
        because("The 2.10.2 release requires API 24. Mystx supports API 23.")
    }
    implementation("com.google.android.material:material:1.14.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.work:work-runtime") {
        version { strictly("2.11.2") }
        because("WorkManager 2.12 requires API 24. Mystx also supports Android 6 (API 23).")
    }
    implementation("androidx.startup:startup-runtime:1.2.0")

    implementation(platform(create("com.google.firebase:firebase-bom") {
        version { strictly("34.7.0") }
        because("The 35.3.0 release requires API 24. Mystx supports API 23.")
    }))
    implementation("com.google.firebase:firebase-messaging")
    implementation("com.google.mlkit:text-recognition:16.0.1")
    implementation("com.google.mlkit:text-recognition-devanagari:16.0.1")
    implementation("com.google.mlkit:barcode-scanning:17.3.0")
    implementation("androidx.credentials:credentials:1.6.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.6.0")
    implementation("com.google.android.libraries.identity.googleid:googleid") {
        version { strictly("1.1.1") }
        because("The 1.2.1 release requires API 24. Mystx supports API 23.")
    }
    implementation("com.unity3d.ads:unity-ads:4.22.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric") {
        version { strictly("4.16.1") }
        because("The minimum SDK tests need the API 23 runtime removed in newer Robolectric versions.")
    }
    testImplementation("androidx.test:core-ktx:1.7.0")
}


// Resolve the test SDKs through Gradle so CI can cache them and the JVM tests
// don't need to fetch hundreds of MB from Maven during test execution.
// Each API level needs its own configuration to avoid version conflict resolution.
val testSdkDirectory = layout.buildDirectory.dir("robolectric-sdks")
val testSdks = listOf(
    "6.0.1_r3-robolectric-r1-i7", // API 23
    "9-robolectric-4913185-2-i7", // API 28
    "11-robolectric-6757853-i7", // API 30
    "13-robolectric-9030017-i7", // API 33
).map { sdk ->
    configurations.detachedConfiguration(
        dependencies.create("org.robolectric:android-all-instrumented:$sdk@jar")
    )
}
val prepareTestSdks = tasks.register<Sync>("prepareTestSdks") {
    from(testSdks)
    into(testSdkDirectory)
}
tasks.withType<Test>().configureEach {
    dependsOn(prepareTestSdks)
    inputs.dir(testSdkDirectory)
    systemProperty("robolectric.dependency.dir", testSdkDirectory.get().asFile.absolutePath)
}
