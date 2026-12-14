import com.vanniktech.maven.publish.AndroidSingleVariantLibrary
import com.vanniktech.maven.publish.JavadocJar
import com.vanniktech.maven.publish.SourcesJar
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion

plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
    id("com.vanniktech.maven.publish")
}

android {
    namespace = "ai.nexmail.push"
    compileSdk = 36
    defaultConfig { minSdk = 24 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

// `./gradlew publishToMavenCentral` uploads a release. It goes out only when someone
// then presses Publish at central.sonatype.com/publishing/deployments.
mavenPublishing {
    configure(AndroidSingleVariantLibrary(javadocJar = JavadocJar.Empty(), sourcesJar = SourcesJar.Sources(), variant = "release"))
    publishToMavenCentral()
    // A build without the signing key can still publish to this machine.
    if (providers.gradleProperty("signingInMemoryKey").isPresent) signAllPublications()
    coordinates("ai.nexmail", "push", "0.1.0")
    pom {
        name = "nexmail push for Android"
        description = "App push through nexmail"
        url = "https://nexmail.ai"
        licenses { license { name = "MIT"; url = "https://opensource.org/license/mit" } }
        developers { developer { name = "NexMail, Inc."; url = "https://nexmail.ai" } }
        scm {
            url = "https://github.com/nexmail-ai/nexmail-android"
            connection = "scm:git:https://github.com/nexmail-ai/nexmail-android.git"
        }
    }
}

kotlin {
    explicitApi()
    compilerOptions {
        jvmTarget = JvmTarget.JVM_11
        // Apps on an older Kotlin can still use the library.
        languageVersion = KotlinVersion.KOTLIN_2_0
        apiVersion = KotlinVersion.KOTLIN_2_0
    }
}

dependencies {
    implementation("com.google.firebase:firebase-messaging:26.0.3")
    implementation("androidx.core:core:1.16.0")
    testImplementation("junit:junit:4.13.2")
    // Android's own org.json is a stub in local tests.
    testImplementation("org.json:json:20260814")
}

// Switches in Google's library that this SDK must never set: they would export
// delivery data to Google, or replace the push tokens nexmail sends to. The
// test app's manifest is checked because it has our dependencies' merged in.
val checkGoogleSwitches = tasks.register("checkGoogleSwitches") {
    val manifest = layout.buildDirectory.file(
        "intermediates/packaged_manifests/debugAndroidTest/processDebugAndroidTestManifest/AndroidManifest.xml",
    )
    dependsOn("processDebugAndroidTestManifest")
    inputs.file(manifest)
    doLast {
        val text = manifest.get().asFile.readText()
        listOf(
            "delivery_metrics_exported_to_big_query_enabled",
            "firebase_messaging_installation_id_enabled",
        ).forEach { check(it !in text) { "$it must not be set by this SDK" } }
    }
}
tasks.named("check") { dependsOn(checkGoogleSwitches) }
