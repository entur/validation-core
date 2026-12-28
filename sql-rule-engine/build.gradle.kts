description = "Runs kittum SQL rules in DuckDB over local datalake snapshots, the same way in every service that does."

plugins {
    alias(libs.plugins.ktlint)
}

dependencies {
    // BOM as `implementation`, so it doesn't leak into tool configurations like ktlint.
    implementation(platform(libs.spring.boot.bom))

    // SqlRule is in this module's public API.
    api(project(":validation-model"))
    implementation("org.slf4j:slf4j-api")
    implementation("tools.jackson.core:jackson-databind")
    // The version rules run on: consumers take it from here instead of declaring their own.
    // Its native library is glibc-only.
    runtimeOnly(libs.duckdb.jdbc)

    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

ktlint {
    version.set(libs.versions.ktlint)
}
