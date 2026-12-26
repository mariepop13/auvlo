package io.github.mariepop13.auvlo.localimage

internal enum class LocalEngineFailure(val userMessage: String) {
    SERVICE("The isolated model service couldn’t start."),
    NETWORK_ISOLATION("The local model couldn’t run with network isolation."),
    MODEL_DESCRIPTOR("The local model file couldn’t be accessed."),
    MODEL_FORMAT("LiteRT couldn’t read the model format."),
    NATIVE_UNAVAILABLE("The LiteRT runtime is unavailable on this device."),
    INITIALIZATION("LiteRT couldn’t initialize the local model."),
    ENGINE("LiteRT couldn’t analyze the photo."),
    TIMEOUT("The local model took too long to respond.");

    companion object {
        fun fromWire(value: String): LocalEngineFailure = entries.firstOrNull { it.name == value } ?: SERVICE
    }
}

internal class LocalEngineUnavailable(val reason: LocalEngineFailure = LocalEngineFailure.SERVICE) :
    Exception(reason.name)
