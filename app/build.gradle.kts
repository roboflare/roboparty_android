import org.gradle.api.tasks.testing.Test
import org.gradle.testing.jacoco.tasks.JacocoCoverageVerification
import org.gradle.testing.jacoco.tasks.JacocoReport
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    jacoco
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.hilt.android)
    alias(libs.plugins.ksp)
}

android {
    namespace = "io.github.roboflare.roboparty.android"
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }

    defaultConfig {
        applicationId = "io.github.roboflare.roboparty.android"
        minSdk = 26
        targetSdk = 37
        versionCode = 6
        versionName = "0.6.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        debug {
            enableUnitTestCoverage = true
        }
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests.all(Test::useJUnitPlatform)
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":protocol"))
    implementation(project(":roboparty-client"))
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.activity.compose)
    implementation(libs.activity.ktx)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    ksp(libs.kotlin.metadata.jvm)

    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)

    testImplementation(kotlin("test-junit5"))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)

    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.espresso.core)
}

val debugClassesDir = layout.buildDirectory
    .dir("intermediates/built_in_kotlinc/debug/compileDebugKotlin/classes")
    .get().asFile
val debugExecFile = layout.buildDirectory
    .file("outputs/unit_test_code_coverage/debugUnitTest/testDebugUnitTest.exec")
val coverageClasses = files(
    fileTree(debugClassesDir) {
        include("**/*.class")
        exclude(
            // Compose composables and Hilt wiring need instrumentation tests, not JVM unit tests.
            "**/ui/ControlScreen*",
            "**/ui/Joystick*",
            "**/ui/PairScreen*",
            "**/ui/RoboPartyScreen*",
            "**/ui/TelemetryPanel*",
            "**/ui/ComposableSingletons*",
            "**/ui/theme/**",
            "**/di/**",
            "**/MainActivity*",
            "**/RoboPartyApp*",
            "**/Hilt_*",
            "**/*_Factory*",
            "**/*_HiltModules*",
            "**/*_HiltComponents*",
            "**/dagger/**",
        )
    },
)

tasks.named("check") {
    dependsOn("jacocoTestCoverageVerification")
}

tasks.register<JacocoReport>("jacocoTestReport") {
    dependsOn(tasks.named("testDebugUnitTest"))
    reports {
        xml.required.set(true)
        html.required.set(true)
    }
    sourceDirectories.setFrom(files("src/main/kotlin"))
    classDirectories.setFrom(coverageClasses)
    executionData.setFrom(debugExecFile)
}

tasks.register<JacocoCoverageVerification>("jacocoTestCoverageVerification") {
    dependsOn(tasks.named("testDebugUnitTest"))
    sourceDirectories.setFrom(files("src/main/kotlin"))
    classDirectories.setFrom(coverageClasses)
    executionData.setFrom(debugExecFile)
    violationRules {
        rule {
            limit {
                counter = "LINE"
                minimum = "1.000".toBigDecimal()
            }
            limit {
                counter = "METHOD"
                minimum = "1.000".toBigDecimal()
            }
            limit {
                counter = "CLASS"
                minimum = "1.000".toBigDecimal()
            }
        }
    }
}
