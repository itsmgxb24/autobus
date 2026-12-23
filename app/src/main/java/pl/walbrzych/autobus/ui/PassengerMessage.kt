package pl.ruby.lubiechowlabs.autobus.ui

import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/** Never expose an endpoint, proxy address or parser exception in passenger-facing text. */
internal fun Throwable.passengerMessage(
    fallback: String,
    offline: String = "Brak połączenia z serwerem. Sprawdź dostęp do internetu.",
): String = when (generateSequence(this) { it.cause }.firstOrNull {
    it is UnknownHostException || it is ConnectException || it is NoRouteToHostException ||
        it is InterruptedIOException || it is SSLException
}) {
    is UnknownHostException, is ConnectException, is NoRouteToHostException -> offline
    is InterruptedIOException -> "Serwer nie odpowiedział na czas. Spróbuj ponownie."
    is SSLException -> "Nie udało się nawiązać bezpiecznego połączenia z serwerem."
    else -> fallback
}
