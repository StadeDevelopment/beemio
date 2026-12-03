package dev.stade.beemio

import android.util.Log

actual fun diag(message: String) {
    Log.i("Beemio", message)
}
