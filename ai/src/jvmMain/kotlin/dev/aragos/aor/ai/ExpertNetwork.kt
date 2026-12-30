package dev.aragos.aor.ai

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.HexFormat
import kotlin.math.roundToInt
import kotlin.math.tanh

/** The two builds share feature layouts, but each saved seat keeps its original parameters. */
internal class ExpertCheckpoint(
    name: String,
    currentDigest: String,
    previewDigest: String,
    inputs: Int,
    hidden: Int,
    outputs: Int,
    embedding: Int = 0,
    destinations: Int = 0,
) {
    private val current by lazy {
        ExpertNetwork.load(name, currentDigest, inputs, hidden, outputs, embedding, destinations)
    }
    private val preview by lazy {
        ExpertNetwork.load(
            name,
            previewDigest,
            inputs,
            hidden,
            outputs,
            embedding,
            destinations,
            EXPERT_PREVIEW_VERSION,
        )
    }

    operator fun get(version: String): ExpertNetwork =
        when (version) {
            EXPERT_VERSION -> current
            EXPERT_PREVIEW_VERSION -> preview
            else -> error("Unsupported Expert version $version")
        }
}

/**
 * Read-only, row-major float32 weights in PyTorch Linear order (W1, b1, W2, b2). A third projection
 * (W3, b3) and an optional lookup table embed commands and destinations. Only the parameters are
 * shared between seats. All inference buffers are local.
 */
internal class ExpertNetwork
private constructor(
    private val inputs: Int,
    private val hidden: Int,
    private val outputs: Int,
    private val embedding: Int,
    private val destinations: Int,
    private val weights: FloatArray,
) {
    private val localOffset = (inputs + 1) * hidden + (hidden + 1) * outputs

    fun evaluate(state: FloatArray): FloatArray {
        require(state.size == inputs)
        var offset = 0
        val activations =
            FloatArray(hidden) { row ->
                var sum = weights[inputs * hidden + row]
                for (value in state) sum += value * weights[offset++]
                tanh(sum)
            }
        offset += hidden
        return FloatArray(outputs) { row ->
            var sum = weights[localOffset - outputs + row]
            for (value in activations) sum += value * weights[offset++]
            sum
        }
    }

    /**
     * Board and hand commands have no fixed order. The state determines how to weight each action
     * feature and its embedding. Round the features exactly as in training.
     */
    fun score(coefficients: FloatArray, action: FloatArray, destination: Int = 0): Float {
        require(coefficients.size == outputs && action.size + embedding == outputs)
        var value = 0f
        for (i in action.indices) {
            action[i] = (action[i] * 32f).roundToInt().coerceIn(-127, 127) / 32f
            value += coefficients[i] * action[i]
        }
        var offset = localOffset
        val table = localOffset + (action.size + 1) * embedding
        for (row in 0 until embedding) {
            var sum = weights[table - embedding + row]
            for (x in action) sum += weights[offset++] * x
            if (destinations > 0) sum += weights[table + destination * embedding + row]
            value += coefficients[action.size + row] * tanh(sum)
        }
        return value
    }

    companion object {
        fun load(
            name: String,
            sha256: String,
            inputs: Int,
            hidden: Int,
            outputs: Int,
            embedding: Int = 0,
            destinations: Int = 0,
            version: String = EXPERT_VERSION,
        ): ExpertNetwork {
            require(ExpertPolicy.supports(version))
            val resource = "/automata/$version/$name.f32"
            val global = (inputs + 1) * hidden + (hidden + 1) * outputs
            val local = (outputs - embedding + 1 + destinations) * embedding
            val size = (global + local) * Float.SIZE_BYTES
            val bytes =
                checkNotNull(ExpertNetwork::class.java.getResourceAsStream(resource)) {
                        "Missing Expert model $resource."
                    }
                    .use { it.readNBytes(size + 1) }
            check(bytes.size == size) { "Unexpected model size for $resource." }
            val hash = MessageDigest.getInstance("SHA-256").digest(bytes)
            check(HexFormat.of().formatHex(hash) == sha256) { "Invalid Expert model $resource." }
            val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
            val parameters = FloatArray(buffer.remaining())
            buffer.get(parameters)
            check(parameters.all(Float::isFinite)) { "Nonfinite Expert parameters in $resource." }
            return ExpertNetwork(inputs, hidden, outputs, embedding, destinations, parameters)
        }
    }
}

internal fun indicator(value: Boolean): Float = if (value) 1f else 0f

/** Stable feature order shared by the opening, forecast, economy and expansion models. */
private val modelCapitals = listOf("barcelona", "venice", "genoa", "paris", "london", "hamburg")

internal fun capitalSlot(city: String?): Int = modelCapitals.indexOf(city)
