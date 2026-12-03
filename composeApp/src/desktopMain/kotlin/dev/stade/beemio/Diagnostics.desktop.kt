package dev.stade.beemio

actual fun diag(message: String) {
    System.err.println("[Beemio] $message")
}
