import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("io.github.takahirom.roborazzi")
}

val keystoreProperties = Properties().apply {
    val file = rootProject.file("keystore.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}

android {
    namespace = "io.github.veritasx1.limail"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.veritasx1.limail"
        minSdk = 26
        targetSdk = 35
        versionCode = 31
        versionName = "0.2f"
    }

    signingConfigs {
        create("release") {
            if (keystoreProperties.isNotEmpty()) {
                storeFile = rootProject.file(keystoreProperties["storeFile"] as String)
                storePassword = keystoreProperties["storePassword"] as String
                keyAlias = keystoreProperties["keyAlias"] as String
                keyPassword = keystoreProperties["keyPassword"] as String
            }
        }
    }

    buildTypes {
        // The test builds live next to the real LiMail on the phone (Olaf 08.10.: a usable LiMail of his own), like LiCal Test.
        debug {
            applicationIdSuffix = ".test"
            manifestPlaceholders["appLabel"] = "LiMail Test"
        }
        release {
            manifestPlaceholders["appLabel"] = "LiMail"
            if (project.hasProperty("probe")) applicationIdSuffix = ".probe"
            signingConfig = if (keystoreProperties.isNotEmpty()) signingConfigs.getByName("release") else signingConfigs.getByName("debug")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        // Abnahme (card 45ec0bca, Michelle 08.10.): the release build (R8, not debuggable) under the test app's name and
        // debug key – speed is measured on the real app, not on the interpreter of a debuggable one. It replaces the test
        // app on the phone; profileable, so simpleperf and gfxinfo still see into it.
        create("abnahme") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            applicationIdSuffix = ".test"
            manifestPlaceholders["appLabel"] = "LiMail Test"
            matchingFallbacks += listOf("release")
            isProfileable = true
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    // Bewegungen aller Li-Apps (card f97a1bd3): LiMaterial als gemeinsamer Quellordner (~/LiMaterial/README.md)
    sourceSets["main"].java.srcDirs(
        "../../../LiMaterial/kern/src",
        "../../../LiMaterial/compose/src",
    )

    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            // Tests check the German texts (the source language) – regardless of the computer's locale.
            it.systemProperty("limail.language", (project.findProperty("lang") as String?) ?: "de")
            it.systemProperty("robolectric.pixelCopyRenderMode", "hardware")
            // GreenMail makes its TLS certificate on start – slower than its default 2 s on this laptop.
            it.systemProperty("greenmail.startup.timeout", "20000")
            (project.findProperty("shots") as String?)?.let { folder -> it.systemProperty("limail.shots", folder) }
        }
    }

    packaging {
        resources.excludes.addAll(listOf("/META-INF/{AL2.0,LGPL2.1}", "/META-INF/LICENSE.md", "/META-INF/NOTICE.md", "/META-INF/versions/9/OSGI-INF/MANIFEST.MF"))
    }
}

// The translations: one catalogue for both apps, kept with the Ubuntu app.
val copyLocale by tasks.registering(Sync::class) {
    from(rootProject.file("../linux/limail/locale")) { include("*.json") }
    into(layout.buildDirectory.dir("generated/locale/locale"))
}
android.sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("generated/locale"))
// Anmelden mit Google/Microsoft (card a6a0b680): the same app registrations as the Ubuntu app.
val copyOAuthClients by tasks.registering(Sync::class) {
    from(rootProject.file("../linux/limail")) { include("oauth_clients.json") }
    from(rootProject.file("../shared/newsletter")) { include("vorlagen.json") }
    from(rootProject.file("../shared/hilfe")) { include("hilfe.json") }
    from(rootProject.file("../shared/lizenzen")) { include("lizenzen.json") }   // Lizenzseite (card 91b79ccc)
    into(layout.buildDirectory.dir("generated/oauth"))
}
android.sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("generated/oauth"))
tasks.named("preBuild") { dependsOn(copyLocale, copyOAuthClients) }

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.06.00")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.6")
    // Postausgang: sends waiting mails once the phone is online again – on the phone itself, no Google services.
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    // Startbildschirm-Widget (card 3d9689c6).
    implementation("androidx.glance:glance-appwidget:1.1.1")
    testImplementation("androidx.work:work-testing:2.9.1")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.foundation:foundation")
    // IMAP and SMTP: Jakarta Mail (Eclipse Angus) – the user's own mail servers, nothing in between.
    implementation("org.eclipse.angus:angus-mail:2.0.3")
    // DNS SRV records (RFC 6186) for finding a domain's mail servers – Android has no API for them.
    implementation("dnsjava:dnsjava:3.6.3")
    // The mails on the phone: SQLCipher (encrypted SQLite); tests use Android's own SQLite through the same interface.
    implementation("net.zetetic:sqlcipher-android:4.6.1@aar")
    implementation("androidx.sqlite:sqlite:2.4.0")
    // HTML mails are taken apart and made safe before the WebView sees them (no scripts, no trackers).
    implementation("org.jsoup:jsoup:1.18.3")
    // Formatieren (fett, kursiv, Listen …) im Verfassen-Blatt – quelloffen (Apache 2.0), ohne Netz- oder Tracking-Teile.
    implementation("com.mohamedrejeb.richeditor:richeditor-compose:1.0.0-rc13")
    // Verschlüsselung und Signatur (card a43b03f3): S/MIME with Bouncy Castle (CMS), OpenPGP with PGPainless – both
    // open source (MIT / Apache 2.0), no network parts; the same standards as Thunderbird and Apple Mail.
    implementation("org.bouncycastle:bcpkix-jdk18on:1.82")
    implementation("org.pgpainless:pgpainless-core:1.7.7")
    testImplementation("androidx.sqlite:sqlite-framework:2.4.0")
    testImplementation("androidx.test:core:1.6.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.13")
    testImplementation("io.github.takahirom.roborazzi:roborazzi:1.32.2")
    testImplementation("io.github.takahirom.roborazzi:roborazzi-compose:1.32.2")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    // An IMAP/SMTP server inside the tests: invented mails only, never real ones.
    testImplementation("com.icegreen:greenmail-junit4:2.1.3")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

// Mike (M1) hat nur JDK 21: Kotlin passend zu compileOptions auf 17 (wie LiDio).
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
