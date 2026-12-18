package no.entur.api.json

import com.google.protobuf.Message
import no.entur.api.testfixtures.v1.Part
import no.entur.api.testfixtures.v1.Strict
import no.entur.api.testfixtures.v1.Widget
import no.entur.api.testfixtures.v1.WidgetStatus
import no.entur.api.testfixtures.v1.part
import no.entur.api.testfixtures.v1.strict
import no.entur.api.testfixtures.v1.strictChild
import no.entur.api.testfixtures.v1.widget
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.core.ResolvableType
import org.springframework.core.codec.DecodingException
import org.springframework.core.io.buffer.DefaultDataBufferFactory
import org.springframework.http.MediaType
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import java.nio.charset.StandardCharsets

internal class ProtoJsonTest {
    private val encoder = ProtoJsonEncoder()
    private val decoder = ProtoJsonDecoder()
    private val bufferFactory = DefaultDataBufferFactory()

    @Test
    fun `canEncode-canDecode are true for a protobuf message type, including problem+json, and false for a plain class`() {
        assertTrue(encoder.canEncode(ResolvableType.forClass(Widget::class.java), MediaType.APPLICATION_JSON))
        assertTrue(encoder.canEncode(ResolvableType.forClass(Widget::class.java), MediaType.APPLICATION_PROBLEM_JSON))
        assertFalse(encoder.canEncode(ResolvableType.forClass(String::class.java), MediaType.APPLICATION_JSON))

        assertTrue(decoder.canDecode(ResolvableType.forClass(Widget::class.java), MediaType.APPLICATION_JSON))
        assertFalse(decoder.canDecode(ResolvableType.forClass(String::class.java), MediaType.APPLICATION_JSON))
    }

    @Test
    fun `encode fails fast on a multi-element publisher instead of emitting concatenated, invalid JSON`() {
        val messages = Flux.just(part { label = "a" }, part { label = "b" })

        assertThrows(IndexOutOfBoundsException::class.java) {
            encoder
                .encode(messages, bufferFactory, ResolvableType.forClass(Part::class.java), MediaType.APPLICATION_JSON, null)
                .blockLast()
        }
    }

    @Test
    fun `a message with no enum fields round-trips through encode and decode unchanged`() {
        val original = part { label = "widget-part" }

        assertEquals(original, roundTrip(original, Part::class.java))
    }

    @Test
    fun `a message with enum fields round-trips through encode and decode unchanged`() {
        val original =
            widget {
                id = 1
                name = "d"
                status = WidgetStatus.WIDGET_STATUS_ACTIVE
                parts += part { label = "p" }
            }

        assertEquals(original, roundTrip(original, Widget::class.java))
    }

    @Test
    fun `a lower-case enum literal is rejected`() {
        val json = """{"name": "d", "status": "active"}"""

        assertThrows(DecodingException::class.java) { decode(json, Widget::class.java) }
    }

    @Test
    fun `an unknown field is rejected on decode rather than silently ignored`() {
        assertThrows(DecodingException::class.java) { decode("""{"label": "x", "bogusField": 1}""", Part::class.java) }
    }

    @Test
    fun `malformed JSON raises a DecodingException naming the target type`() {
        val exception = assertThrows(DecodingException::class.java) { decode("{not json", Part::class.java) }
        assertTrue(exception.message!!.contains("Part"))
    }

    @Test
    fun `REQUIRED fields are written with their default values while other defaults are omitted`() {
        val json = encode(strict { optionalCount = 0 }, Strict::class.java)

        assertEquals(
            """{"requiredCount":0,"requiredName":"","requiredStatus":"WIDGET_STATUS_UNSPECIFIED","requiredTags":[],"requiredLabels":{}}""",
            compact(json),
        )
    }

    @Test
    fun `a REQUIRED field in a nested message is written, and one in a repeated element too`() {
        val message =
            strict {
                child = strictChild { optionalId = 7 }
                children += strict { requiredName = "x" }
            }

        val json = compact(encode(message, Strict::class.java))

        assertTrue(json.contains(""""child":{"requiredId":"0","optionalId":"7"}"""), json)
        assertTrue(json.contains(""""children":[{"requiredCount":0,"requiredName":"x","""), json)
    }

    @Test
    fun `a REQUIRED field on a message used as a map value is written for each entry`() {
        val message = strict { childrenByKey["a"] = strictChild { optionalId = 3 } }

        val json = compact(encode(message, Strict::class.java))

        assertTrue(json.contains(""""childrenByKey":{"a":{"requiredId":"0","optionalId":"3"}}"""), json)
    }

    @Test
    fun `a message type with no REQUIRED fields prints without defaults`() {
        assertEquals("{}", compact(encode(widget { }, Widget::class.java)))
    }

    @Test
    fun `encoding several message types in turn keeps each type's own printer`() {
        assertEquals("{}", compact(encode(widget { }, Widget::class.java)))
        assertTrue(encode(strict { }, Strict::class.java).contains("requiredCount"))
        assertEquals("{}", compact(encode(widget { }, Widget::class.java)))
    }

    private fun compact(json: String): String = json.replace(Regex("\\s+"), "")

    private fun <T : Message> roundTrip(
        message: T,
        type: Class<T>,
    ): Message = decode(encode(message, type), type)

    private fun encode(
        message: Message,
        type: Class<out Message>,
    ): String {
        val buffer =
            encoder
                .encode(Mono.just(message), bufferFactory, ResolvableType.forClass(type), MediaType.APPLICATION_JSON, null)
                .blockFirst()!!
        val bytes = ByteArray(buffer.readableByteCount())
        buffer.read(bytes)
        return String(bytes, StandardCharsets.UTF_8)
    }

    private fun decode(
        json: String,
        type: Class<out Message>,
    ): Message =
        decoder
            .decodeToMono(
                Flux.just(bufferFactory.wrap(json.toByteArray(StandardCharsets.UTF_8))),
                ResolvableType.forClass(type),
                MediaType.APPLICATION_JSON,
                null,
            ).block()!!
}
