import org.gradle.api.tasks.testing.Test
import org.gradle.testing.jacoco.tasks.JacocoCoverageVerification
import org.gradle.testing.jacoco.tasks.JacocoReport
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    jacoco
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "roboparty.client"
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }

    defaultConfig {
        minSdk = 26
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        debug {
            enableUnitTestCoverage = true
        }
        release {
            isMinifyEnabled = false
        }
    }

    testOptions {
        unitTests.all {
            // End-to-end tests boot their own TLS server and run from the dedicated e2eTest task.
            it.useJUnitPlatform { excludeTags("e2e") }
        }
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
    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.datastore.preferences)

    testImplementation(kotlin("test-junit5"))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.okhttp.tls)

    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.kotlinx.coroutines.test)
}

val debugClassesDir = layout.buildDirectory
    .dir("intermediates/built_in_kotlinc/debug/compileDebugKotlin/classes")
    .get().asFile
val debugExecFile = layout.buildDirectory
    .file("outputs/unit_test_code_coverage/debugUnitTest/testDebugUnitTest.exec")
val coverageClasses = files(
    fileTree(debugClassesDir) {
        // Everything reachable from a plain JVM test. Keystore, DataStore and the Compose-free
        // Android wiring need a device and live in androidTest instead.
        include(
            "**/PairingUriParser*",
            "**/ParsedPairing*",
            "**/ChallengeAuth*",
            "**/RobotConnectionConfig*",
            "**/PairedRobot*",
            "**/TlsPinTrust*",
            "**/PinnedTrustManager*",
            "**/PairingRepository*",
            "**/RobotSession*",
            "**/RobotClient*",
            "**/OkHttpWssTransport*",
            "**/TokenCipher*",
        )
        exclude(
            "**/RobotSessionApi*",
            "**/*DefaultImpls*",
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

afterEvaluate {
    val unitTest = tasks.named<Test>("testDebugUnitTest").get()
    tasks.register<Test>("e2eTest") {
        group = "verification"
        description = "End-to-end tests over real HTTPS/WSS against an in-process mock rp_server."
        testClassesDirs = unitTest.testClassesDirs
        classpath = unitTest.classpath
        useJUnitPlatform { includeTags("e2e") }
        shouldRunAfter(unitTest)
    }
    tasks.named("check") { dependsOn("e2eTest") }
}
