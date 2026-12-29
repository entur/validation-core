pluginManagement {
    includeBuild("grpc-openapi-plugin")
    plugins {
        kotlin("jvm") version "2.5.0"
    }
}
plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

rootProject.name = "validation-core"

include("http-model", "validation-model", "kittum-query-api", "zagar-api", "ishum-api", "proto-utils", "exposed-utils", "api-utils", "kafka-utils", "gcs-utils", "sql-rule-engine", "xpath-rule-engine", "metrics-utils")
