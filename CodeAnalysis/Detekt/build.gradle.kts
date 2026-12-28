// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

plugins {
    kotlin("jvm")
    `java-library`
    id("com.vanniktech.maven.publish")
}

// detekt 2.0 alpha.7 is built against Kotlin 2.4.x, the baseline Arc pins. A newer alpha needs a Kotlin bump.
val detektVersion = "2.0.0-alpha.7"

dependencies {
    // The rule set runs inside the application's detekt, which provides the API and the analysis session.
    compileOnly("dev.detekt:detekt-api:$detektVersion")

    testImplementation("dev.detekt:detekt-api:$detektVersion")
    testImplementation("dev.detekt:detekt-test:$detektVersion")
    testImplementation("dev.detekt:detekt-test-junit:$detektVersion")
    // The storage types the rule recognizes are compiled against in the test snippets.
    testRuntimeOnly("org.springframework.data:spring-data-mongodb:5.2.1")
    testRuntimeOnly("org.mongodb:mongodb-driver-sync:5.17.0")
}

tasks.named("apiCheck") {
    mustRunAfter(tasks.named("apiDump"))
}

mavenPublishing {
    publishToMavenCentral()
    signAllPublications()
    coordinates("io.cratis", "arc-detekt", version.toString())

    pom {
        name.set("Cratis Arc detekt Rules")
        description.set("detekt rules for Cratis Arc, including the report of writes to Chronicle-backed read models")
        url.set("https://www.cratis.io/arc/backend/kotlin/")
        licenses {
            license {
                name.set("MIT License")
                url.set("https://opensource.org/licenses/MIT")
                distribution.set("repo")
            }
        }
        developers {
            developer {
                id.set("cratis")
                name.set("Cratis")
                email.set("post@cratis.io")
            }
        }
        scm {
            url.set("https://github.com/Cratis/Arc.Kotlin")
            connection.set("scm:git:git://github.com/Cratis/Arc.Kotlin.git")
            developerConnection.set("scm:git:ssh://git@github.com/Cratis/Arc.Kotlin.git")
        }
    }
}
