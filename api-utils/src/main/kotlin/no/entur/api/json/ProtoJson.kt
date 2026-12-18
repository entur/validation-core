package no.entur.api.json

import com.google.protobuf.DescriptorProtos
import com.google.protobuf.Descriptors.Descriptor
import com.google.protobuf.Descriptors.FieldDescriptor
import com.google.protobuf.ExtensionRegistryLite
import com.google.protobuf.InvalidProtocolBufferException
import com.google.protobuf.Message
import com.google.protobuf.util.JsonFormat
import org.reactivestreams.Publisher
import org.springframework.core.ResolvableType
import org.springframework.core.codec.AbstractDecoder
import org.springframework.core.codec.AbstractEncoder
import org.springframework.core.codec.DecodingException
import org.springframework.core.io.buffer.DataBuffer
import org.springframework.core.io.buffer.DataBufferFactory
import org.springframework.core.io.buffer.DataBufferUtils
import org.springframework.http.MediaType
import org.springframework.util.MimeType
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap

private fun isProtoMessage(elementType: ResolvableType): Boolean = Message::class.java.isAssignableFrom(elementType.toClass())

/** `google.api.FieldBehavior.REQUIRED`. */
private const val FIELD_BEHAVIOR_REQUIRED = 2

/** Field number of the `google.api.field_behavior` extension on `FieldOptions`. */
private const val FIELD_BEHAVIOR_EXTENSION_NUMBER = 1052

/**
 * Whether this field is annotated `(google.api.field_behavior) = REQUIRED`.
 */
private fun FieldDescriptor.hasRequiredBehavior(): Boolean {
    val parsed = DescriptorProtos.FieldOptions.parseFrom(options.toByteString(), ExtensionRegistryLite.getEmptyRegistry())
    val behaviors = parsed.unknownFields.getField(FIELD_BEHAVIOR_EXTENSION_NUMBER)
    return FIELD_BEHAVIOR_REQUIRED.toLong() in behaviors.varintList ||
        behaviors.lengthDelimitedList.any { packed ->
            val input = packed.newCodedInput()
            generateSequence { if (input.isAtEnd) null else input.readEnum() }
                .any { it == FIELD_BEHAVIOR_REQUIRED }
        }
}

/** Every `REQUIRED` field of [root] and of the message types reachable from it. */
private fun requiredFields(root: Descriptor): Set<FieldDescriptor> {
    val seen = mutableSetOf<Descriptor>()
    val required = mutableSetOf<FieldDescriptor>()
    val pending = ArrayDeque(listOf(root))
    while (pending.isNotEmpty()) {
        val type = pending.removeFirst()
        if (!seen.add(type)) continue
        for (field in type.fields) {
            if (field.hasRequiredBehavior()) required += field
            if (field.javaType == FieldDescriptor.JavaType.MESSAGE) pending += field.messageType
        }
    }
    return required
}

/**
 * WebFlux encoder for generated protobuf [Message]s. Writes exactly one [Message] per response; [encode] fails on any
 * other count rather than emit a JSON stream. Also serves `application/problem+json` for
 * [no.entur.http.proto.v1.ProblemDetail].
 *
 * Default values (`0`, `""`, empty list or map, zero enum) are omitted, except for fields annotated
 * `(google.api.field_behavior) = REQUIRED`, which are always written.
 */
class ProtoJsonEncoder : AbstractEncoder<Message>(MediaType.APPLICATION_JSON, MediaType.APPLICATION_PROBLEM_JSON) {
    private val plainPrinter: JsonFormat.Printer = JsonFormat.printer()

    // Message types are not known up front; each root type's printer is built on first use and then reused.
    private val printers = ConcurrentHashMap<Descriptor, JsonFormat.Printer>()

    private fun printerFor(descriptor: Descriptor): JsonFormat.Printer =
        printers.computeIfAbsent(descriptor) { type ->
            requiredFields(type).takeIf { it.isNotEmpty() }?.let(plainPrinter::includingDefaultValueFields) ?: plainPrinter
        }

    override fun canEncode(
        elementType: ResolvableType,
        mimeType: MimeType?,
    ): Boolean = isProtoMessage(elementType) && super.canEncode(elementType, mimeType)

    override fun encode(
        inputStream: Publisher<out Message>,
        bufferFactory: DataBufferFactory,
        elementType: ResolvableType,
        mimeType: MimeType?,
        hints: MutableMap<String, Any>?,
    ): Flux<DataBuffer> =
        Flux
            .from(inputStream)
            .single()
            .map { message -> printerFor(message.descriptorForType).print(message) }
            .map { json -> json.toByteArray(StandardCharsets.UTF_8) }
            .map(bufferFactory::wrap)
            .flux()
}

/**
 * WebFlux decoder for generated protobuf [Message]s. Rejects unknown fields as a malformed request (400) rather than
 * silently ignoring them.
 */
class ProtoJsonDecoder : AbstractDecoder<Message>(MediaType.APPLICATION_JSON) {
    private val parser: JsonFormat.Parser = JsonFormat.parser()

    override fun canDecode(
        elementType: ResolvableType,
        mimeType: MimeType?,
    ): Boolean = isProtoMessage(elementType) && super.canDecode(elementType, mimeType)

    override fun decode(
        inputStream: Publisher<DataBuffer>,
        elementType: ResolvableType,
        mimeType: MimeType?,
        hints: MutableMap<String, Any>?,
    ): Flux<Message> = decodeToMono(inputStream, elementType, mimeType, hints).flux()

    override fun decodeToMono(
        inputStream: Publisher<DataBuffer>,
        elementType: ResolvableType,
        mimeType: MimeType?,
        hints: MutableMap<String, Any>?,
    ): Mono<Message> =
        DataBufferUtils.join(inputStream).map { buffer ->
            try {
                val bytes = ByteArray(buffer.readableByteCount())
                buffer.read(bytes)
                @Suppress("UNCHECKED_CAST") // type is already checked in [canDecode]
                val builder =
                    (elementType.toClass() as Class<out Message>)
                        .getMethod("newBuilder")
                        .invoke(null) as Message.Builder
                parser.merge(String(bytes, StandardCharsets.UTF_8), builder)
                builder.build()
            } catch (e: InvalidProtocolBufferException) {
                throw DecodingException("Malformed JSON for ${elementType.toClass().simpleName}: ${e.message}", e)
            } finally {
                DataBufferUtils.release(buffer)
            }
        }
}
