package no.entur.metrics

import io.micrometer.core.instrument.binder.MeterBinder
import io.micrometer.prometheusmetrics.PrometheusConfig
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.context.annotation.Configuration
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertTrue

class ValidationCoreMetricsTest {
    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    class Application

    @Test
    fun `auto-configuration exposes the version to Prometheus`() {
        val expected = System.getProperty("validationCoreVersion")

        ApplicationContextRunner().withUserConfiguration(Application::class.java).run { context ->
            val registry = PrometheusMeterRegistry(PrometheusConfig.DEFAULT)
            context.getBean("validationCoreInfo", MeterBinder::class.java).bindTo(registry)
            val scrape = registry.scrape()

            assertTrue(expected.isNotBlank())
            assertContains(scrape, "validation_core_info{version=\"$expected\"} 1")
        }
    }
}
