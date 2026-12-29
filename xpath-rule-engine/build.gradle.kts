description = "Runs kittum XPath rules over a NeTEx dataset's XML files, the same way in every service that does."

plugins {
    alias(libs.plugins.ktlint)
}

dependencies {
    // XPathRule is in this module's public API.
    api(project(":validation-model"))

    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

ktlint {
    version.set(libs.versions.ktlint)
}
