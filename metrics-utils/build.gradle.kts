description = "Micrometer metrics shared by validation-platform services: which validation-core version each runs."

plugins {
    alias(libs.plugins.kotlin.spring)
    alias(libs.plugins.ktlint)
}

dependencies {
    // BOM as `implementation`, so it doesn't leak into tool configurations like ktlint.
    implementation(platform(libs.spring.boot.bom))
    implementation("org.springframework.boot:spring-boot-autoconfigure")
    implementation("io.micrometer:micrometer-core")

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("io.micrometer:micrometer-registry-prometheus")
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.processResources {
    val libraryVersion = project.version.toString()
    inputs.property("libraryVersion", libraryVersion)
    filesMatching("META-INF/validation-core.properties") {
        expand("version" to libraryVersion)
    }
}

ktlint {
    version.set(libs.versions.ktlint)
}

tasks.test {
    systemProperty("validationCoreVersion", project.version.toString())
}
