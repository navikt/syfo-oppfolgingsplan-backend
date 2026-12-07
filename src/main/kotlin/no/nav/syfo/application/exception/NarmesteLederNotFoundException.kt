package no.nav.syfo.application.exception

class NarmesteLederNotFoundException(
    message: String = "Could not find narmeste leder",
    cause: Throwable? = null,
) : ApiErrorException.NotFound(errorMessage = message, cause = cause, type = ErrorType.NARMESTE_LEDER_NOT_FOUND)
