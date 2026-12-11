import org.gradle.api.tasks.testing.Test
import org.gradle.testing.jacoco.tasks.JacocoCoverageVerification
import org.gradle.testing.jacoco.tasks.JacocoReport
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    jacoco
    `maven-publish`
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.serialization)
}

group = "io.github.roboflare"
// Keep in sync with app/build.gradle.kts and update-manifest.json via scripts/bump_version.sh.
version = "0.6.0"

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
        consumerProguardFiles("consumer-rules.pro")
    }

    // AGP only exposes a release SoftwareComponent when the variant is declared here.
    publishing {
        singleVariant("release")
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
            it.useJUnitPlatform { excludeTags("e2e", "real-server") }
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

    tasks.register<Test>("realServerContractTest") {
        group = "verification"
        description = "Contract test against a real rp_server; enabled by ROBOPARTY_PAIRING_URI."
        testClassesDirs = unitTest.testClassesDirs
        classpath = unitTest.classpath
        useJUnitPlatform { includeTags("real-server") }
        shouldRunAfter(unitTest, tasks.named("e2eTest"))
    }

    publishing {
        publications {
            create<MavenPublication>("release") {
                groupId = "io.github.roboflare"
                artifactId = "roboparty-client"
                version = project.version.toString()
                pom {
                    name.set("roboparty-client")
                    description.set("Android client protocol and control library for roboparty robots.")
                    url.set("https://github.com/roboflare/roboparty_android")
                    licenses {
                        license {
                            name.set("MIT License")
                            url.set("https://opensource.org/licenses/MIT")
                        }
                    }
                }
            }
        }
        repositories {
            mavenLocal()
            maven {
                name = "buildRepo"
                url = uri(rootProject.layout.buildDirectory.dir("repo"))
            }
        }
    }

    // The release component is registered by AGP after this script is evaluated.
    afterEvaluate {
        publishing.publications.named<MavenPublication>("release") {
            from(components["release"])
        }
    }
}
