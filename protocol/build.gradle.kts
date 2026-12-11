plugins {
    jacoco
    `maven-publish`
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.wire)
}

group = "io.github.roboflare"
// Keep in sync with app/build.gradle.kts, client/build.gradle.kts and
// update-manifest.json via scripts/bump_version.sh.
version = "0.6.0"

wire {
    kotlin {}
}

dependencies {
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.wire.runtime)

    testImplementation(kotlin("test"))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    useJUnitPlatform()
    finalizedBy(tasks.jacocoTestReport)
}

// Generated protobuf adapters are third-party code: exclude them from the 100% gate.
// Report and verification must use the same class set.
val coverageClasses = files(
    fileTree(layout.buildDirectory.dir("classes/kotlin/main")) {
        exclude("roboparty/v1/**")
    },
)

tasks.jacocoTestReport {
    dependsOn(tasks.test)
    classDirectories.setFrom(coverageClasses)
    reports {
        xml.required.set(true)
        html.required.set(true)
    }
}

tasks.jacocoTestCoverageVerification {
    dependsOn(tasks.test)
    classDirectories.setFrom(coverageClasses)
    violationRules {
        rule {
            limit {
                minimum = "1.000".toBigDecimal()
            }
        }
    }
}

tasks.check {
    dependsOn(tasks.jacocoTestCoverageVerification)
}

publishing {
    publications {
        create<MavenPublication>("release") {
            from(components["java"])
            groupId = "io.github.roboflare"
            artifactId = "roboparty-protocol"
            version = project.version.toString()
            pom {
                name.set("roboparty-protocol")
                description.set("Wire protocol models shared by the roboparty Android client and server.")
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
