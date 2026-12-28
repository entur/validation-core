package no.entur.metrics

import io.micrometer.core.instrument.Gauge
import io.micrometer.core.instrument.binder.MeterBinder
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.context.annotation.Bean
import java.util.Properties

/** Registers the `validation_core_info` gauge, always 1, labelled with the validation-core version on the classpath. */
@AutoConfiguration
class ValidationCoreMetrics {
    /** Returns the binder for the gauge, which Spring Boot applies to the service's meter registry. */
    @Bean
    fun validationCoreInfo(): MeterBinder {
        val version = libraryVersion()
        return MeterBinder { registry ->
            // Prometheus reserves the _info suffix; Micrometer keeps it only for names ending in .info.
            Gauge
                .builder("validation.core.info") { 1 }
                .description("The validation-core version this service runs")
                .tag("version", version)
                .register(registry)
        }
    }

    private fun libraryVersion(): String =
        javaClass.getResourceAsStream("/META-INF/validation-core.properties").use { stream ->
            Properties().apply { load(stream) }.getProperty("version")
        }
}
